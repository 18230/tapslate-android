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
data class OcrLine(val text: String, val box: Rect, val block: Int, val confidence: Float = 0f, val ink: Int = 0)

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
            block.lines.forEach { line -> clean(line, bmp)?.let { (t, box) -> IconTrim.trim(bmp, t, box)?.let { (t2, b2) -> val t3 = stripMarks(t2); if (t3.any { it.isLetter() }) out += OcrLine(t3, b2, blockOffset + bi, line.confidence, IconTrim.inkColor(bmp, b2)) } } }
        }
        return out
    }

    /** Drops leading/trailing elements that are really icons, then rebuilds the line's text and box. */
    private fun clean(line: Text.Line, bmp: Bitmap): Pair<String, Rect>? {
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
        // List markers ("2.", "▲", "2.▲", "•") are left on screen untouched; only the item text is translated.
        while (els.size > 1 && LIST_MARK.matches(els[0].text) && els[1].text.any { it.isLetter() }) els.removeAt(0)
        // A marker glued to the first word ("9.▲CleanYourTV:"): cut at the gap after the marker's pixels.
        var headCut = -1; var headText: String? = null
        LIST_HEAD.find(els[0].text)?.let { m ->
            val e = els[0].boundingBox!!; val rest = els[0].text.substring(m.value.length)
            if (rest.any { it.isLetter() }) markerEnd(bmp, e, m.value.length.toFloat() / els[0].text.length)?.let { headCut = it; headText = rest }
        }
        val box = Rect(els[0].boundingBox!!).apply { els.forEach { union(it.boundingBox!!) } }
        if (headCut > box.left) box.left = headCut
        box.top = min(box.top, lineBox.top).coerceAtLeast(lineBox.top)
        box.bottom = max(box.bottom, lineBox.bottom).coerceAtMost(lineBox.bottom)
        val words = els.map { it.text }.toMutableList()
        headText?.let { words[0] = it }
        val text = if (els.size == line.elements.size && headText == null) line.text.trim() else TextJoin.words(words)
        return text.takeIf { it.isNotEmpty() }?.let { it to box }
    }

    private val LIST_MARK = Regex("^(\\d{1,3}[.)]|[\u25b2\u25b4\u25b6\u25ba\u2022\u00b7])+$")

    private val LIST_HEAD = Regex("^(\\d{1,3}[.)][\u25b2\u25b4\u2022\u00b7]?|[\u25b2\u25b4\u2022\u00b7])(?=\\p{L})")

    /** x where the item text starts after a list marker that fills about [share] of element [e]: the end of the clear gap nearest that point. */
    private fun markerEnd(bmp: Bitmap, e: Rect, share: Float): Int? {
        val l = e.left.coerceIn(0, bmp.width - 1); val r = (e.right - 1).coerceIn(l, bmp.width - 1)
        val t = e.top.coerceIn(0, bmp.height - 1); val b = (e.bottom - 1).coerceIn(t, bmp.height - 1)
        val bg = bmp.getPixel(l, t)
        fun d(a: Int, c: Int) = kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(c)) + kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(c)) + kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(c))
        val busy = BooleanArray(r - l + 1) { i -> var y = t; var hit = false; while (y <= b) { if (d(bmp.getPixel(l + i, y), bg) > 80) { hit = true; break }; y += max(1, (b - t) / 16) }; hit }
        val guess = (busy.size * share).toInt(); val reach = (busy.size * share * 1.8f).toInt().coerceAtMost(busy.size - 1)
        var best: Int? = null; var i = 1
        while (i <= reach) {
            if (!busy[i] && busy[i - 1]) { var j = i; while (j < busy.size && !busy[j]) j++
                if (j < busy.size && j - i >= 2 && (best == null || kotlin.math.abs(j - guess) < kotlin.math.abs(best - guess))) best = j; i = j } else i++
        }
        return best?.let { l + it }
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
