package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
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
        val layout: StaticLayout,
        val x: Float,
        val y: Float,
        val radius: Float,
    )

    fun render(src: Bitmap, paras: List<Para>, translations: List<String>): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val norm = harmonizedLineHeights(paras)
        val plans = paras.indices.mapNotNull { i ->
            val t = translations.getOrNull(i)?.trim().orEmpty()
            if (t.isEmpty() || same(t, paras[i].text)) null else runCatching { plan(src, paras[i], t, paras, norm[i]) }.getOrNull()
        }
        val canvas = Canvas(out)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Erase everything first so one paragraph's text is never painted over by a neighbour's fill.
        plans.forEach { p ->
            fillPaint.color = if (p.uniform) p.bg else (p.bg and 0x00FFFFFF) or (0xF0 shl 24)
            if (p.uniform) canvas.drawRect(p.fill, fillPaint) else canvas.drawRoundRect(p.fill, p.radius, p.radius, fillPaint)
        }
        plans.forEach { p ->
            canvas.save(); canvas.translate(p.x, p.y); p.layout.draw(canvas); canvas.restore()
        }
        return out
    }

    /** Text that looks the same size on screen should come out the same size: snap each line height to its group's median. */
    private fun harmonizedLineHeights(paras: List<Para>): FloatArray {
        val lh = paras.map { it.lineHeight.toFloat() }
        val order = lh.indices.sortedBy { lh[it] }
        val out = FloatArray(paras.size)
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

    private fun plan(src: Bitmap, p: Para, text: String, all: List<Para>, normLh: Float): Plan {
        val W = src.width; val H = src.height
        val box = p.box
        val lh = max(p.lineHeight, 6).toFloat()
        val padX = max(2f, lh * 0.18f); val padY = max(2f, lh * 0.14f)
        val region = RectF(box.left - padX, box.top - padY, box.right + padX, box.bottom + padY).apply { clampTo(W, H) }

        val (bg, uniform) = background(src, region)
        val (fg, ink) = foreground(src, p, bg)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = fg
            typeface = if (ink > 0.30f) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        // Font size whose glyphs are as tall as the original glyphs (CJK vs Latin measured on reference glyphs).
        paint.textSize = 100f
        val ref = Rect(); val sample = if (text.any { isCjk(it) }) "国" else "Hg"
        paint.getTextBounds(sample, 0, sample.length, ref)
        val base = (normLh * 100f / max(1, ref.height())).coerceIn(lh * 0.75f, lh * 1.3f)

        val multi = p.lines.size > 1
        val pitch = if (multi) (p.lines.last().box.top - p.lines.first().box.top).toFloat() / (p.lines.size - 1) else base * 1.3f
        val align = alignment(p, W)

        // Free space on this row: up to the nearest other text box (or the screen edge).
        val gapMin = lh * 0.8f
        val edge = max(gapMin, W * 0.06f)
        var leftLimit = edge; var rightLimit = W - edge
        var below = H.toFloat()
        for (o in all) for (l in o.lines) {
            if (o === p) continue
            val ob = l.box
            val overlap = min(ob.bottom, box.bottom) - max(ob.top, box.top)
            if (ob.top >= box.bottom && ob.right > box.left && ob.left < box.right + lh * 4) below = min(below, ob.top.toFloat())
            if (overlap < min(ob.height(), box.height()) * 0.4f) continue
            if (ob.left >= box.right) rightLimit = min(rightLimit, ob.left - gapMin)
            if (ob.right <= box.left) leftLimit = max(leftLimit, ob.right + gapMin)
        }
        val avail = when (align) {
            Layout.Alignment.ALIGN_CENTER -> 2 * min(box.exactCenterX() - leftLimit, rightLimit - box.exactCenterX())
            Layout.Alignment.ALIGN_OPPOSITE -> box.right - leftLimit
            else -> rightLimit - box.left
        }.coerceAtLeast(box.width().toFloat())

        val boxW = box.width().toFloat() + padX
        var width: Float
        var height = box.height().toFloat()
        var size: Float
        var wrapped = false
        if (!multi) {
            paint.textSize = base
            val natural = paint.measureText(text)
            when {
                natural <= avail -> { width = max(boxW, natural + 1f); size = base }
                else -> {
                    width = avail
                    size = fit(text, paint, width, height, base, pitch, lh, align, minK = 0.66f)
                        ?: if (below - box.bottom < lh * 1.4f) (fit(text, paint, width, height, base, pitch, lh, align, minK = 0.5f) ?: base * 0.5f)
                        else run {
                            wrapped = true
                            // Wrap onto two lines, centred on the original row.
                            height = lh * 2.4f
                            fit(text, paint, width, height, base, base * 1.2f, lh, align, minK = 0.62f) ?: (base * 0.62f)
                        }
                }
            }
        } else {
            width = max(boxW, min(avail, boxW * 1.08f))
            size = fit(text, paint, width, height, base, pitch, lh, align, minK = 0.7f) ?: run {
                val s0 = base * 0.7f
                height = max(height, layout(text, paint, width, s0, pitch, base, align).height.toFloat()); s0
            }
        }
        val linePitch = if (multi) pitch else base * 1.2f
        val layout = layout(text, paint, width, size, linePitch, base, align)
        val nat = paint.fontMetrics.let { it.descent - it.ascent }

        val x = when (align) {
            Layout.Alignment.ALIGN_CENTER -> box.exactCenterX() - width / 2f
            Layout.Alignment.ALIGN_OPPOSITE -> box.right - width
            else -> box.left.toFloat()
        }
        val y = if (multi || wrapped) box.top + (lh - nat) / 2f else box.exactCenterY() - layout.height / 2f
        val used = RectF(x + layout.minLeft(), y, x + layout.maxRight(), y + layout.height)
        val fill = RectF(region).apply { union(RectF(used.left - padX, used.top - padY, used.right + padX, used.bottom + padY)); clampTo(W, H) }
        return Plan(fill, uniform, bg, layout, x, y, lh * 0.25f)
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
            for (i in 0 until l.lineCount) if (l.getLineWidth(i) > w + 0.5f) return false
            return true
        }
        if (ok(base)) return base
        var lo = base * minK; var hi = base
        if (!ok(lo)) return null
        repeat(7) { val mid = (lo + hi) / 2; if (ok(mid)) lo = mid else hi = mid }
        return lo
    }

    private fun alignment(p: Para, screenW: Int): Layout.Alignment {
        val b = p.box
        return if (p.lines.size > 1) {
            val lefts = p.lines.map { it.box.left }; val centers = p.lines.map { it.box.exactCenterX() }
            val spreadL = lefts.max() - lefts.min(); val spreadC = centers.max() - centers.min()
            if (spreadC < p.lineHeight * 0.6f && spreadL > p.lineHeight * 1.2f) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
        } else {
            val cx = b.exactCenterX()
            when {
                abs(cx - screenW / 2f) < screenW * 0.025f && b.left > screenW * 0.12f -> Layout.Alignment.ALIGN_CENTER
                screenW - b.right < screenW * 0.13f && b.left > screenW * 0.55f -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
        }
    }

    // ---------------- colour sampling ----------------

    /** Dominant colour on a thin ring just outside the region, and whether the ring is flat enough to paint over. */
    private fun background(src: Bitmap, r: RectF): Pair<Int, Boolean> {
        val W = src.width; val H = src.height
        val l = (r.left - 2).toInt().coerceIn(0, W - 1); val t = (r.top - 2).toInt().coerceIn(0, H - 1)
        val rr = (r.right + 1).toInt().coerceIn(0, W - 1); val b = (r.bottom + 1).toInt().coerceIn(0, H - 1)
        val samples = ArrayList<Int>(512)
        val stepX = max(1, (rr - l) / 120); val stepY = max(1, (b - t) / 40)
        for (x in l..rr step stepX) { samples += src.getPixel(x, t); samples += src.getPixel(x, b) }
        for (y in t..b step stepY) { samples += src.getPixel(l, y); samples += src.getPixel(rr, y) }
        val bg = dominant(samples) ?: Color.WHITE
        val near = samples.count { dist(it, bg) < 28 }
        return bg to (near >= samples.size * 0.72f)
    }

    /** Text colour (the dominant colour clearly different from the background) and ink density for bold detection. */
    private fun foreground(src: Bitmap, p: Para, bg: Int): Pair<Int, Float> {
        val inks = ArrayList<Int>(2048); var total = 0
        for (line in p.lines) {
            val r = line.box
            val step = max(1, sqrt(r.width().toFloat() * r.height() / 1500f).toInt())
            var y = max(0, r.top)
            while (y < min(src.height, r.bottom)) {
                var x = max(0, r.left)
                while (x < min(src.width, r.right)) {
                    val c = src.getPixel(x, y); total++
                    if (dist(c, bg) > 70) inks += c
                    x += step
                }
                y += step
            }
        }
        val ink = if (total == 0) 0f else inks.size.toFloat() / total
        var fg = dominant(inks) ?: if (lum(bg) > 0.5f) 0xFF1F1F1F.toInt() else Color.WHITE
        if (abs(lum(fg) - lum(bg)) < 0.25f) fg = if (lum(bg) > 0.5f) 0xFF1F1F1F.toInt() else Color.WHITE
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

    private fun dist(a: Int, b: Int): Int =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    private fun lum(c: Int): Float = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
}
