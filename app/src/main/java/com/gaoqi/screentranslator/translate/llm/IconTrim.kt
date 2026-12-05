package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pixel check for icons that OCR glued onto a line (chevrons, magnifiers, ring icons, red dots):
 * a small blob at either end of the line, separated from the text by a clear gap, is cut off,
 * so the renderer never paints over it.
 */
object IconTrim {
    fun trim(bmp: Bitmap, text: String, box: Rect, pixelsOnly: Boolean = false): Pair<String, Rect>? {
        val h = box.height()
        if (h < 6 || box.width() < h * 2) return text to box
        val bg = borderColor(bmp, box)
        val l = box.left.coerceIn(0, bmp.width - 1); val r = (box.right - 1).coerceIn(l, bmp.width - 1)
        val t = box.top.coerceIn(0, bmp.height - 1); val b = (box.bottom - 1).coerceIn(t, bmp.height - 1)
        val busy = BooleanArray(r - l + 1) { i -> column(bmp, l + i, t, b, bg) }
        var out = Rect(box); var s = text

        // Leading blob: a gap wider than a word space means an icon; a narrower gap counts only when the
        // OCR text itself starts with a stray symbol/letter (chevron read as "v", "、", "ぐ", "(1").
        run {
            val start = busy.indexOfFirst { it }; if (start < 0) return@run
            var end = start; while (end + 1 < busy.size && busy[end + 1]) end++
            var gapEnd = end + 1; while (gapEnd < busy.size && !busy[gapEnd]) gapEnd++
            val blobW = end - start + 1; val gap = gapEnd - end - 1
            val stray = !pixelsOnly && strayHead(s)
            val maxW = h * when { stray -> 2.2f; gap >= h * 0.5f -> 2.0f; else -> 1.3f }
            if (gapEnd >= busy.size || blobW > maxW) return@run
            // Unreadable script: a short first word (Korean "울", Thai "ใน") is text, not an icon, unless far apart.
            if (pixelsOnly && gap < h * 0.8f) return@run
            if (gap >= h * 0.4f || (stray && gap >= h * 0.15f)) {
                out.left = l + gapEnd; if (stray) s = dropHead(s)
            }
        }
        // Trailing blob (chevron, red dot, toggle knob read as a letter).
        run {
            val lastBusy = busy.indexOfLast { it }; if (lastBusy < 0) return@run
            var start = lastBusy; while (start - 1 >= 0 && busy[start - 1]) start--
            var gapStart = start - 1; while (gapStart >= 0 && !busy[gapStart]) gapStart--
            val blobW = lastBusy - start + 1; val gap = start - gapStart - 1
            if (gapStart < 0 || l + gapStart < out.left + h || blobW > h * 1.1f) return@run
            val stray = !pixelsOnly && strayTail(s)
            // OCR read the blob as a one-letter word of the text itself ("a", "글", "열"): it is text, keep it.
            val tok = s.trim().substringAfterLast(' ')
            if (pixelsOnly && gap < h * 0.8f) return@run
            if (!stray && s.trim().contains(' ') && tok.length == 1 && tok[0].isLetter()) return@run
            if (gap >= h * 0.4f || (stray && gap >= h * 0.15f)) {
                out.right = l + gapStart + 1; if (stray) s = dropTail(s)
            }
        }
        s = s.trim()
        if (pixelsOnly) return (s.ifEmpty { text }) to out
        if (s.none { it.isLetter() }) return null
        return s to out
    }

    private fun latin(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c.code in 0x00C0..0x024F || c.code in 0x0400..0x04FF

    private fun strayHead(s0: String): Boolean {
        val s = s0.trim(); if (s.length < 2) return false
        val tok = s.substringBefore(' ')
        return !s[0].isLetterOrDigit() ||
            (s[0].isLowerCase() && s[1].isUpperCase()) ||
            (tok.length == 1 && s.length > 2 && s[0].isLowerCase()) ||
            (tok.length <= 2 && tok.any { !it.isLetterOrDigit() }) ||
            (!latin(s[0]) && latin(s[1]) && s[1].isUpperCase())
    }

    private fun dropHead(s0: String): String {
        val s = s0.trim()
        val tok = s.substringBefore(' ')
        return if (s.contains(' ') && tok.length <= 2) s.substringAfter(' ').trim() else s.substring(1).trimStart { !it.isLetterOrDigit() && it != '(' && it != '"' }
    }

    private fun strayTail(s0: String): Boolean {
        val s = s0.trim(); if (s.length < 2) return false
        val tok = s.substringAfterLast(' ')
        return (tok.length <= 2 && tok.none { it.isLetterOrDigit() }) || (s.contains(' ') && tok.length == 1 && tok[0] in TAIL_GLYPHS)
    }

    /** Letters OCR reads a chevron, toggle knob or close mark as; real one-letter words (a, I, 글) are kept. */
    private const val TAIL_GLYPHS = "vV>xX›»oO"

    private fun dropTail(s0: String): String = s0.trim().substringBeforeLast(' ').trim()

    private fun isCjk(c: Char) = c.code in 0x2E80..0x9FFF || c.code in 0xAC00..0xD7AF

    private fun column(bmp: Bitmap, x: Int, t: Int, b: Int, bg: Int): Boolean {
        val step = max(1, (b - t) / 16)
        var y = t
        while (y <= b) { if (dist(bmp.getPixel(x, y), bg) > 60) return true; y += step }
        return false
    }

    private fun blobHeight(bmp: Bitmap, x0: Int, x1: Int, box: Rect, bg: Int): Float {
        val ext = box.height() / 2
        val t = (box.top - ext).coerceAtLeast(0); val b = (box.bottom + ext).coerceAtMost(bmp.height - 1)
        var top = -1; var bottom = -1
        for (y in t..b) {
            var hit = false; var x = x0
            while (x <= x1) { if (dist(bmp.getPixel(x, y), bg) > 60) { hit = true; break }; x += max(1, (x1 - x0) / 10) }
            if (hit) { if (top < 0) top = y; bottom = y }
        }
        return if (top < 0) 0f else (bottom - top + 1).toFloat()
    }

    /** Text colour of a line: the most common colour that clearly differs from the surrounding background. */
    fun inkColor(bmp: Bitmap, box: Rect): Int {
        val bg = borderColor(bmp, box)
        val counts = HashMap<Int, Int>()
        val l = box.left.coerceIn(0, bmp.width - 1); val r = (box.right - 1).coerceIn(l, bmp.width - 1)
        val t = box.top.coerceIn(0, bmp.height - 1); val b = (box.bottom - 1).coerceIn(t, bmp.height - 1)
        val sx = max(1, (r - l) / 120); val sy = max(1, (b - t) / 16)
        var y = t
        while (y <= b) { var x = l; while (x <= r) { val c = bmp.getPixel(x, y); if (dist(c, bg) > 90) { val k = c and 0xE0E0E0; counts[k] = (counts[k] ?: 0) + 1 }; x += sx }; y += sy }
        return (counts.maxByOrNull { it.value }?.key ?: 0) or (0xFF shl 24)
    }

    private fun borderColor(bmp: Bitmap, box: Rect): Int {
        val counts = HashMap<Int, Int>()
        val l = (box.left - 2).coerceIn(0, bmp.width - 1); val r = (box.right + 1).coerceIn(0, bmp.width - 1)
        val t = (box.top - 2).coerceIn(0, bmp.height - 1); val b = (box.bottom + 1).coerceIn(0, bmp.height - 1)
        val step = max(1, (r - l) / 60)
        var x = l
        while (x <= r) { for (y in intArrayOf(t, b)) { val c = bmp.getPixel(x, y) and 0xF0F0F0; counts[c] = (counts[c] ?: 0) + 1 }; x += step }
        val key = counts.maxByOrNull { it.value }?.key ?: 0xFFFFFF
        return key or (0xFF shl 24)
    }

    private fun dist(a: Int, b: Int): Int =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
}
