package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import android.graphics.Bitmap
import com.gaoqi.screentranslator.BuildConfig
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.ConfigField
import com.gaoqi.screentranslator.translate.ImageTranslationProvider
import com.gaoqi.screentranslator.translate.TranslateException

/** On-device OCR → one LLM call for the whole screen (with context) → translations typeset back in place. */
object LlmOverlayProvider : ImageTranslationProvider {
    override val id = "llm"
    override val configFields get() = listOf(
        ConfigField("baseUrl", App.str(R.string.llm_base), App.str(R.string.llm_base_hint), default = BuildConfig.LLM_BASE_URL),
        ConfigField("apiKey", App.str(R.string.llm_key), App.str(R.string.llm_key_hint), secret = true, default = BuildConfig.LLM_API_KEY),
        ConfigField("model", App.str(R.string.llm_model), App.str(R.string.llm_model_hint), default = BuildConfig.LLM_MODEL),
    )
    override val languages = LlmLanguages.all


    /** Debug builds: the last screen's OCR paragraphs and their translations. */
    @Volatile var lastDebug: String = ""

    override fun testConnection(config: Map<String, String>, cancel: CancelToken): Long =
        LlmClient.testConnection(config, cancel)

    override fun translateBitmap(src: Bitmap, targetCode: String, config: Map<String, String>, cancel: CancelToken, skipTop: Int, skipBottom: Int): Bitmap {
        val px = PixelBuffer(src)
        val ocr = OcrEngine.recognize(src, cancel, px)
        val bottomCut = (src.height - skipBottom.coerceAtLeast(0)).coerceAtLeast(skipTop + 1)
        val lines = ocr.lines.filter {
            it.box.top >= skipTop && it.box.centerY() < bottomCut && (ocr.garbled || it.text.any { c -> c.isLetter() })
        }
        cancel.throwIfCancelled()
        if (lines.isEmpty()) throw TranslateException(App.str(R.string.err_no_text))
        val paras = LayoutGrouper.group(lines, geometric = ocr.geometricLayout)
        // Script the on-device OCR cannot read (Cyrillic, Thai, Greek, Hebrew…): let the model read the screenshot.
        val garbled = ocr.garbled
        val vision = if (garbled) LlmClient.vision(src, paras.map { it.box }) else null
        // Room for each single-line UI item: its own width plus modest growth, in characters of the target script.
        val cjkTarget = targetCode.startsWith("zh") || targetCode.startsWith("ja") || targetCode.startsWith("ko")
        val limits = paras.map { p ->
            if (p.lines.size != 1 || p.text.length > 80) 0 else {
                val lh = p.lineHeight.coerceAtLeast(8)
                val room = minOf(p.box.width() * 1.4f, src.width * 0.96f - p.box.left)
                (room / (lh * if (cjkTarget) 0.95f else 0.5f)).toInt().coerceAtLeast(2)
            }
        }
        val res = LlmClient.translate(paras.map { it.text }, targetCode, config, cancel, vision, limits)
        // Chevrons, dots and arrows the model copied from the strip are UI chrome, not text: drop them.
        val chrome = Regex("^[\\s>›»•●·→<‹«]+|[\\s>›»•●·→<‹«]+$")
        val translations = if (vision == null) res.translations else fixDollar(res.translations.map { it.replace(chrome, "") }, paras.map { it.text }, res.sources)
        if (BuildConfig.DEBUG) OverlayRenderer.errors.clear()
        // What the model read decides the source script (glyph size reference) on unreadable screens.
        if (vision != null) paras.forEachIndexed { i, p -> res.sources.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { p.readText = it } }
        if (BuildConfig.DEBUG) lastDebug = "vision=$garbled\n" + lines.joinToString("\n") { "L ${it.box.toShortString()} b${it.block}" } + "\n" + paras.indices.joinToString("\n") { i -> "${paras[i].box.toShortString()} [${paras[i].text}] -> [${translations.getOrNull(i)}]" }
        cancel.throwIfCancelled()
        return OverlayRenderer.render(src, paras, translations, px, skipBottom, skipTop).also {
            if (BuildConfig.DEBUG) lastDebug += "\n---\n" + OcrEngine.debug + OverlayRenderer.errors.joinToString("\n")
        }
    }

    /**
     * Small strips sometimes show "$" as "S": "$BTC" comes back as "SBTC". An upper-case word that is "S" plus a
     * word standing on its own elsewhere on the screen ("BTC") is that word with a dollar sign, unless "S…" itself
     * also stands on its own somewhere (then it is a real word).
     */
    internal fun fixDollar(ts: List<String>, ocr: List<String>, sources: List<String> = emptyList()): List<String> {
        val word = Regex("(?<![A-Za-z$])[A-Z][A-Z0-9]{1,9}(?![A-Za-z0-9])")
        fun words(l: List<String>) = l.flatMap { t -> word.findAll(t).map { it.value }.toList() }.toSet()
        val ocrWords = words(ocr)
        val all = words(ocr + ts + sources)
        val bad = Regex("(?<![A-Za-z$])S([A-Z][A-Z0-9]{1,9})(?![A-Za-z0-9])")
        return ts.map { t -> bad.replace(t) { m -> if (m.groupValues[1] in all && m.value !in ocrWords) "$" + m.groupValues[1] else m.value } }
    }
}
