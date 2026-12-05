package com.gaoqi.screentranslator.translate.llm

import android.graphics.Rect
import kotlin.math.abs

/** A paragraph (or a single UI label): consecutive OCR lines that wrap into one another. */
class Para(val lines: MutableList<OcrLine>) {
    val box: Rect get() = Rect(lines[0].box).apply { lines.forEach { union(it.box) } }
    /** Median line height in px. */
    val lineHeight: Int get() = lines.map { it.box.height() }.sorted()[lines.size / 2]
    val text: String get() = TextJoin.join(lines.map { it.text })
}

object TextJoin {
    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
            b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA ||
            b == Character.UnicodeBlock.HANGUL_SYLLABLES || b == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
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
    fun group(lines: List<OcrLine>): List<Para> {
        val paras = ArrayList<Para>()
        // Keep ML Kit's block split (it already separates columns / UI regions), then refine inside each block.
        lines.groupBy { it.block }.values.forEach { blockLines ->
            var cur: Para? = null
            for (l in blockLines.sortedBy { it.box.top }) {
                val c = cur
                if (c != null && continues(c, l)) c.lines += l
                else Para(mutableListOf(l)).also { cur = it; paras += it }
            }
        }
        // Reading order: top to bottom, then left to right.
        return paras.sortedWith(compareBy({ it.box.top / 8 }, { it.box.left }))
    }

    private fun continues(p: Para, l: OcrLine): Boolean {
        val prev = p.lines.last()
        val h = prev.box.height().toFloat()
        val ratio = l.box.height() / h
        if (ratio < 0.75f || ratio > 1.33f) return false
        val gap = l.box.top - prev.box.bottom
        if (gap > 0.9f * h || gap < -0.5f * h) return false
        val pb = p.box
        if (abs(l.box.left - pb.left) > 1.6f * h) return false
        // The previous line must be a wrapped line of running text: long, and reaching the paragraph's right edge.
        if (prev.box.width() < 6f * h) return false
        if (p.lines.size > 1 && prev.box.right < pb.right - 2.5f * h) return false
        return true
    }
}
