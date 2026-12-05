package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max

/** Text rows inside a block, found from the pixels: runs of inked rows, with marks above/below the line merged in. */
object PixelRows {
    /** [textH]: typical text line height on this screen (0 = estimate from the block), so tall icons don't skew it. */
    fun split(bmp: Bitmap, block: Rect, textH: Int = 0): List<Rect> {
        val pad = max(4, block.height() / 40)
        val l = (block.left - pad).coerceIn(0, bmp.width - 1); val r = (block.right + pad).coerceIn(l, bmp.width - 1)
        val t = (block.top - pad).coerceIn(0, bmp.height - 1); val b = (block.bottom + pad).coerceIn(t, bmp.height - 1)
        val bg = border(bmp, l, t, r, b)
        val step = max(1, (r - l) / 300)
        val count = IntArray(b - t + 1) { i ->
            var n = 0; var x = l
            while (x <= r) { if (d(bmp.getPixel(x, t + i), bg) > 80) n++; x += step }
            n
        }
        val busy = BooleanArray(count.size) { count[it] >= 2 }
        val raw = ArrayList<IntArray>()
        var i = 0
        while (i < busy.size) { if (!busy[i]) { i++; continue }; var j = i; while (j + 1 < busy.size && busy[j + 1]) j++; raw += intArrayOf(i, j); i = j + 1 }
        if (raw.isEmpty()) return emptyList()
        val big = raw.map { it[1] - it[0] + 1 }.filter { it >= 6 }.sorted()
        if (big.isEmpty()) return emptyList()
        val med = if (textH > 0) textH else big[big.size / 2]
        // Merge tone marks, accents and descenders into their line: gaps under a quarter of a line.
        val runs = ArrayList<IntArray>()
        for (run in raw) {
            val last = runs.lastOrNull()
            val small = run[1] - run[0] + 1 < med * 0.45f || (last != null && last[1] - last[0] + 1 < med * 0.45f)
            if (last != null && run[0] - last[1] - 1 <= max(2f, med * (if (small) 0.4f else 0.18f))) last[1] = run[1] else runs += intArrayOf(run[0], run[1])
        }
        // Lines whose marks touch (Thai tone marks, tight leading) form one tall run: cut it at the ink valleys.
        val cut = ArrayList<IntArray>()
        for (run in runs) {
            val h = run[1] - run[0] + 1
            if (h < med * 1.8f) { cut += run; continue }
            val peak = (run[0]..run[1]).maxOf { count[it] }
            val minPiece = (med * 0.55f).toInt()
            var start = run[0]; var y = run[0] + minPiece
            while (y <= run[1] - minPiece) {
                if (count[y] <= peak * 0.12f) {
                    var e = y; while (e + 1 <= run[1] && count[e + 1] <= peak * 0.12f) e++
                    // Cut at the lowest point of the valley.
                    val c = (y..e).minByOrNull { count[it] }!!
                    cut += intArrayOf(start, c); start = c + 1; y = c + minPiece
                } else y++
            }
            cut += intArrayOf(start, run[1])
        }
        runs.clear(); runs.addAll(cut)
        val out = ArrayList<Rect>()
        for (run in runs) {
            val h = run[1] - run[0] + 1
            if (h < med * 0.5f || h > med * 3.5f) continue // a rule, a dot, or a picture
            // Split the row where a wide empty gap separates things (an icon, a label and its value on the right).
            var segL = -1; var last = -1
            for (x in l..r) {
                var y = t + run[0]; var hit = false
                while (y <= t + run[1]) { if (d(bmp.getPixel(x, y), bg) > 80) { hit = true; break }; y += max(1, h / 10) }
                if (!hit) continue
                if (segL >= 0 && x - last > med * 1.0f) { out += Rect(segL, t + run[0], last + 1, t + run[1] + 1); segL = x }
                if (segL < 0) segL = x
                last = x
            }
            if (segL >= 0) out += Rect(segL, t + run[0], last + 1, t + run[1] + 1)
        }
        // Each segment's own ink height (a tall icon earlier in the row must not stretch the label after it).
        for (seg in out) {
            var top = -1; var bot = -1
            for (y in seg.top until seg.bottom) {
                var x = seg.left; var hit = false
                while (x < seg.right) { if (d(bmp.getPixel(x, y), bg) > 80) { hit = true; break }; x += max(1, seg.width() / 60) }
                if (hit) { if (top < 0) top = y; bot = y }
            }
            if (top >= 0) { seg.top = top; seg.bottom = bot + 1 }
        }
        // Loose tone marks or dots left over by a valley cut are not rows of their own.
        out.removeAll { it.height() < med * 0.45f && it.width() < med * 3 }
        return out
    }

    /** First y in [from, limit] where the band across [r]'s width is empty background (so a row is never cut in half). */
    fun clearBelow(bmp: Bitmap, r: Rect, from: Int, limit: Int): Int {
        val l = r.left.coerceIn(0, bmp.width - 1); val rr = (r.right - 1).coerceIn(l, bmp.width - 1)
        val bg = bmp.getPixel(l, (r.top - 3).coerceIn(0, bmp.height - 1))
        var y = from.coerceIn(0, bmp.height - 1)
        val lim = limit.coerceIn(0, bmp.height - 1)
        while (y < lim) {
            var x = 0; var busy = false
            while (x < bmp.width) { if (d(bmp.getPixel(x, y), bg) > 80) { busy = true; break }; x += 3 }
            if (!busy) return y
            y++
        }
        return lim
    }

    private fun border(bmp: Bitmap, l: Int, t: Int, r: Int, b: Int): Int {
        val c = HashMap<Int, Int>()
        var x = l; while (x <= r) { for (y in intArrayOf(t, b)) { val k = bmp.getPixel(x, y) and 0xF0F0F0; c[k] = (c[k] ?: 0) + 1 }; x += max(1, (r - l) / 80) }
        return (c.maxByOrNull { it.value }?.key ?: 0xFFFFFF) or (0xFF shl 24)
    }

    private fun d(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
}
