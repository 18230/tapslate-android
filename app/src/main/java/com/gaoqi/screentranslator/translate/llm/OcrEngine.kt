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

/** OCR result; [garbled] when the screen is in a script the on-device models cannot read. */
class OcrResult(val lines: List<OcrLine>, val garbled: Boolean)

/**
 * On-device OCR with ML Kit's bundled models (offline, free, no Google Play services).
 * The Chinese model reads Chinese + Latin-script languages; Japanese, Korean and Devanagari models run in
 * parallel and take over the regions written in their script. Icons that OCR mistakes for letters
 * (a magnifier read as "Q", a ring read as "(1", a chevron read as ">") are trimmed off each line.
 */
object OcrEngine {
    val debug = StringBuilder()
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

    fun recognize(bmp: Bitmap, cancel: CancelToken): OcrResult {
        cancel.throwIfCancelled()
        if (PaddleOcr.available()) return paddle(bmp, cancel)
        val image = InputImage.fromBitmap(bmp, 0)
        val first = run({ TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }, image)
            ?: throw TranslateException(App.str(R.string.err_ocr))
        debug.setLength(0)
        val raw = first.textBlocks.flatMap { b -> b.lines.map { it.text } }
        if (Garble.screenLooksGarbled(raw)) {
            // Geometry is all we can trust: boxes, trimmed only where pixels show a separate icon.
            val ocrLines = first.textBlocks.flatMapIndexed { bi, block -> block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                if (box.width() < box.height() * 1.6f && line.text.trim().length <= 2) null // an icon read as a letter
                else Triple(line.text.trim(), Rect(box), bi)
            } }
            // OCR merges and splits lines of scripts it cannot read (Thai above all): take the text rows from the
            // pixels of each block instead, keeping OCR's text only as a length hint.
            val out = ArrayList<OcrLine>()
            // Text regions: OCR blocks of one column merged across the lines OCR skipped between them.
            val lh = ocrLines.map { it.second.height() }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
            val regions = first.textBlocks.mapNotNull { it.boundingBox?.let(::Rect) }.toMutableList()
            var merged = true
            while (merged) {
                merged = false
                loop@ for (i in regions.indices) for (j in regions.indices) {
                    if (i == j) continue
                    val a = regions[i]; val c = regions[j]
                    val ov = min(a.right, c.right) - max(a.left, c.left)
                    val gap = max(a.top, c.top) - min(a.bottom, c.bottom)
                    if (ov > 0.6f * min(a.width(), c.width()) && gap < lh * 2.2f && kotlin.math.abs(a.left - c.left) < lh * 1.5f) {
                        a.union(c); regions.removeAt(j); merged = true; break@loop
                    }
                }
            }
            val pending = ArrayList<Triple<Int, List<Rect>, Int>>()
            for ((ri, reg) in regions.withIndex()) {
                val mine = ocrLines.filter { Rect.intersects(it.second, reg) }
                if (mine.isEmpty()) continue
                // Look a little past the region too: OCR often drops a paragraph's short last line.
                val ext = Rect(0, reg.top - lh / 2, bmp.width, PixelRows.clearBelow(bmp, reg, reg.bottom + lh * 3, reg.bottom + lh * 5)).apply { intersect(0, 0, bmp.width, bmp.height) }
                val rows = PixelRows.split(bmp, ext, lh)
                // Rows of one region share a height (lines without ascenders or tone marks have shorter ink).
                val hs = rows.map { it.height() }.sorted(); val med = if (hs.isEmpty()) lh else hs[hs.size / 2]
                for (r in rows) if (r.height() < med && r.height() > med * 0.6f) { val g = med - r.height(); r.top -= g / 2; r.bottom += g - g / 2 }
                // OCR lines of normal height are trusted as they are (list rows, labels, values); only lines
                // OCR merged into one tall box are re-cut along the pixel rows inside them.
                for ((t, box, _) in mine) {
                    if (box.height() <= lh * 1.45f) {
                        IconTrim.trim(bmp, t, if (noisy(bmp, box)) Rect(box) else cutLeadingIcon(bmp, extendInk(bmp, Rect(box))), pixelsOnly = true)?.let { (t2, b2) -> out += OcrLine(t2, b2, ri, 0f, IconTrim.inkColor(bmp, b2)) }
                    } else {
                        // Skip a possible icon on the left (it makes the ink run taller than the text), then cut rows.
                        val skip = minOf(box.height(), box.width() / 4)
                        val own = PixelRows.split(bmp, Rect(box.left + skip, box.top, box.right, box.bottom), lh)
                        // One text row only: a big title or a label with a tall icon, not lines OCR merged.
                        if (own.count { it.width() >= it.height() * 1.6f } <= 1) {
                            val one = own.firstOrNull { it.width() >= it.height() * 1.6f }
                            val bb = cutLeadingIcon(bmp, extendInk(bmp, Rect(box.left, one?.top ?: box.top, box.right, one?.bottom ?: box.bottom)))
                            IconTrim.trim(bmp, t, bb, pixelsOnly = true)?.let { (t2, b2) -> out += OcrLine(t2, b2, ri, 0f, IconTrim.inkColor(bmp, b2)) }
                            continue
                        }
                        val inner = own.filter { it.width() >= it.height() * 1.6f }.ifEmpty { rows.filter { it.centerY() in box.top..box.bottom && it.left >= box.left + skip - 4 && it.width() >= it.height() * 1.6f } }
                        debug.append("tall [$t] ${box.toShortString()} own=${own.joinToString { it.toShortString() }}\n")
                        if (inner.isEmpty()) { val r = cutLeadingIcon(bmp, Rect(box)); out += OcrLine(t, r, ri, 0f, IconTrim.inkColor(bmp, r)) }
                        else inner.forEach { r0 -> val r = cutLeadingIcon(bmp, r0); out += OcrLine(t, r, ri, 0f, IconTrim.inkColor(bmp, r)) }
                    }
                }
                pending += Triple(ri, rows, lh)
            }
            for ((ri, rows, med) in pending) {
                debug.append("region $ri rows=").append(rows.joinToString(" ") { it.toShortString() }).append('\n')
                // Rows OCR missed altogether inside a paragraph (or its short last line): the model reads them from the image.
                run {
                    for (r in rows) {
                        val covered = out.any { val o = min(it.box.bottom, r.bottom) - max(it.box.top, r.top); o > r.height() * 0.4f && min(it.box.right, r.right) - max(it.box.left, r.left) > 0 }
                        if (covered) continue
                        // Anything text-shaped OCR skipped (values, short labels): the model reads its strip and
                        // returns it unchanged when it is an icon or a picture.
                        if (!noisy(bmp, r) && r.width() >= r.height() * 1.2f && r.height() in (med * 0.6f).toInt()..(med * 1.7f).toInt() &&
                            out.none { Rect.intersects(it.box, r) }) {
                            out += OcrLine("?", Rect(r), ri, 0f, IconTrim.inkColor(bmp, r))
                        }
                    }
                }
            }
            // Bands OCR found no block in at all (a big title, a search hint): look for text-shaped rows there too.
            run {
                val cover = (regions.map { Rect(0, it.top - lh / 2, bmp.width, it.bottom + lh / 2) } + out.map { it.box }).sortedBy { it.top }
                var y = 0; var added = 0
                val bands = ArrayList<Rect>()
                for (c in cover) { if (c.top - y >= lh) bands += Rect(0, y, bmp.width, c.top); y = max(y, c.bottom) }
                if (bmp.height - y >= lh) bands += Rect(0, y, bmp.width, bmp.height)
                for (band in bands) {
                    if (lh <= 0) break
                    for (r in PixelRows.split(bmp, Rect(band.left, band.top + 2, band.right - 1, band.bottom - 2), 0)) {
                        if (added >= 12) break
                        if (r.width() < r.height() * 1.6f || r.height() < lh * 0.6f || r.height() > lh * 3f) continue
                        if (out.any { Rect.intersects(it.box, r) } || noisy(bmp, r)) continue
                        val rr = cutLeadingIcon(bmp, Rect(r))
                        debug.append("band row ${rr.toShortString()}\n")
                        out += OcrLine("?", rr, 1000 + bands.indexOf(band), 0f, IconTrim.inkColor(bmp, rr)); added++
                    }
                }
            }
            // Drop a line mostly covered by a bigger one (an OCR line and a pixel row found for the same text).
            val keep = out.filter { a -> out.none { b -> b !== a && b.box.width() * b.box.height() >= a.box.width() * a.box.height() &&
                Rect(a.box).let { r -> r.intersect(b.box) && r.width() * r.height() > 0.5f * a.box.width() * a.box.height() } &&
                (b.box.width() * b.box.height() > a.box.width() * a.box.height() || out.indexOf(b) < out.indexOf(a)) } }
            return OcrResult(keep, true)
        }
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
        return OcrResult(base, false)
    }

    /** PaddleOCR path: one line per detected box, icons and list markers trimmed the same way as before. */
    private fun paddle(bmp: Bitmap, cancel: CancelToken): OcrResult {
        debug.setLength(0)
        val lines = PaddleOcr.recognize(bmp, cancel)
        debug.append(PaddleOcr.lastTiming).append('\n')
        val out = ArrayList<OcrLine>()
        lines.forEachIndexed { i, l ->
            var t = l.text.trim(); var box = Rect(l.box)
            if (t.isEmpty()) return@forEachIndexed
            // A list marker ("2.▲", "•") stays on screen untouched; only the item text is translated.
            PADDLE_MARK.find(t)?.let { m ->
                val rest = t.substring(m.value.length).trim()
                if (rest.any { it.isLetter() }) markerEnd(bmp, box, m.value.trimEnd().length.toFloat() / t.length)?.let { x -> box = Rect(x, box.top, box.right, box.bottom); t = rest }
            }
            t = stripMarks(t)
            if (!t.any { it.isLetter() }) return@forEachIndexed
            IconTrim.trim(bmp, t, box)?.let { (t2, b2) -> val t3 = stripMarks(t2); if (t3.any { it.isLetter() }) out += OcrLine(t3, b2, i, l.score, IconTrim.inkColor(bmp, b2)) }
        }
        return OcrResult(out, false)
    }

    private val PADDLE_MARK = Regex("^(\\d{1,3}[.)]\\s*[\u25b2\u25b4\u2022\u00b7]?|[\u25b2\u25b4\u2022\u00b7])\\s*(?=\\p{L})")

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
