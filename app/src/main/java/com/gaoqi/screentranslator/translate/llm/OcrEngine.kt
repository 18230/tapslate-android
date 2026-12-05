package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import android.graphics.Bitmap
import android.graphics.Rect
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.TranslateException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One OCR line: its text, its box in bitmap pixels, and the block it came from. */
data class OcrLine(val text: String, val box: Rect, val block: Int, val confidence: Float = 0f, val ink: Int = 0)

/** OCR result; [garbled] when the screen is in a script the on-device models cannot read. */
class OcrResult(val lines: List<OcrLine>, val garbled: Boolean)

/**
 * On-device OCR with bundled PaddleOCR models (see [PaddleOcr]). Icons that OCR mistakes for letters
 * (a magnifier read as "Q", a ring read as "(1", a chevron read as ">") are trimmed off each line.
 */
object OcrEngine {
    val debug = StringBuilder()
    fun recognize(bmp: Bitmap, cancel: CancelToken): OcrResult {
        cancel.throwIfCancelled()
        if (!PaddleOcr.available()) throw TranslateException(App.str(R.string.err_ocr))
        return paddle(bmp, cancel)
    }

    /** PaddleOCR path: one line per detected box, icons and list markers trimmed the same way as before. */
    private fun paddle(bmp: Bitmap, cancel: CancelToken): OcrResult {
        debug.setLength(0)
        val lines = PaddleOcr.recognize(bmp, cancel)
        debug.append(PaddleOcr.lastTiming).append('\n')
        if (com.gaoqi.screentranslator.BuildConfig.DEBUG) lines.forEach { debug.append("R ").append(it.box.toShortString()).append(' ').append(it.script).append(' ').append("%.2f".format(it.score)).append(" [").append(it.text).append("]\n") }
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
                if (rest.any { it.isLetter() }) markerEnd(bmp, box, m.value.trimEnd().length.toFloat() / t.length)?.let { x -> box = Rect(x, box.top, box.right, box.bottom); t = rest }
            }
            t = stripMarks(t)
            // A lone Latin letter before non-Latin text ("Q 搜索设置项") is an icon the recogniser saw at the box's
            // edge; the detector already left the icon out, so drop the letter and cut only where pixels show a gap.
            val iconHead = ICON_HEAD.find(t)
            if (iconHead != null) t = t.substring(iconHead.value.length)
            if (!t.any { it.isLetter() }) return@forEachIndexed
            IconTrim.trim(bmp, t, box, pixelsOnly = iconHead != null)?.let { (t2, b2) -> val t3 = stripMarks(t2); if (t3.any { it.isLetter() }) out += OcrLine(t3, lineBox(bmp, t3, b2), i, l.score, IconTrim.inkColor(bmp, b2)) }
        }
        // Arabic, Thai and Devanagari: the on-device recognisers drop digits and Latin runs or misread marks,
        // so such screens go to the vision model, which reads each box from the image itself.
        // Any one real line in these scripts sends the whole screen there: no ratio to tune, and the vision model
        // reads the rest of the screen (Chinese, Latin, numbers) just as well.
        val texts = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        val vis = texts.count { t -> t.count { c -> VISION_SCRIPT.containsMatchIn(c.toString()) } >= 3 }
        val garbled = vis >= 1
        if (garbled) debug.append("vision-script lines ").append(vis).append('/').append(texts.size).append('\n')
        return OcrResult(out, garbled)
    }

    private val VISION_SCRIPT = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF\\uFB50-\\uFDFF\\uFE70-\\uFEFF\\u0E00-\\u0E7F\\u0900-\\u097F]")

    private val ICON_HEAD = Regex("^[A-Za-z]\\s+(?=[^\\x00-\\x7F])")

    private val PADDLE_MARK = Regex("^(\\d{1,3}[.)]\\s*[\u25b2\u25b4\u2022\u00b7]?|[\u25b2\u25b4\u2022\u00b7])\\s*(?=\\p{L})")

    private fun overlapRatio(a: Rect, b: Rect): Float {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return 0f
        val smaller = min(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1)
        return w.toFloat() * h / smaller
    }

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

    /** OCR of an unreadable script often starts or ends the box a letter early: grow it over adjoining ink (letter gaps only). */
    private fun extendInk(bmp: Bitmap, b: Rect): Rect {
        val h = b.height(); val t = b.top.coerceIn(0, bmp.height - 1); val bt = (b.bottom - 1).coerceIn(t, bmp.height - 1)
        val bg = bgAround(bmp, b)
        fun busy(x: Int): Boolean { var y = t; while (y <= bt) { val c = bmp.getPixel(x, y)
            if (kotlin.math.abs(android.graphics.Color.red(c) - android.graphics.Color.red(bg)) + kotlin.math.abs(android.graphics.Color.green(c) - android.graphics.Color.green(bg)) + kotlin.math.abs(android.graphics.Color.blue(c) - android.graphics.Color.blue(bg)) > 90) return true
            y += 2 }; return false }
        val maxGap = max(3, h / 2)
        fun grow(start: Int, dir: Int): Int {
            var x = start; var last = start; var gap = 0
            while (x + dir in 0 until bmp.width && kotlin.math.abs(x - start) < h * 2) { x += dir; if (busy(x)) { last = x; gap = 0 } else if (++gap > maxGap) break }
            return last
        }
        return Rect(grow(b.left, -1), b.top, grow(b.right - 1, 1) + 1, b.bottom)
    }

    /** An icon glued to the start of a box: a blob up to ~2.5 line heights wide, then a gap wider than any word space. */
    private fun cutLeadingIcon(bmp: Bitmap, b: Rect): Rect {
        val h = b.height(); if (b.width() < h * 3) return b
        val t = b.top.coerceIn(0, bmp.height - 1); val bt = (b.bottom - 1).coerceIn(t, bmp.height - 1)
        val bg = bgAround(bmp, b)
        fun busy(x: Int): Boolean { var y = t; while (y <= bt) { val c = bmp.getPixel(x, y)
            if (kotlin.math.abs(android.graphics.Color.red(c) - android.graphics.Color.red(bg)) + kotlin.math.abs(android.graphics.Color.green(c) - android.graphics.Color.green(bg)) + kotlin.math.abs(android.graphics.Color.blue(c) - android.graphics.Color.blue(bg)) > 90) return true
            y += max(1, h / 12) }; return false }
        // A coloured icon right before the text (an orange "!", a blue badge): the gap may be as narrow as a
        // word space, so cut when the leading blob's colour differs clearly from the text after it.
        run {
            var x0 = b.left; while (x0 < b.right && !busy(x0)) x0++
            fun cd(a: Int, c: Int) = kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(c)) + kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(c)) + kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(c))
            val sat = { c: Int -> max(android.graphics.Color.red(c), max(android.graphics.Color.green(c), android.graphics.Color.blue(c))) - min(android.graphics.Color.red(c), min(android.graphics.Color.green(c), android.graphics.Color.blue(c))) }
            val lim = min(b.right - h, x0 + (h * 2.6f).toInt())
            var x = x0; var head = 0
            // Walk blob by blob (an icon's own white glyph splits it): stop at the first blob coloured like the text.
            for (k in 0 until 6) {
                while (x < b.right && busy(x)) x++
                val gapStart = x
                while (x < b.right && !busy(x)) x++
                if (gapStart > lim || x >= b.right - h) break
                if (k == 0) head = inkOn(bmp, Rect(x0, b.top, gapStart, b.bottom), bg)
                if (sat(head) <= 80) break
                var nx = x; while (nx < b.right && busy(nx)) nx++
                val next = inkOn(bmp, Rect(x, b.top, nx, b.bottom), bg)
                if (cd(head, next) > 150 && x - gapStart >= 3 && gapStart - x0 >= h / 2) return Rect(x, b.top, b.right, b.bottom)
            }
        }
        var x = b.left + (h * 0.6f).toInt(); val end = min(b.right - (h * 1.2f).toInt(), b.left + (h * 3.2f).toInt())
        var gap = 0
        while (x < end) {
            if (busy(x)) gap = 0 else if (++gap >= h * 0.5f) {
                var nx = x; while (nx < b.right && !busy(nx)) nx++
                return Rect(nx, b.top, b.right, b.bottom)
            }
            x++
        }
        return b
    }

    /** Most common colour in [r] that clearly differs from the line's own background [bg]. */
    private fun inkOn(bmp: Bitmap, r: Rect, bg: Int): Int {
        val c = HashMap<Int, Int>()
        val l = r.left.coerceIn(0, bmp.width - 1); val rr = (r.right - 1).coerceIn(l, bmp.width - 1)
        val t = r.top.coerceIn(0, bmp.height - 1); val b = (r.bottom - 1).coerceIn(t, bmp.height - 1)
        for (y in t..b step max(1, (b - t) / 12)) for (x in l..rr step max(1, (rr - l) / 40)) {
            val p = bmp.getPixel(x, y)
            if (kotlin.math.abs(android.graphics.Color.red(p) - android.graphics.Color.red(bg)) + kotlin.math.abs(android.graphics.Color.green(p) - android.graphics.Color.green(bg)) + kotlin.math.abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(bg)) > 90) { val k = p and 0xE0E0E0; c[k] = (c[k] ?: 0) + 1 }
        }
        return (c.maxByOrNull { it.value }?.key ?: 0) or (0xFF shl 24)
    }

    /** Text over a photo: the rows just above and below the box have no dominant background colour. */
    private fun noisy(bmp: Bitmap, b: Rect): Boolean {
        val c = HashMap<Int, Int>(); var n = 0
        for (y in intArrayOf(b.top - 3, b.bottom + 2)) { val yy = y.coerceIn(0, bmp.height - 1)
            var x = b.left.coerceIn(0, bmp.width - 1); while (x < b.right.coerceAtMost(bmp.width)) { val k = bmp.getPixel(x, yy) and 0xE0E0E0; c[k] = (c[k] ?: 0) + 1; n++; x += 3 } }
        return n > 10 && (c.values.maxOrNull() ?: 0) < n * 0.45f
    }

    /** Most common colour on the rows just above and below a box (an icon poking out of it doesn't win). */
    private val measure = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 100f }

    /**
     * The detector's boxes carry a margin above and below the text (its unclip step), so their height overstates the
     * font size. Measure the ink rows inside the box instead and convert them to the line height the renderer expects:
     * the ink of this very text at a known size tells the font size, whatever mix of ascenders and descenders it has.
     */
    private fun lineBox(bmp: Bitmap, text: String, box: Rect): Rect {
        if (box.height() < 8 || box.width() < box.height()) return box
        // Scripts whose marks stack above and below (Thai, Devanagari, Arabic, Hebrew, Bengali) are sized by their
        // core band in the renderer; their detector box is the better input there.
        if (text.any { it in '\u0590'..'\u06FF' || it in '\u0900'..'\u09FF' || it in '\u0E00'..'\u0E7F' }) return box
        val bg = bgAround(bmp, box)
        val l = box.left.coerceIn(0, bmp.width - 1); val r = (box.right - 1).coerceIn(l, bmp.width - 1)
        val t = box.top.coerceIn(0, bmp.height - 1); val b = (box.bottom - 1).coerceIn(t, bmp.height - 1)
        val step = max(1, (r - l) / 300)
        fun inkRow(y: Int): Boolean { var n = 0; var x = l; while (x <= r) { val c = bmp.getPixel(x, y); if (abs(android.graphics.Color.red(c) - android.graphics.Color.red(bg)) + abs(android.graphics.Color.green(c) - android.graphics.Color.green(bg)) + abs(android.graphics.Color.blue(c) - android.graphics.Color.blue(bg)) > 90) { if (++n >= 2) return true }; x += step }; return false }
        // Rows of ink, grouped into runs (letters' dots and tone marks join across small gaps); the longest run is
        // this line — a neighbour's descender or digit poking into the margin stays out.
        val rows = BooleanArray(b - t + 1) { inkRow(t + it) }
        val join = max(2, (box.height() * 0.12f).toInt())
        var bestA = -1; var bestB = -1; var a = -1; var last = -1
        for (k in rows.indices) if (rows[k]) {
            if (a < 0 || k - last - 1 > join) a = k
            last = k
            if (last - a > bestB - bestA) { bestA = a; bestB = last }
        }
        if (bestA < 0) return box
        val top = t + bestA; val bot = t + bestB
        val ink = bot - top + 1
        if (ink < 4 || ink > box.height() * 0.98f) return box
        val tb = Rect(); measure.getTextBounds(text, 0, text.length, tb)
        val ref = OverlayRenderer.refGlyphOf(text); val rb = Rect(); measure.getTextBounds(ref, 0, ref.length, rb)
        if (tb.height() <= 0 || rb.height() <= 0) return box
        // Line height the renderer reads: the reference glyph's height at the font size this ink implies.
        val lh = (ink * rb.height().toFloat() / tb.height()).coerceIn(ink * 0.6f, box.height().toFloat())
        val cy = (top + bot + 1) / 2f - (tb.exactCenterY() - rb.exactCenterY()) * ink / tb.height()
        return Rect(box.left, (cy - lh / 2).toInt(), box.right, (cy + lh / 2).toInt())
    }

    private fun bgAround(bmp: Bitmap, b: Rect): Int {
        val c = HashMap<Int, Int>()
        for (y in intArrayOf(b.top - 3, b.bottom + 2)) { val yy = y.coerceIn(0, bmp.height - 1)
            var x = b.left.coerceIn(0, bmp.width - 1); while (x < b.right.coerceAtMost(bmp.width)) { val k = bmp.getPixel(x, yy) and 0xF8F8F8; c[k] = (c[k] ?: 0) + 1; x += 3 } }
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
