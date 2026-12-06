package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import android.graphics.Rect
import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.BuildConfig
import com.gaoqi.screentranslator.R
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.TranslateException
import kotlin.math.max
import kotlin.math.min

/** One OCR line: its text, its ink-covering box in bitmap pixels, block id, confidence, ink colour, and estimated font line height. */
data class OcrLine(
    val text: String,
    val box: Rect,
    val block: Int,
    val confidence: Float = 0f,
    val ink: Int = 0,
    val fontHeight: Float = 0f,
)

/** OCR result; [garbled] triggers vision reading, [geometricLayout] groups by geometry when OCR cannot read punctuation/casing. */
class OcrResult(val lines: List<OcrLine>, val garbled: Boolean, val geometricLayout: Boolean = garbled)

/**
 * On-device OCR with bundled PaddleOCR models (see [PaddleOcr]). Icons that OCR mistakes for letters
 * (a magnifier read as "Q", a ring read as "(1", a chevron read as ">") are trimmed off each line.
 */
object OcrEngine {
    val debug = StringBuilder()

    fun recognize(bmp: Bitmap, cancel: CancelToken, px: PixelBuffer = PixelBuffer(bmp)): OcrResult {
        cancel.throwIfCancelled()
        if (!PaddleOcr.available()) throw TranslateException(App.str(R.string.err_ocr))
        return paddle(bmp, px, cancel)
    }

    /** PaddleOCR path: one line per detected box, icons and list markers trimmed. */
    private fun paddle(bmp: Bitmap, px: PixelBuffer, cancel: CancelToken): OcrResult {
        if (BuildConfig.DEBUG) debug.setLength(0)
        val lines = PaddleOcr.recognize(bmp, cancel)
        if (BuildConfig.DEBUG) {
            debug.append(PaddleOcr.lastTiming).append('\n')
            lines.forEach { debug.append("R ").append(it.box.toShortString()).append(' ').append(it.script).append(' ').append("%.2f".format(it.score)).append(" [").append(it.text).append("]\n") }
        }
        val out = ArrayList<OcrLine>()
        val medH = lines.map { it.box.height() }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        lines.forEachIndexed { i, l ->
            var t = l.text.trim(); var box = Rect(l.box)
            if (t.isEmpty()) return@forEachIndexed
            // A tone mark or vowel sign the detector boxed on its own (Thai, Devanagari): not a line of text.
            if (t.length <= 2 && box.height() < medH * 0.55f && box.width() < medH) return@forEachIndexed
            // A list marker ("2.▲", "•") stays on screen untouched; only the item text is translated.
            PADDLE_MARK.find(t)?.let { m ->
                val rest = t.substring(m.value.length).trim()
                if (rest.any { it.isLetter() }) markerEnd(px, box, m.value.trimEnd().length.toFloat() / t.length)?.let { x -> box = Rect(x, box.top, box.right, box.bottom); t = rest }
            }
            t = stripMarks(t)
            // A lone Latin letter before non-Latin text ("Q 搜索设置项") is an icon the recogniser saw at the box's
            // edge; the detector already left the icon out, so drop the letter and cut only where pixels show a gap.
            val iconHead = ICON_HEAD.find(t)
            if (iconHead != null) t = t.substring(iconHead.value.length)
            if (!t.any { it.isLetter() }) return@forEachIndexed
            IconTrim.trim(px, t, box, pixelsOnly = iconHead != null)?.let { (t2, b2) ->
                val t3 = stripMarks(t2)
                // Tiny low-confidence 1-char square blobs are usually emoji/icons misread as text (e.g. 😆 -> "山").
                val isIconArtifact = t3.length == 1 && l.score < 0.82f && b2.width() <= b2.height() * 1.5f
                if (t3.any { it.isLetter() } && !isIconArtifact) {
                    val (eraseBox, fontLh) = lineBox(px, t3, b2)
                    out += OcrLine(t3, eraseBox, i, l.score, IconTrim.inkColor(px, b2), fontLh)
                }
            }
        }
        // Arabic, Thai, Devanagari and Vietnamese: on-device models either cannot read the script or drop
        // stacked diacritics (making Vietnamese words lose vowels/tones), so these go to the vision model.
        val texts = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        val vis = texts.count { t -> t.count { c -> VISION_SCRIPT.containsMatchIn(c.toString()) } >= 3 }
        val viChars = texts.sumOf { t -> VI_HINT.findAll(t).count() }
        val unreadable = vis >= 1
        val garbled = unreadable || viChars >= 2
        if (garbled && BuildConfig.DEBUG) debug.append("vision-script lines ").append(vis).append('/').append(texts.size).append(" vi=").append(viChars).append('\n')
        return OcrResult(out, garbled, geometricLayout = unreadable)
    }

    private val VISION_SCRIPT = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF\\uFB50-\\uFDFF\\uFE70-\\uFEFF\\u0E00-\\u0E7F\\u0900-\\u097F]")

    private val VI_HINT = Regex("[\\u0102\\u0103\\u0110\\u0111\\u01A0\\u01A1\\u01AF\\u01B0\\u1EA0-\\u1EF9]")

    private val ICON_HEAD = Regex("^[A-Za-z]\\s+(?=[^\\x00-\\x7F])")

    private val PADDLE_MARK = Regex("^(\\d{1,3}[.)]\\s*[\u25b2\u25b4\u2022\u00b7]?|[\u25b2\u25b4\u2022\u00b7])\\s*(?=\\p{L})")

    /** x where the item text starts after a list marker that fills about [share] of element [e]: the end of the clear gap nearest that point. */
    private fun markerEnd(px: PixelBuffer, e: Rect, share: Float): Int? {
        val l = e.left.coerceIn(0, px.width - 1); val r = (e.right - 1).coerceIn(l, px.width - 1)
        val t = e.top.coerceIn(0, px.height - 1); val b = (e.bottom - 1).coerceIn(t, px.height - 1)
        val bg = px.get(l, t)
        val busy = BooleanArray(r - l + 1) { i ->
            var y = t; var hit = false
            while (y <= b) { if (PixelBuffer.dist(px.get(l + i, y), bg) > 80) { hit = true; break }; y += max(1, (b - t) / 16) }
            hit
        }
        val guess = (busy.size * share).toInt(); val reach = (busy.size * share * 1.8f).toInt().coerceAtMost(busy.size - 1)
        var best: Int? = null; var i = 1
        while (i <= reach) {
            if (!busy[i] && busy[i - 1]) {
                var j = i; while (j < busy.size && !busy[j]) j++
                if (j < busy.size && j - i >= 2 && (best == null || kotlin.math.abs(j - guess) < kotlin.math.abs(best - guess))) best = j
                i = j
            } else i++
        }
        return best?.let { l + it }
    }

    private val measure = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 100f }

    /**
     * Separates the erase box (covering all actual ink of the line so no original strokes leak out)
     * from the estimated font line-height (reference glyph height implied by the core ink run).
     */
    private fun lineBox(px: PixelBuffer, text: String, box: Rect): Pair<Rect, Float> {
        if (box.height() < 8 || box.width() < box.height()) return box to 0f
        // Scripts whose marks stack above and below (Thai, Devanagari, Arabic, Hebrew, Bengali) are sized by their
        // core band in the renderer; their detector box is the better input there.
        if (text.any { it in '\u0590'..'\u06FF' || it in '\u0900'..'\u09FF' || it in '\u0E00'..'\u0E7F' }) return box to 0f
        val bg = bgAround(px, box)
        val l = box.left.coerceIn(0, px.width - 1); val r = (box.right - 1).coerceIn(l, px.width - 1)
        val t = box.top.coerceIn(0, px.height - 1); val b = (box.bottom - 1).coerceIn(t, px.height - 1)
        val step = max(1, (r - l) / 300)
        val rows = BooleanArray(b - t + 1) { row ->
            val y = t + row
            var n = 0; var x = l
            while (x <= r) {
                if (PixelBuffer.dist(px.get(x, y), bg) > 90) { if (++n >= 2) return@BooleanArray true }
                x += step
            }
            false
        }
        val join = max(2, (box.height() * 0.12f).toInt())
        val runs = ArrayList<IntArray>()
        var idx = 0
        while (idx < rows.size) {
            if (!rows[idx]) { idx++; continue }
            var j = idx; var gap = 0; var end = idx
            while (j < rows.size) {
                if (rows[j]) { end = j; gap = 0 } else if (++gap > join) break
                j++
            }
            runs += intArrayOf(idx, end)
            idx = end + 1
        }
        if (runs.isEmpty()) return box to 0f
        val maxRun = runs.maxOf { it[1] - it[0] + 1 }
        val tallRuns = runs.filter { (it[1] - it[0] + 1) >= maxRun * 0.45f && (it[1] - it[0] + 1) >= box.height() * 0.25f }
        // Multi-line merged detector box: preserve full vertical span so every line inside gets erased cleanly.
        if (tallRuns.size >= 2) {
            val fullTop = t + tallRuns.first()[0]
            val fullBot = t + tallRuns.last()[1] + 1
            return Rect(box.left, min(box.top, fullTop), box.right, max(box.bottom, fullBot)) to 0f
        }
        val main = runs.maxBy { it[1] - it[0] }
        val bestA = main[0]; val bestB = main[1]
        val top = t + bestA; val bot = t + bestB
        val ink = bot - top + 1
        if (ink < 4 || ink > box.height() * 0.98f) return box to 0f
        // Expand erase bounds to include detached marks/dots belonging to this line without clipping ascenders/descenders.
        val reach = max(3, ink / 4)
        var eraseTop = top
        for (k in (bestA - 1) downTo max(0, bestA - reach)) if (rows[k]) eraseTop = t + k
        var eraseBot = bot
        for (k in (bestB + 1)..min(rows.lastIndex, bestB + reach)) if (rows[k]) eraseBot = t + k

        val tb = Rect(); measure.getTextBounds(text, 0, text.length, tb)
        val ref = OverlayRenderer.refGlyphOf(text); val rb = Rect(); measure.getTextBounds(ref, 0, ref.length, rb)
        if (tb.height() <= 0 || rb.height() <= 0) {
            return Rect(box.left, eraseTop, box.right, eraseBot + 1) to 0f
        }
        val lh = (ink * rb.height().toFloat() / tb.height()).coerceIn(ink * 0.6f, box.height().toFloat())
        val cy = (top + bot + 1) / 2f - (tb.exactCenterY() - rb.exactCenterY()) * ink / tb.height()
        val fontTop = (cy - lh / 2).toInt()
        val fontBot = (cy + lh / 2).toInt()
        val finalTop = min(eraseTop, fontTop).coerceAtLeast(box.top)
        val finalBot = max(eraseBot + 1, fontBot).coerceAtMost(box.bottom)
        val (tightL, tightR) = tightHorizontal(px, box.left, box.right, finalTop, finalBot, bg)
        return Rect(tightL, finalTop, tightR, max(finalTop + 1, finalBot)) to lh
    }

    /** Trims detector unclip horizontal margin while preserving every glyph pixel. */
    private fun tightHorizontal(px: PixelBuffer, left: Int, right: Int, top: Int, bottom: Int, bg: Int): Pair<Int, Int> {
        val l = left.coerceIn(0, px.width - 1); val r = (right - 1).coerceIn(l, px.width - 1)
        val t = top.coerceIn(0, px.height - 1); val b = (bottom - 1).coerceIn(t, px.height - 1)
        val step = max(1, (b - t) / 16)
        fun hasInk(x: Int): Boolean {
            var y = t
            while (y <= b) { if (PixelBuffer.dist(px.get(x, y), bg) > 75) return true; y += step }
            return false
        }
        val maxTrim = min((r - l) / 3, max(4, (b - t + 1)))
        var nl = l
        while (nl < l + maxTrim && !hasInk(nl)) nl++
        var nr = r
        while (nr > r - maxTrim && !hasInk(nr)) nr--
        if (!hasInk(nl)) nl = l
        if (!hasInk(nr)) nr = r
        if (nr == r && hasInk(r)) {
            val lim = min(px.width - 1, r + max(4, (b - t + 1) / 2))
            var x = r
            while (x < lim && hasInk(x + 1)) x++
            if (x > r && x < lim) nr = x
        }
        return if (nr - nl >= 3) nl to (nr + 1) else left to right
    }

    private fun bgAround(px: PixelBuffer, b: Rect): Int {
        val c = HashMap<Int, Int>()
        val l = b.left.coerceIn(0, px.width - 1); val r = b.right.coerceAtMost(px.width)
        for (y in intArrayOf(b.top - 3, b.bottom + 2)) {
            val yy = y.coerceIn(0, px.height - 1)
            var x = l; while (x < r) { val k = px.get(x, yy) and 0xF8F8F8; c[k] = (c[k] ?: 0) + 1; x += 3 }
        }
        return (c.maxByOrNull { it.value }?.key ?: 0) or (0xFF shl 24)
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
