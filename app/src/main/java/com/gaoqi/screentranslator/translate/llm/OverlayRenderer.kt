package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.gaoqi.screentranslator.BuildConfig
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Draws translations back over the screenshot: erases each paragraph with its own background colour,
 * then lays the translation out in the same box, matching text colour, weight, alignment and line pitch.
 */
object OverlayRenderer {

    private class Plan(
        val fill: RectF,
        val uniform: Boolean,
        val bg: Int,
        val bgBottom: Int,
        val layout: StaticLayout,
        val x: Float,
        val y: Float,
        val radius: Float,
        val size: Float = 0f,
    )

    val errors = java.util.Collections.synchronizedList(ArrayList<String>())

    /** Height of a row's core band (x-height for Latin/Cyrillic, consonant body for Thai): rows dense with ink. */
    private fun coreHeight(px: PixelBuffer, b: Rect, bg: Int): Int {
        val t = b.top.coerceIn(0, px.height - 1); val bt = (b.bottom - 1).coerceIn(t, px.height - 1)
        val l = b.left.coerceIn(0, px.width - 1); val r = (b.right - 1).coerceIn(l, px.width - 1)
        val step = max(1, (r - l) / 200)
        val cnt = IntArray(bt - t + 1) { i -> var n = 0; var x = l; while (x <= r) { if (PixelBuffer.dist(px.get(x, t + i), bg) > 70) n++; x += step }; n }
        val peak = cnt.maxOrNull() ?: return 0
        if (peak == 0) return 0
        val rows = cnt.indices.filter { cnt[it] >= peak * 0.45f }
        return rows.last() - rows.first() + 1
    }

    private fun coreSample(t: String): String? = when {
        t.any { it in '\u0E00'..'\u0E7F' } -> "กนบ"
        t.any { it in '\u0400'..'\u04FF' } -> "аон"
        t.any { it in '\u0370'..'\u03FF' } -> "αον"
        // Devanagari: the body between the head stroke and the baseline; vowel signs above and below vary per row.
        t.any { it in '\u0900'..'\u097F' } -> "कनब"
        else -> null
    }

    fun render(
        src: Bitmap,
        paras: List<Para>,
        translations: List<String>,
        px: PixelBuffer = PixelBuffer(src),
        skipBottom: Int = 0,
        skipTop: Int = 0,
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        snapColumns(px, paras)
        // Right-to-left source translated into a left-to-right language: each paragraph reflows from the left edge
        // of its text column (the leftmost line of the RTL paragraphs that share its right edge nearby), the way a
        // native left-to-right page would set it; vertical positions and gaps stay as they were.
        paras.forEach { it.reflowLeft = null }
        val flow = paras.indices.filter { i ->
            val t = translations.getOrNull(i).orEmpty()
            LayoutGrouper.isRtl(paras[i].readText ?: paras[i].text) && t.isNotBlank() && !LayoutGrouper.isRtl(t)
        }
        // A text column = RTL paragraphs chained by a shared right edge and nearby vertical position; every
        // paragraph in it starts from the column's one left edge, so the reflowed paragraphs line up exactly.
        val seen = HashSet<Int>()
        for (start in flow) {
            if (!seen.add(start)) continue
            val col = mutableListOf(start); var k = 0
            while (k < col.size) {
                val p = paras[col[k++]]; val h = p.lineHeight
                for (j in flow) if (j !in seen) {
                    val q = paras[j]
                    if (abs(q.box.right - p.box.right) <= h * 3 && (q.box.top - p.box.bottom < h * 4 && p.box.top - q.box.bottom < h * 4)) { seen += j; col += j }
                }
            }
            val left = col.minOf { paras[it].box.left }
            // A lone short line (a label, a button) keeps its own placement; columns and paragraphs reflow.
            if (col.size == 1 && paras[start].lines.size < 2) continue
            col.forEach { paras[it].reflowLeft = left }
        }
        val metrics = paras.map { measure(px, it) }
        val fgs = paras.map { foreground(px, it, sampleBackground(px, it.box).bg) }
        val inkColors = fgs.map { it.first }
        // Read by the model (Thai, Cyrillic…): weight is judged against the screen's own typical text.
        // Dense scripts (CJK, Thai, Cyrillic) look "heavy" even at regular weight, so the absolute density alone
        // marks whole lists bold: weight is always judged against the screen's own typical text when there is enough of it.
        val inkMedian = if (paras.size >= 4 || paras.any { it.readText != null }) fgs.map { it.second }.sorted().let { it[it.size / 2] } else 0f
        val norm = harmonizedLineHeights(metrics.map { it.first }, paras, inkColors)
        val styleRtl = BooleanArray(paras.size) { LayoutGrouper.isRtl(paras[it].readText ?: paras[it].text) }
        // Group paragraphs with matching normalized height, ink colour (continuous metric distance), and direction.
        val styleId = IntArray(paras.size) { -1 }
        var nextStyle = 0
        for (i in paras.indices) {
            if (styleId[i] >= 0) continue
            val sid = nextStyle++
            styleId[i] = sid
            val bfs = ArrayList<Int>(8).apply { add(i) }
            var head = 0
            while (head < bfs.size) {
                val u = bfs[head++]
                for (v in paras.indices) {
                    if (styleId[v] >= 0 || styleRtl[v] != styleRtl[u]) continue
                    val hi = max(norm[u], norm[v]); val lo = min(norm[u], norm[v])
                    if (lo > 0f && hi <= lo * 1.08f && dist(inkColors[u], inkColors[v]) < 75) {
                        styleId[v] = sid
                        bfs += v
                    }
                }
            }
        }
        val key = styleId.map { it.toString() }
        fun boldOf(ink: Float) = ink >= 0.36f || (ink > 0.28f && (inkMedian == 0f || ink > inkMedian * 1.18f))
        val groupBold = HashMap<String, Boolean>()
        key.distinct().forEach { k ->
            val idxs = paras.indices.filter { key[it] == k }
            if (idxs.size >= 2) {
                val medInk = idxs.map { fgs[it].second }.sorted()[idxs.size / 2]
                groupBold[k] = boldOf(medInk)
            }
        }
        val isBold = BooleanArray(paras.size) { i ->
            groupBold[key[i]] ?: boldOf(fgs[i].second)
        }
        fun planOf(i: Int, cap: Float, floor: Float = 0f): Plan? {
            val t = translations.getOrNull(i)?.trim().orEmpty()
            return if (t.isEmpty() || t.none { it.isLetter() } || same(t, paras[i].text) || same(t, paras[i].readText.orEmpty())) null
            else runCatching { plan(px, paras[i], t, paras, norm[i], metrics[i], isBold[i], skipTop, skipBottom, cap, floor) }
                .onFailure { if (BuildConfig.DEBUG) errors += "${paras[i].text}: ${it.stackTraceToString().take(600)}" }
                .getOrNull()
        }
        val first = paras.indices.map { planOf(it, Float.MAX_VALUE) }
        // Same style on screen (same line height, same text colour) -> same size after translation: a paragraph
        // whose translation happens to fit larger is brought down to its group's median size.
        // One size per style: every paragraph that looked the same on screen (same line height, same ink colour)
        // is drawn at one size, the smallest any of them needed to fit, so a short line never stands out larger
        // than the long ones next to it. A lone outlier that had to shrink hard (< 80% of the group's median) does
        // not drag the whole group down; it stays smaller on its own.
        val target = HashMap<String, Float>()
        key.distinct().forEach { k ->
            val sizes = paras.indices.filter { key[it] == k }.mapNotNull { first[it]?.size }.sorted()
            if (sizes.size >= 2) target[k] = max(sizes.first(), sizes[sizes.size / 2] * 0.8f)
        }
        val second = paras.indices.map { i ->
            val p0 = first[i] ?: return@map null
            val t = target[key[i]] ?: return@map p0
            when {
                p0.size > t * 1.03f -> planOf(i, t) ?: p0
                p0.size < t * 0.97f -> planOf(i, t, t)?.takeIf { it.size > p0.size } ?: p0
                else -> p0
            }
        }
        // Labels of one table column (left-aligned or centred, one line, same colour, similar height) share one
        // size: per-row glyph measures (Thai and Devanagari marks, a short word's missing ascenders) scatter it.
        val col = paras.indices.map { i ->
            val p = paras[i]; val s = second[i]
            if (s == null || p.lines.size != 1) emptyList() else paras.indices.filter { j ->
                val q = paras[j]; second[j] != null && q.lines.size == 1 &&
                    (abs(q.box.left - p.box.left) <= norm[i] * 0.5f || abs(q.box.exactCenterX() - p.box.exactCenterX()) <= norm[i] * 0.5f) &&
                    norm[j] in norm[i] / 1.3f..norm[i] * 1.3f && dist(inkColors[i], inkColors[j]) < 60 &&
                    abs(q.box.centerY() - p.box.centerY()) < norm[i] * 12
            }
        }
        val plans = paras.indices.mapNotNull { i ->
            val p1 = second[i] ?: return@mapNotNull null
            val g = col[i]; if (g.size < 3) return@mapNotNull p1
            val med = g.map { second[it]!!.size }.sorted()[g.size / 2]
            when {
                p1.size < med * 0.9f -> planOf(i, med * 1.02f, med)?.takeIf { it.size > p1.size } ?: p1
                p1.size > med * 1.12f && p1.size < med * 1.5f -> planOf(i, med * 1.02f) ?: p1
                else -> p1
            }
        }
        val canvas = Canvas(out)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Erase everything first so one paragraph's text is never painted over by a neighbour's fill.
        plans.forEach { p ->
            if (p.bgBottom != p.bg && PixelBuffer.dist(p.bg, p.bgBottom) >= 14) {
                fillPaint.shader = LinearGradient(0f, p.fill.top, 0f, p.fill.bottom, p.bg, p.bgBottom, Shader.TileMode.CLAMP)
            } else {
                fillPaint.shader = null
                fillPaint.color = p.bg or (0xFF shl 24)
            }
            if (p.uniform) canvas.drawRect(p.fill, fillPaint) else canvas.drawRoundRect(p.fill, p.radius, p.radius, fillPaint)
        }
        plans.forEach { p ->
            canvas.save(); canvas.translate(p.x, p.y); p.layout.draw(canvas); canvas.restore()
        }
        return out
    }

    /**
     * Real text line height and number of visual lines, from the pixels: OCR sometimes returns two visual
     * lines as one box, or a box inflated by an icon glued to the label. Rows are profiled over the right
     * part of each box (icons sit on the left).
     */
    private fun measure(px: PixelBuffer, p: Para): Pair<Float, Int> {
        val heights = ArrayList<Float>(); var count = 0
        for (line in p.lines) {
            val b = line.box; val h = b.height()
            val bg = sampleBackground(px, b).bg
            val x0 = (b.left + b.width() * 0.3f).toInt().coerceIn(0, px.width - 1)
            val x1 = (b.right - 1).coerceIn(x0, px.width - 1)
            val t = b.top.coerceIn(0, px.height - 1); val bt = (b.bottom - 1).coerceIn(t, px.height - 1)
            val step = max(1, (x1 - x0) / 150)
            val rows = BooleanArray(bt - t + 1) { i ->
                var x = x0; var n = 0
                while (x <= x1) { if (PixelBuffer.dist(px.get(x, t + i), bg) > 70) n++; x += step }
                n >= 2
            }
            // Runs of inked rows, merging gaps of 1–2 px (anti-aliasing, accents).
            val runs = ArrayList<IntArray>()
            var i = 0
            while (i < rows.size) {
                if (!rows[i]) { i++; continue }
                var j = i; var gap = 0; var end = i
                while (j < rows.size) { if (rows[j]) { end = j; gap = 0 } else if (++gap > max(2, h / 12)) break; j++ }
                runs += intArrayOf(i, end); i = end + 1
            }
            val tall = runs.map { (it[1] - it[0] + 1).toFloat() }
            val maxRun = tall.maxOrNull() ?: h.toFloat()
            val real = tall.filter { it >= maxRun * 0.45f }
            // Two visual lines only when both runs are full text lines (each at least ~40% of the box).
            val k = if (real.size >= 2 && real.all { it >= h * 0.3f }) real.size.coerceIn(1, 8) else 1
            var eff = if (k == 1 && line.fontHeight > 0f) line.fontHeight else h.toFloat() / k
            // Box inflated by a taller icon on the left: use the text's own ink height.
            val main = runs.maxByOrNull { it[1] - it[0] }
            if (k == 1 && line.fontHeight == 0f && main != null && maxRun < h * 0.7f && leftInkTaller(px, b, bg, t + main[0], t + main[1])) eff = maxRun / 0.86f
            heights += eff; count += k
        }
        val sorted = heights.sorted()
        return sorted[sorted.size / 2] to count
    }

    /** An icon on the left of the box: ink that reaches clearly above and below the text's own ink. */
    private fun leftInkTaller(px: PixelBuffer, b: Rect, bg: Int, textTop: Int, textBottom: Int): Boolean {
        val textInk = (textBottom - textTop + 1).toFloat()
        val x0 = b.left.coerceIn(0, px.width - 1); val x1 = (b.left + b.width() * 0.25f).toInt().coerceIn(x0, px.width - 1)
        var top = -1; var bottom = -1
        for (y in b.top.coerceAtLeast(0) until b.bottom.coerceAtMost(px.height)) {
            var x = x0
            while (x <= x1) { if (PixelBuffer.dist(px.get(x, y), bg) > 70) { if (top < 0) top = y; bottom = y; break }; x += 2 }
        }
        return top >= 0 && (bottom - top + 1) > textInk * 1.3f && top < textTop - textInk * 0.1f && bottom > textBottom + textInk * 0.1f
    }

    /**
     * List rows share a left edge. A row whose box starts a little left of that column carries a glyph OCR
     * glued to the label (a chevron, a bullet): start it at the column ONLY when pixels show an actual gap,
     * so real first characters are never sliced in half.
     */
    private fun snapColumns(px: PixelBuffer, paras: List<Para>) {
        val singles = paras.filter { it.lines.size == 1 }
        for (p in singles) {
            val b = p.lines[0].box; val h = b.height()
            val peers = singles.filter { it !== p && abs(it.lines[0].box.height() - h) < h * 0.35f && it.lines[0].box.left > b.left + 3 && it.lines[0].box.left < b.left + h * 1.2f }
            if (peers.size < 3) continue
            if (singles.any { it !== p && abs(it.lines[0].box.left - b.left) <= 3 }) continue
            val col = peers.map { it.lines[0].box.left }.sorted()[peers.size / 2]
            if (peers.count { abs(it.lines[0].box.left - col) <= max(4, h / 8) } >= 3 && col < b.right - h) {
                val bg = sampleBackground(px, b).bg
                val t = b.top.coerceIn(0, px.height - 1); val bt = (b.bottom - 1).coerceIn(t, px.height - 1)
                val step = max(1, (bt - t) / 16)
                fun colBusy(x: Int): Boolean {
                    var y = t
                    while (y <= bt) { if (PixelBuffer.dist(px.get(x, y), bg) > 60) return true; y += step }
                    return false
                }
                // Find a blank gap of >= 2px ending near col (between b.left + 1 and col + 2).
                val scanL = (b.left + 1).coerceIn(0, px.width - 1)
                val scanR = (col + 2).coerceIn(scanL, px.width - 1)
                var gapRun = 0; var bestEnd = -1
                for (x in scanL..scanR) {
                    if (!colBusy(x)) gapRun++
                    else {
                        if (gapRun >= 2) bestEnd = x
                        gapRun = 0
                    }
                }
                if (bestEnd > b.left && bestEnd < b.right - h && abs(bestEnd - col) <= max(4, h / 4)) {
                    b.left = bestEnd
                }
            }
        }
    }

    /** Text that looks the same size on screen should come out the same size: snap each line height to its group's median. */
    private fun harmonizedLineHeights(lhIn: List<Float>, paras: List<Para>, ink: List<Int>): FloatArray {
        // Items in one column (same left edge, same ink colour) share the column's median height.
        val lh = lhIn.toMutableList()
        for (i in paras.indices) {
            val col = paras.indices.filter { j ->
                abs(paras[j].box.left - paras[i].box.left) <= max(6f, lhIn[i] * 1.4f) &&
                    lhIn[j] in lhIn[i] / 1.24f..lhIn[i] * 1.24f && dist(ink[i], ink[j]) < 60
            }
            if (col.size < 3) continue
            val med = col.map { lhIn[it] }.sorted()[col.size / 2]
            if (lhIn[i] in med / 1.22f..med * 1.22f) lh[i] = med
        }
        val order = lh.indices.sortedBy { lh[it] }
        val out = FloatArray(lh.size)
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && lh[order[j + 1]] <= lh[order[i]] * 1.12f) j++
            val group = (i..j).map { lh[order[it]] }
            val med = group[group.size / 2]
            for (k in i..j) out[order[k]] = med
            i = j + 1
        }
        return out
    }

    private fun same(a: String, b: String): Boolean {
        fun norm(s: String) = s.filter { it.isLetterOrDigit() }.lowercase()
        return norm(a) == norm(b)
    }

    private fun plan(
        px: PixelBuffer,
        p: Para,
        text: String,
        all: List<Para>,
        normLh: Float,
        m: Pair<Float, Int>,
        bold: Boolean,
        skipTop: Int = 0,
        skipBottom: Int = 0,
        cap: Float = Float.MAX_VALUE,
        floor: Float = 0f,
    ): Plan {
        val W = px.width; val H = px.height; val usableH = (H - skipBottom.coerceAtLeast(0)).coerceAtLeast(1)
        val box = p.box.let { b -> p.reflowLeft?.let { Rect(it, b.top, b.right, b.bottom) } ?: b }
        val lh = max(m.first, 6f)
        val visualLines = m.second

        val bgSample = sampleBackground(px, box)
        val bg = bgSample.bg
        val uniform = bgSample.uniform
        val padX = if (bgSample.tightBadge) max(1f, lh * 0.06f) else max(2f, lh * 0.18f)
        val padY = if (bgSample.tightBadge) max(1f, lh * 0.06f) else max(2f, lh * 0.14f)
        val region = RectF(box.left - padX, box.top - padY, box.right + padX, box.bottom + padY).apply { clampTo(W, H) }

        val (fg, _) = foreground(px, p, bg)
        val (bgTop, bgBot) = if (!bgSample.tightBadge && !uniform) sampleGradient(px, box, fg, bg) else (bg to bg)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = fg
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        // Font size whose glyphs are as tall as the original glyphs (CJK vs Latin measured on reference glyphs).
        paint.textSize = 100f
        // Recover the ORIGINAL font size from the source script's glyph, then draw the translation at that
        // same size: Chinese -> English and English -> Chinese keep the visual weight of the original UI.
        val ref = Rect(); val sample = refGlyph(p.readText ?: p.text)
        paint.getTextBounds(sample, 0, sample.length, ref)
        val sampleCore = coreSample(p.readText ?: p.text)
        val base0 = if (sampleCore != null) {
            // Marks above/below change a Thai row's height a lot; its core band does not.
            val cores = p.lines.map { coreHeight(px, it.box, bg) }.filter { it > 0 }.sorted()
            val cr = Rect(); paint.getTextBounds(sampleCore, 0, sampleCore.length, cr)
            if (cores.isEmpty() || cr.height() == 0) null else cores[cores.size / 2] * 100f / cr.height()
        } else null
        val base = (base0 ?: (normLh * 100f / max(1, ref.height()))).coerceIn(max(lh, normLh) * 0.7f, max(lh, normLh) * 1.3f).let { max(it, floor) }.coerceAtMost(cap)

        val pitch = if (visualLines > 1) (box.height() - lh) / (visualLines - 1) else base * 1.3f
        val align0 = if (p.reflowLeft != null) Layout.Alignment.ALIGN_NORMAL else alignment(p, W, all)

        // Free space on this row: empty background up to the nearest text, icon, dot, chevron or edge.
        val gapMin = lh * 0.6f
        val edge = max(gapMin, W * 0.04f)
        var leftLimit = edge; var rightLimit = W - edge
        for (o in all) for (l in o.lines) {
            if (o === p) continue
            val ob = l.box
            val overlap = min(ob.bottom, box.bottom) - max(ob.top, box.top)
            if (overlap < min(ob.height(), box.height()) * 0.4f) continue
            if (ob.left >= box.right) rightLimit = min(rightLimit, ob.left - gapMin)
            if (ob.right <= box.left) leftLimit = max(leftLimit, ob.right + gapMin)
        }
        // Pixel scans are safe on any background: they stop at the first pixel that is not the background.
        rightLimit = min(rightLimit, freeRight(px, box, bg, rightLimit.toInt()) - gapMin)
        leftLimit = max(leftLimit, freeLeft(px, box, bg, leftLimit.toInt()) + gapMin)
        rightLimit = max(rightLimit, box.right.toFloat()); leftLimit = min(leftLimit, box.left.toFloat())
        val boxW = box.width().toFloat()
        val anchoredRight = align0 == Layout.Alignment.ALIGN_NORMAL && p.lines.size == 1 && box.left > W * 0.45f &&
            rightLimit - box.right < lh * 0.6f && box.left - leftLimit > lh * 2f
        val align0b = if (anchoredRight) Layout.Alignment.ALIGN_OPPOSITE else align0
        val sourceRtl = LayoutGrouper.isRtl(p.readText ?: p.text)
        val rtl = text.firstOrNull { Character.getDirectionality(it).let { d -> d == Character.DIRECTIONALITY_LEFT_TO_RIGHT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }
            ?.let { Character.getDirectionality(it) != Character.DIRECTIONALITY_LEFT_TO_RIGHT } ?: false
        val rightAnchored = align0b == Layout.Alignment.ALIGN_OPPOSITE || (sourceRtl && rtl && align0b != Layout.Alignment.ALIGN_CENTER)
        val align = if (rtl && align0b != Layout.Alignment.ALIGN_CENTER) {
            if (rightAnchored) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
        } else align0b
        val avail = when (align0b) {
            Layout.Alignment.ALIGN_CENTER -> 2 * min(box.exactCenterX() - leftLimit, rightLimit - box.exactCenterX())
            else -> if (rightAnchored) box.right - leftLimit else rightLimit - box.left
        }.coerceAtLeast(boxW)
        // Empty background above and below the paragraph (same card / panel), bounded by vertical neighbours, status bar, and nav bar.
        var neighborAbove = skipTop.toFloat()
        var neighborBelow = usableH.toFloat()
        for (o in all) {
            if (o === p) continue
            val ob = o.box
            if (min(ob.right, box.right) > max(ob.left, box.left) - lh * 0.5f) {
                if (ob.bottom <= box.top + lh * 0.2f) neighborAbove = max(neighborAbove, ob.bottom.toFloat())
                if (ob.top >= box.bottom - lh * 0.2f) neighborBelow = min(neighborBelow, ob.top.toFloat())
            }
        }
        val aboveLimit = max(freeAbove(px, box, bg, (box.top - lh * 2.0f).toInt().coerceAtLeast(skipTop)), neighborAbove)
        val belowLimit = min(freeBelow(px, box, bg, (box.bottom + lh * 2.5f).toInt().coerceAtMost(usableH - 1)), neighborBelow)
        val roomAbove = if (uniform) (box.top - aboveLimit - padY - lh * 0.25f).coerceAtLeast(0f) else 0f
        val roomBelow = if (uniform) (belowLimit - box.bottom - padY - lh * 0.25f).coerceAtLeast(0f) else 0f
        val extraV = min(roomAbove + roomBelow, lh * 1.4f)

        // Policy: keep the original footprint and shrink the font; only borrow verified empty space.
        val multi = visualLines > 1
        var width: Float
        var height = box.height().toFloat()
        var size = base
        var wrapped = false
        var linePitch = if (multi) pitch else base * 1.2f
        if (!multi) {
            paint.textSize = base
            val natural = paint.measureText(text)
            if (natural <= boxW * 1.02f && natural * 1.02f + 2f <= avail) { width = min(avail, max(boxW, natural * 1.02f + 2f)); size = base }
            else {
                // A little sideways growth into empty space looks better than heavy shrinking.
                width = min(avail, natural + 1f).coerceAtLeast(boxW)
                val oneLine = (base * ((width - 2f) / 1.02f).coerceAtLeast(1f) / natural).coerceAtMost(base)
                val canWrap = extraV >= lh * 0.85f && (text.count { it == ' ' } >= 1 || text.count { isCjk(it) } >= 8)
                val minReadable = max(8f, base * 0.30f)
                fun fitSingleLine() {
                    size = oneLine.coerceIn(minReadable, base)
                    paint.textSize = size
                    val measuredW = paint.measureText(text) * 1.02f + 2f
                    if (measuredW <= avail) {
                        width = max(boxW, measuredW)
                    } else {
                        // Never spill past avail; shrink slightly to avoid 1-char widow/word split when close to avail.
                        width = avail
                        val lCheck = layout(text, paint, width, size, linePitch, base, align)
                        if (breaksWords(lCheck, text) || extraV <= 0f || measuredW <= avail * 1.25f) {
                            while (size > 7.5f && paint.measureText(text) > avail) {
                                size *= 0.94f
                                paint.textSize = size
                            }
                        } else {
                            wrapped = true
                            height = lh + extraV
                            linePitch = base * 1.12f
                            size = fit(text, paint, width, height, base, linePitch, lh, align, minK = 0.32f) ?: minReadable
                        }
                    }
                }
                if (oneLine >= base * 0.72f || !canWrap) {
                    fitSingleLine()
                } else {
                    // Two lines inside the original row height plus verified symmetric vertical padding.
                    wrapped = true
                    height = lh + extraV
                    linePitch = base * 1.12f
                    size = fit(text, paint, width, height, base, linePitch, lh, align, minK = 0.36f) ?: minReadable
                    if (breaksWords(layout(text, paint, width, size, linePitch, base, align), text) || size < oneLine * 1.10f) {
                        // Wrapping would split a word or barely helps: stay on one line within avail.
                        wrapped = false; height = box.height().toFloat(); linePitch = base * 1.2f
                        fitSingleLine()
                    }
                }
            }
        } else {
            width = min(avail, boxW * 1.04f).coerceAtLeast(boxW)
            height += min(roomBelow, lh * 0.8f).coerceAtLeast(0f)
            size = fit(text, paint, width, height, base, pitch, lh, align, minK = 0.38f) ?: max(9f, base * 0.38f)
        }
        var layout = layout(text, paint, width, size, linePitch, base, align)
        // Hard guard: single-line slots must never wrap a trailing char onto line 2; multi/wrapped stay within height.
        while (!multi && !wrapped && layout.lineCount > 1 && size > 7.5f) {
            size *= 0.96f; layout = layout(text, paint, width, size, linePitch, base, align)
        }
        val maxH = height + lh * 0.3f
        while ((multi || wrapped) && layout.height > maxH && size > max(8f, base * 0.30f)) {
            size *= 0.94f; layout = layout(text, paint, width, size, linePitch, base, align)
        }
        val nat = paint.fontMetrics.let { it.descent - it.ascent }

        val x = when {
            align0b == Layout.Alignment.ALIGN_CENTER -> box.exactCenterX() - width / 2f
            rightAnchored -> box.right - width
            else -> box.left.toFloat()
        }
        val y = when {
            wrapped -> {
                val minTop = box.top - roomAbove
                val maxTop = max(minTop, box.bottom + roomBelow - layout.height)
                (box.exactCenterY() - layout.height / 2f).coerceIn(minTop, maxTop)
            }
            multi -> if (layout.height > box.height()) box.top.toFloat() else box.top + ((lh - nat) / 2f).coerceIn(0f, (box.height() - layout.height).toFloat())
            else -> {
                val tb = Rect()
                paint.getTextBounds(text, 0, text.length, tb)
                if (tb.height() > 0 && layout.lineCount == 1) {
                    box.exactCenterY() - (layout.getLineBaseline(0) + tb.exactCenterY())
                } else {
                    box.exactCenterY() - layout.height / 2f
                }
            }
        }
        if (BuildConfig.DEBUG) errors += "plan [$text] box=${box.toShortString()} lh=${"%.1f".format(lh)} norm=${"%.1f".format(normLh)} k=$visualLines base=${"%.1f".format(base)} size=${"%.1f".format(size)} uni=$uniform L=${leftLimit.toInt()} R=${rightLimit.toInt()} al=$align w=${width.toInt()} h=${height.toInt()} pitch=${"%.1f".format(pitch)} lines=${layout.lineCount} lay=${layout.height}"
        val used = RectF(x + layout.minLeft(), y, x + layout.maxRight(), y + layout.height)
        val fill = RectF(region).apply { union(RectF(used.left - padX, used.top - padY, used.right + padX, used.bottom + padY)); clampTo(W, H) }
        return Plan(fill, uniform, bgTop, bgBot, layout, x, y, lh * 0.25f, size)
    }

    /** A glyph whose height matches what OCR measures as a line in that script. */
    fun refGlyphOf(t: String): String = refGlyph(t)

    private fun refGlyph(t: String): String = when {
        t.any { it in '\uAC00'..'\uD7AF' } -> "한"
        t.any { isCjk(it) } -> "国"
        t.any { it in '\u0E00'..'\u0E7F' } -> {
            // A Thai row's ink height depends on which marks it carries (above, below, both).
            val above = t.any { it in "\u0E31\u0E34\u0E35\u0E36\u0E37\u0E47\u0E48\u0E49\u0E4A\u0E4B\u0E4C" }
            val below = t.any { it in "\u0E38\u0E39\u0E3A" } || t.any { it in "\u0E0E\u0E0F\u0E24\u0E26" }
            when { above && below -> "ที่ญุ"; above -> "ที่"; below -> "กุ"; else -> "กา" }
        }
        t.any { it in '\u0900'..'\u097F' } -> "कि"
        t.any { it in '\u0980'..'\u09FF' } -> "কি"
        t.any { it in '\u0600'..'\u06FF' } -> "بلج"
        t.any { it in '\u0590'..'\u05FF' } -> "של"
        t.any { it in '\u1EA0'..'\u1EF9' } -> "Ấg"
        else -> "Hg"
    }

    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.HIRAGANA ||
            b == Character.UnicodeBlock.KATAKANA || b == Character.UnicodeBlock.HANGUL_SYLLABLES
    }

    private fun RectF.clampTo(w: Int, h: Int) {
        left = left.coerceIn(0f, w.toFloat()); right = right.coerceIn(0f, w.toFloat())
        top = top.coerceIn(0f, h.toFloat()); bottom = bottom.coerceIn(0f, h.toFloat())
    }

    /** True if a line ends inside a word of a space-separated script. */
    private fun breaksWords(l: StaticLayout, t: String): Boolean {
        for (i in 0 until l.lineCount - 1) {
            val e = l.getLineEnd(i)
            if (e <= 0 || e >= t.length) continue
            val a = t[e - 1]; val b = t[e]
            if (a.isLetter() && b.isLetter() && !isCjk(a) && !isCjk(b) && a !in '\u0E00'..'\u0E7F') return true
        }
        return false
    }

    private fun StaticLayout.minLeft(): Float = (0 until lineCount).minOf { getLineLeft(it) }
    private fun StaticLayout.maxRight(): Float = (0 until lineCount).maxOf { getLineRight(it) }

    private fun layout(text: String, paint: TextPaint, width: Float, size: Float, pitch: Float, base: Float, align: Layout.Alignment): StaticLayout {
        paint.textSize = size
        val fm = paint.fontMetrics
        val natural = fm.descent - fm.ascent
        val extra = max(0f, pitch * (size / base) - natural)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width.roundToInt()))
            .setAlignment(align)
            .setLineSpacing(extra, 1f)
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL)
            .build()
    }

    /** Largest size in [minK·base, base] whose layout fits the box, or null. */
    private fun fit(text: String, paint: TextPaint, w: Float, h: Float, base: Float, pitch: Float, lh: Float, align: Layout.Alignment, minK: Float): Float? {
        fun ok(s: Float): Boolean {
            val l = layout(text, paint, w, s, pitch, base, align)
            // Lines that fit in the box at this size (original line height and pitch scale with the font).
            val k = s / base
            val allowed = max(1, ((h - lh * k) / (pitch * k)).toInt() + 1)
            if (l.lineCount > allowed) return false
            for (i in 0 until l.lineCount) if (l.getLineMax(i) > w + 0.5f) return false
            return true
        }
        if (ok(base)) return base
        var lo = base * minK; var hi = base
        if (!ok(lo)) return null
        repeat(7) { val mid = (lo + hi) / 2; if (ok(mid)) lo = mid else hi = mid }
        return lo
    }

    private fun alignment(p: Para, screenW: Int, all: List<Para> = emptyList()): Layout.Alignment {
        val b = p.box
        return if (p.lines.size > 1) {
            val lefts = p.lines.map { it.box.left }; val centers = p.lines.map { it.box.exactCenterX() }
            val rights = p.lines.map { it.box.right }
            val spreadL = lefts.max() - lefts.min(); val spreadC = centers.max() - centers.min(); val spreadR = rights.max() - rights.min()
            if (spreadC < p.lineHeight * 0.6f && spreadL > p.lineHeight * 1.2f && spreadR > p.lineHeight * 1.2f &&
                abs(b.exactCenterX() - screenW / 2f) < screenW * 0.04f && b.left > screenW * 0.06f) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
        } else {
            val cx = b.exactCenterX()
            val symmetricWide = b.left > screenW * 0.05f && abs((screenW - b.right) - b.left) < screenW * 0.05f
            val nearCenteredPeer = b.left > screenW * 0.05f && all.any { q ->
                q !== p && abs(q.box.exactCenterX() - cx) < p.lineHeight * 0.5f &&
                    abs(q.box.exactCenterX() - screenW / 2f) < screenW * 0.025f && q.box.left > screenW * 0.12f &&
                    (abs(q.box.bottom - b.top) < p.lineHeight * 2f || abs(b.bottom - q.box.top) < p.lineHeight * 2f)
            }
            when {
                abs(cx - screenW / 2f) < screenW * 0.025f && (b.left > screenW * 0.12f || symmetricWide || nearCenteredPeer) &&
                    // A row of a list (other labels start at the same x) is left-aligned even when it happens to sit centred.
                    all.none { it !== p && abs(it.box.left - b.left) <= max(6, p.lineHeight / 4) } -> Layout.Alignment.ALIGN_CENTER
                screenW - b.right < screenW * 0.13f && b.left > screenW * 0.55f -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
        }
    }

    // ---------------- free space (pixels) ----------------

    private fun busy(c: Int, bg: Int) = PixelBuffer.dist(c, bg) > 60

    /** First x right of the box where something other than background appears in the row band. */
    private fun freeRight(px: PixelBuffer, box: Rect, bg: Int, limit: Int): Float {
        val t = box.top.coerceIn(0, px.height - 1); val b = (box.bottom - 1).coerceIn(t, px.height - 1)
        val step = max(1, (b - t) / 12)
        var x = (box.right + max(3, box.height() / 4)).coerceAtMost(px.width - 1)
        while (x < min(limit, px.width - 1)) {
            var n = 0; var y = t
            while (y <= b) { if (busy(px.get(x, y), bg)) n++; y += step }
            if (n >= 1) return x.toFloat()
            x += 1
        }
        return limit.toFloat()
    }

    private fun freeLeft(px: PixelBuffer, box: Rect, bg: Int, limit: Int): Float {
        val t = box.top.coerceIn(0, px.height - 1); val b = (box.bottom - 1).coerceIn(t, px.height - 1)
        val step = max(1, (b - t) / 12)
        var x = (box.left - max(3, box.height() / 4)).coerceAtLeast(0)
        while (x > max(limit, 0)) {
            var n = 0; var y = t
            while (y <= b) { if (busy(px.get(x, y), bg)) n++; y += step }
            if (n >= 1) return x.toFloat()
            x -= 1
        }
        return limit.toFloat()
    }

    /** First y above the box where something other than background appears across the box's width. */
    private fun freeAbove(px: PixelBuffer, box: Rect, bg: Int, limit: Int): Float {
        val l = box.left.coerceIn(0, px.width - 1); val r = (box.right - 1).coerceIn(l, px.width - 1)
        val step = max(1, (r - l) / 60)
        var y = (box.top - max(3, box.height() / 5)).coerceAtLeast(0)
        while (y > limit) {
            var x = l
            while (x <= r) { if (busy(px.get(x, y), bg)) return y.toFloat(); x += step }
            y -= 1
        }
        return limit.toFloat()
    }

    /** First y below the box where something other than background appears across the box's width. */
    private fun freeBelow(px: PixelBuffer, box: Rect, bg: Int, limit: Int): Float {
        val l = box.left.coerceIn(0, px.width - 1); val r = (box.right - 1).coerceIn(l, px.width - 1)
        val step = max(1, (r - l) / 60)
        var y = (box.bottom + max(3, box.height() / 5)).coerceAtMost(px.height - 1)
        while (y < limit) {
            var x = l
            while (x <= r) { if (busy(px.get(x, y), bg)) return y.toFloat(); x += step }
            y += 1
        }
        return limit.toFloat()
    }

    // ---------------- colour sampling ----------------

    private class BgSample(val bg: Int, val uniform: Boolean, val tightBadge: Boolean = false)

    /**
     * Samples just outside [box] (not the padded erase region) so tight pills/badges do not cross
     * their border onto the outer page; falls back to interior sampling when the outer ring is mixed.
     */
    private fun sampleBackground(px: PixelBuffer, box: Rect): BgSample {
        val W = px.width; val H = px.height
        val l = (box.left - 1).coerceIn(0, W - 1); val t = (box.top - 1).coerceIn(0, H - 1)
        val rr = box.right.coerceIn(0, W - 1); val b = box.bottom.coerceIn(0, H - 1)
        val samples = ArrayList<Int>(512)
        val stepX = max(1, (rr - l) / 120); val stepY = max(1, (b - t) / 40)
        for (x in l..rr step stepX) { samples += px.get(x, t); samples += px.get(x, b) }
        for (y in t..b step stepY) { samples += px.get(l, y); samples += px.get(rr, y) }
        val ringBg = dominant(samples) ?: Color.WHITE
        val ringNear = samples.count { PixelBuffer.dist(it, ringBg) < 28 }
        if (ringNear >= samples.size * 0.72f) return BgSample(ringBg, uniform = true)

        val il = box.left.coerceIn(0, W - 1); val ir = (box.right - 1).coerceIn(il, W - 1)
        val it0 = box.top.coerceIn(0, H - 1); val ib = (box.bottom - 1).coerceIn(it0, H - 1)
        val inner = ArrayList<Int>(256)
        val sx = max(1, (ir - il) / 40); val sy = max(1, (ib - it0) / 12)
        for (y in it0..ib step sy) for (x in il..ir step sx) inner += px.get(x, y)
        val innerBg = dominant(inner)
        if (innerBg != null) {
            val innerNear = inner.count { PixelBuffer.dist(it, innerBg) < 28 }
            if (PixelBuffer.dist(innerBg, ringBg) > 40 && innerNear >= inner.size * 0.55f) {
                return BgSample(innerBg, uniform = false, tightBadge = true)
            }
        }
        return BgSample(ringBg, uniform = false)
    }

    /** Samples non-ink top/bottom background strips for vertical gradient cards/banners. */
    private fun sampleGradient(px: PixelBuffer, box: Rect, fg: Int, fallback: Int): Pair<Int, Int> {
        val W = px.width; val H = px.height
        val l = box.left.coerceIn(0, W - 1); val r = (box.right - 1).coerceIn(l, W - 1)
        val step = max(1, (r - l) / 80)
        fun strip(y0: Int, y1: Int): Int? {
            val list = ArrayList<Int>(160)
            for (y in y0.coerceIn(0, H - 1)..y1.coerceIn(0, H - 1)) {
                var x = l
                while (x <= r) {
                    val c = px.get(x, y)
                    if (PixelBuffer.dist(c, fg) > 65) list += c
                    x += step
                }
            }
            return dominant(list)
        }
        val top = strip(box.top - 1, box.top + 1) ?: fallback
        val bot = strip(box.bottom - 1, box.bottom + 1) ?: fallback
        return if (PixelBuffer.dist(top, bot) in 14..180) top to bot else fallback to fallback
    }

    /** Text colour (the dominant colour clearly different from the background) and ink density for bold detection. */
    private fun foreground(px: PixelBuffer, p: Para, bg: Int): Pair<Int, Float> {
        val inks = ArrayList<Int>(2048); val dists = ArrayList<Int>(2048); var total = 0; var maxD = 0
        for (line in p.lines) {
            val r = line.box
            val step = max(1, sqrt(r.width().toFloat() * r.height() / 1500f).toInt())
            var y = max(0, r.top)
            while (y < min(px.height, r.bottom)) {
                var x = max(0, r.left)
                while (x < min(px.width, r.right)) {
                    val c = px.get(x, y); total++
                    val d = PixelBuffer.dist(c, bg)
                    if (d > 70) { inks += c; dists += d; if (d > maxD) maxD = d }
                    x += step
                }
                y += step
            }
        }
        val ink = if (total == 0) 0f else inks.size.toFloat() / total
        val coreCut = max(70, (maxD * 0.72f).toInt())
        val coreInks = if (inks.isEmpty()) inks else inks.indices.filter { dists[it] >= coreCut }.map { inks[it] }.ifEmpty { inks }
        var fg = dominant(coreInks) ?: if (PixelBuffer.lum(bg) > 0.5f) 0xFF1F1F1F.toInt() else Color.WHITE
        if (abs(PixelBuffer.lum(fg) - PixelBuffer.lum(bg)) < 0.30f) fg = if (PixelBuffer.lum(bg) > 0.5f) 0xFF1F1F1F.toInt() else Color.WHITE
        return (fg or (0xFF shl 24)) to ink
    }

    private fun dominant(px: List<Int>): Int? {
        if (px.isEmpty()) return null
        val counts = HashMap<Int, IntArray>() // bucket -> [count, rSum, gSum, bSum]
        for (c in px) {
            val k = ((Color.red(c) shr 4) shl 8) or ((Color.green(c) shr 4) shl 4) or (Color.blue(c) shr 4)
            val a = counts.getOrPut(k) { IntArray(4) }
            a[0]++; a[1] += Color.red(c); a[2] += Color.green(c); a[3] += Color.blue(c)
        }
        val best = counts.values.maxBy { it[0] }
        return Color.rgb(best[1] / best[0], best[2] / best[0], best[3] / best[0])
    }

    private fun dist(a: Int, b: Int): Int = PixelBuffer.dist(a, b)
}

