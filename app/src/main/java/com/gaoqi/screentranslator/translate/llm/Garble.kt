package com.gaoqi.screentranslator.translate.llm

/**
 * Detects OCR output from a script the on-device models cannot read. ML Kit turns Cyrillic into Latin
 * look-alikes ("IlepeBoA") and Thai into nonsense mixing Latin, digits, diacritics and stray CJK.
 */
object Garble {
    private fun isCjk(c: Char) = c.code in 0x3040..0x30FF || c.code in 0x4E00..0x9FFF || c.code in 0xAC00..0xD7AF

    /** A word that no real language writes: case flips inside it, digits glued into letters, CJK glued into Latin. */
    fun badWord(w: String): Boolean {
        val letters = w.filter { it.isLetter() }
        if (letters.length < 3) return false
        val latin = letters.count { it.code < 0x250 }
        val cjk = letters.count { isCjk(it) }
        if (latin > 0 && cjk > 0) return true
        if (latin < letters.length * 0.8f) return false
        var flips = 0
        for (i in 1 until w.length) if (w[i - 1].isLowerCase() && w[i].isUpperCase()) flips++
        if (flips >= 1 && !(w.first().isUpperCase() && flips == 1 && w.length > 4 && w.drop(1).count { it.isUpperCase() } == 1)) return true // iPhone, YouTube stay fine
        if (w.any { it.isDigit() } && letters.length >= 3 && w.indexOfFirst { it.isDigit() } in 1 until w.length - 1) return true
        if (letters.count { it.code in 0x100..0x24F || it.code in 0x1E00..0x1EFF } >= 1 && w.count { it.isUpperCase() } >= 2) return true
        return false
    }

    fun screenLooksGarbled(texts: List<String>): Boolean {
        val words = texts.flatMap { t -> t.split(' ', '(', ')', ',', '.', ':', '/').filter { it.length >= 3 } }
        if (words.size < 6) return false
        val bad = words.count { badWord(it) }
        return bad >= 4 && bad >= words.size * 0.18f
    }
}
