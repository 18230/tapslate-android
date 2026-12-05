package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import android.graphics.Bitmap
import android.graphics.Rect
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.TranslateException
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** One OCR line: its text, its box in bitmap pixels, and the block it came from. */
data class OcrLine(val text: String, val box: Rect, val block: Int, val confidence: Float = 0f)

/**
 * On-device OCR with ML Kit's bundled models (offline, free, no Google Play services).
 * The Chinese model reads Chinese + Latin-script languages; Japanese, Korean and Devanagari models run in
 * parallel and take over the regions written in their script. Icons that OCR mistakes for letters
 * (a magnifier read as "Q", a ring read as "(1", a chevron read as ">") are trimmed off each line.
 */
object OcrEngine {
    private val scripts: List<Pair<() -> TextRecognizer, (Char) -> Boolean>> = listOf(
        { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) } to { c: Char -> c in '\u3040'..'\u30FF' },
        { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) } to { c: Char -> c in '\uAC00'..'\uD7AF' || c in '\u1100'..'\u11FF' || c in '\u3130'..'\u318F' },
        { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) } to { c: Char -> c in '\u0900'..'\u097F' },
    )

    /** ML Kit's script models share one native pipeline; a client is created, used and closed one at a time. */
    private fun run(make: () -> TextRecognizer, image: InputImage): Text? {
        val client = make()
        return try { await(client.process(image)) } finally { runCatching { client.close() } }
    }

    fun recognize(bmp: Bitmap, cancel: CancelToken): List<OcrLine> {
        cancel.throwIfCancelled()
        val image = InputImage.fromBitmap(bmp, 0)
        val first = run({ TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }, image)
            ?: throw TranslateException(App.str(R.string.err_ocr))
        val base = lines(first, 0, bmp).toMutableList()
        scripts.forEachIndexed { i, (make, isScript) ->
            cancel.throwIfCancelled()
            val text = run(make, image) ?: return@forEachIndexed
            // A script model wins a region only where it is clearly more confident than the main model.
            val cand = lines(text, (i + 1) * 10_000, bmp)
            fun pick(share: Float, margin: Float, minChars: Int) = cand.filter { l ->
                l.text.count(isScript) >= max(minChars, (l.text.count { !it.isWhitespace() } * share).toInt()) &&
                    base.filter { overlapRatio(it.box, l.box) > 0.4f }.all { b -> l.confidence > b.confidence + margin }
            }
            var own = pick(0.5f, 0.08f, 2)
            // A screen clearly written in this script: trust the script model on its weaker lines too.
            if (own.size >= 4) own = pick(0.25f, -0.15f, 1)
            if (own.isEmpty()) return@forEachIndexed
            base.removeAll { b -> own.any { overlapRatio(it.box, b.box) > 0.4f } }
            base += own
        }
        return base
    }
    private fun await(task: Task<Text>): Text? =
        runCatching { Tasks.await(task, 20, TimeUnit.SECONDS) }.getOrNull()

    private fun overlapRatio(a: Rect, b: Rect): Float {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return 0f
        val smaller = min(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1)
        return w.toFloat() * h / smaller
    }

    private fun lines(result: Text, blockOffset: Int, bmp: Bitmap): List<OcrLine> {
        val out = ArrayList<OcrLine>()
        result.textBlocks.forEachIndexed { bi, block ->
            block.lines.forEach { line -> clean(line)?.let { (t, box) -> IconTrim.trim(bmp, t, box)?.let { (t2, b2) -> val t3 = stripMarks(t2); if (t3.any { it.isLetter() }) out += OcrLine(t3, b2, blockOffset + bi, line.confidence) } } }
        }
        return out
    }

    /** Drops leading/trailing elements that are really icons, then rebuilds the line's text and box. */
    private fun clean(line: Text.Line): Pair<String, Rect>? {
        val lineBox = line.boundingBox ?: return null
        val els = line.elements.filter { it.boundingBox != null }.toMutableList()
        if (els.isEmpty()) return line.text.trim().takeIf { it.isNotEmpty() }?.let { it to Rect(lineBox) }
        val h = lineBox.height().toFloat()
        fun gap(a: Text.Element, b: Text.Element) = (b.boundingBox!!.left - a.boundingBox!!.right).toFloat()
        fun eh(e: Text.Element) = e.boundingBox!!.height().toFloat()
        fun iconLike(e: Text.Element, neighbour: Text.Element, g: Float): Boolean {
            val t = e.text
            if (t.length > 2) return false
            val textH = eh(neighbour)
            if (eh(e) > textH * 1.3f && g > 0) return true            // icons are taller than the text beside them
            if (t.none { it.isLetterOrDigit() }) return g > textH * 0.2f // "(", ">", "›", "•", "⌄"…
            if (t.any { !it.isLetterOrDigit() }) return g > textH * 0.2f // "(1", "0)"
            return false
        }
        while (els.size > 1 && iconLike(els[0], els[1], gap(els[0], els[1]))) els.removeAt(0)
        while (els.size > 1 && iconLike(els.last(), els[els.size - 2], gap(els[els.size - 2], els.last()))) els.removeAt(els.size - 1)
        val box = Rect(els[0].boundingBox!!).apply { els.forEach { union(it.boundingBox!!) } }
        box.top = min(box.top, lineBox.top).coerceAtLeast(lineBox.top)
        box.bottom = max(box.bottom, lineBox.bottom).coerceAtMost(lineBox.bottom)
        val text = if (els.size == line.elements.size) line.text.trim() else TextJoin.words(els.map { it.text })
        return text.takeIf { it.isNotEmpty() }?.let { it to box }
    }

    private const val HEAD_MARKS = "|丨｜"
    private const val TAIL_MARKS = "〉》>›»|丨｜"

    /** Chevrons and caret bars that OCR glues onto labels ("已关闭〉", "|暗色模式"). */
    fun stripMarks(t: String): String {
        var s = t.trim()
        while (s.length > 1 && s[0] in HEAD_MARKS) s = s.substring(1).trim()
        while (s.length > 1 && s.last() in TAIL_MARKS) s = s.dropLast(1).trim()
        // Chevron read as a letter before a capitalised word ("v Translators"), or a stray mark before text.
        s = s.replace(Regex("^Q(?=[\\u4E00-\\u9FFF\\u3040-\\u30FF\\uAC00-\\uD7AF])"), "").replace(Regex("^[a-z] (?=\\p{Lu})"), "").replace(Regex("^[、ぐくヽ`'‘,·•]+\\s*"), "")
        // Ring/badge icon read as a digit glued to CJK text ("1移动网络").
        if (s.length > 2 && s[0].isDigit() && !s[1].isDigit() && s[1].code in 0x4E00..0x9FFF && s[2].code in 0x4E00..0x9FFF &&
            Regex("^\\d[月日号年个次点岁]").find(s) == null) s = s.substring(1)
        return s
    }

}
