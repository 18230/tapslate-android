package com.gaoqi.screentranslator.translate.llm

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A paragraph (or a single UI label): consecutive OCR lines that wrap into one another. */
class Para(val lines: MutableList<OcrLine>) {
    val box: Rect get() = Rect(lines[0].box).apply { lines.forEach { union(it.box) } }
    /** Median line height in px. */
    val lineHeight: Int get() = lines.map { if (it.fontHeight > 0f) it.fontHeight.roundToInt() else it.box.height() }.sorted()[lines.size / 2]
    val text: String get() = TextJoin.join(lines.map { it.text })
    /** The real source text when the model had to read it from the image. */
    var readText: String? = null
    /** Right-to-left source drawn as left-to-right translation: the text column's left edge to reflow from. */
    var reflowLeft: Int? = null
}

object TextJoin {
    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
            b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA ||
            b == Character.UnicodeBlock.HANGUL_SYLLABLES || b == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
    }

    /** Joins words of one line: no space between CJK words, one space otherwise. */
    fun words(ws: List<String>): String {
        val sb = StringBuilder()
        for (w in ws) {
            if (w.isEmpty()) continue
            if (sb.isNotEmpty() && !(isCjk(sb.last()) && isCjk(w.first()))) sb.append(' ')
            sb.append(w)
        }
        return sb.toString()
    }

    /** Joins wrapped lines: no space between CJK, de-hyphenates Latin words, single space otherwise. */
    fun join(lines: List<String>): String {
        val sb = StringBuilder()
        for (raw in lines) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            if (sb.isEmpty()) { sb.append(l); continue }
            val prev = sb.last()
            val next = l.first()
            when {
                prev == '-' && sb.length >= 2 && sb[sb.length - 2].isLetter() && next.isLowerCase() -> { sb.setLength(sb.length - 1); sb.append(l) }
                isCjk(prev) || isCjk(next) -> sb.append(l)
                else -> sb.append(' ').append(l)
            }
        }
        return sb.toString()
    }
}

/** Merges OCR lines into paragraphs so the model translates whole sentences, not fragments. */
object LayoutGrouper {
    fun group(lines: List<OcrLine>, geometric: Boolean = false): List<Para> {
        val paras = ArrayList<Para>()
        val screenMaxRight = lines.maxOfOrNull { it.box.right } ?: 0
        // Top to bottom; each line joins the paragraph whose last line sits directly above it and wraps into it.
        for (l in lines.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
            val target = paras.filter { if (geometric) continuesGeo(it, l) else continues(it, l, screenMaxRight) }
                .minByOrNull { l.box.top - it.lines.last().box.bottom }
            if (target != null) target.lines += l else paras += Para(mutableListOf(l))
        }
        return paras.sortedWith(compareBy({ it.box.top / 8 }, { it.box.left }))
    }

    private fun inkDist(a: Int, b: Int): Int {
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        return abs(ch(a, 16) - ch(b, 16)) + abs(ch(a, 8) - ch(b, 8)) + abs(ch(a, 0) - ch(b, 0))
    }

    /** Unreadable text: wrapped lines of one paragraph by geometry alone (same column, same size, tight pitch). */
    private fun lum(c: Int) = (0.3f * ((c shr 16) and 0xFF) + 0.59f * ((c shr 8) and 0xFF) + 0.11f * (c and 0xFF))

    private fun continuesGeo(p: Para, l: OcrLine): Boolean {
        val prev = p.lines.last(); val h = p.lines.map { it.box.height() }.sorted()[p.lines.size / 2].toFloat()
        val ratio = l.box.height() / h
        // Thai/Devanagari marks above and below make neighbouring rows of one paragraph differ by up to ~1.7x.
        if (ratio < 0.55f || ratio > 1.8f) return false
        val gap = l.box.top - prev.box.bottom
        if (gap > 1.2f * h || gap < -0.35f * h) return false
        val pb = p.box
        // Right-to-left text (Arabic, Hebrew) is right-aligned: its wrapped lines share the right edge, not the left.
        val rtl = isRtl(l.text) || isRtl(prev.text)
        if (rtl) { if (abs(l.box.right - pb.right) > 0.9f * h) return false }
        else if (abs(l.box.left - pb.left) > 0.9f * h) return false
        // Running text mixes black words with blue links, so only a clear brightness step plus a smaller size
        // (a white title over its grey subtitle) splits the rows.
        if (prev.ink != 0 && l.ink != 0 && abs(lum(prev.ink) - lum(l.ink)) > 70 && (ratio < 0.95f || l.box.height() > 1.05f * prev.box.height() && lum(l.ink) > lum(prev.ink))) return false
        if (prev.box.width() < 6f * h) return false
        // The line above must be a wrapped line: well over half the column wide (a long next word can cut it short).
        return prev.box.width() >= 0.55f * max(pb.width(), l.box.width())
    }

    fun isRtl(t: String): Boolean = t.count { it in '\u0590'..'\u08FF' || it in '\uFB1D'..'\uFDFF' || it in '\uFE70'..'\uFEFF' } * 2 > t.count { it.isLetter() }

    private fun continues(p: Para, l: OcrLine, screenMaxRight: Int): Boolean {
        val prev = p.lines.last()
        val h = prev.box.height().toFloat()
        val ratio = l.box.height() / h
        val first = l.text.firstOrNull() ?: return false
        val lower = first.isLowerCase()
        val end = prev.text.trim().lastOrNull() ?: return false
        if (end == '%') return false
        val gap = l.box.top - prev.box.bottom
        // Stacked accents can shrink/grow a plain line by ~20%; accept when clearly continuing a sentence.
        val softCont = lower && gap < 0.5f * h && abs(l.box.left - prev.box.left) < 0.5f * h && end !in ".。!！?？:："
        val tight = gap < 0.6f * h && abs(l.box.left - prev.box.left) < 0.5f * h && prev.box.width() > 10f * h
        if (ratio < (if (softCont) 0.74f else 0.84f) || (ratio > 1.2f && !(tight && ratio < 1.45f))) return false
        // A sentence that runs on into a link-coloured word ("…an equivalent / target-language text") is still one
        // paragraph: a lowercase start right under a long line, on the same left edge, overrides the colour step.
        val runOn = lower && abs(l.box.left - prev.box.left) < 0.5f * h && gap < 1.0f * h && prev.box.width() > 8f * h
        if (!runOn && prev.ink != 0 && l.ink != 0 && inkDist(prev.ink, l.ink) > 125 && (ratio < 0.94f || ratio > 1.06f)) return false
        if (gap > (if (lower) 1.4f else 1.1f) * h || gap < -0.3f * h) return false
        val pb = p.box
        val dl = l.box.left - pb.left
        // Same left edge, or a hanging indent when the line clearly continues a sentence.
        if (abs(dl) > 1.2f * h && !(lower && dl > 0 && dl < 4f * h)) return false
        val sameTightHeading = gap < 0.35f * h && abs(dl) < 0.4f * h && ratio in 0.9f..1.1f && end !in ".。!！?？:："
        if (!lower && l.box.right > pb.right + 2f * h && p.lines.size > 1 && !sameTightHeading) return false
        // The previous line must be a wrapped line of running text: long, and reaching near the paragraph's right edge.
        if (prev.box.width() < 6f * h) return false
        val tightCol = abs(l.box.left - prev.box.left) < 0.4f * h && gap < 0.6f * h
        if (!lower && p.lines.size > 1 && prev.box.right < pb.right - (if (tightCol) 3.2f else 2.5f) * h) return false
        // A line ending a sentence/item with clear room on the right is a hard line break, not a soft wrap.
        if (end in ".。!！?？:：" && !lower && prev.box.right < maxOf(pb.right - 0.8f * h, screenMaxRight - 4.5f * h)) return false
        if ((end == '.' || end == '。' || end == ':' || end == '：') && first.isUpperCase() && prev.box.right < pb.right - 1.5f * h) return false
        return true
    }
}
