package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.gaoqi.screentranslator.BuildConfig
import com.gaoqi.screentranslator.image.PreparedImage
import com.gaoqi.screentranslator.translate.BitmapTranslationProvider
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.ConfigField
import com.gaoqi.screentranslator.translate.ImageConstraints
import com.gaoqi.screentranslator.translate.ImageTranslationProvider
import com.gaoqi.screentranslator.translate.TranslateException

/** On-device OCR → one LLM call for the whole screen (with context) → translations typeset back in place. */
object LlmOverlayProvider : ImageTranslationProvider, BitmapTranslationProvider {
    override val id = "llm"
    override val displayName get() = App.str(R.string.llm_name)
    override val description get() = App.str(R.string.llm_desc)
    override val consoleUrl: String? = null
    override val configFields get() = listOf(
        ConfigField("baseUrl", App.str(R.string.llm_base), App.str(R.string.llm_base_hint), default = BuildConfig.LLM_BASE_URL),
        ConfigField("apiKey", App.str(R.string.llm_key), App.str(R.string.llm_key_hint), secret = true, default = BuildConfig.LLM_API_KEY),
        ConfigField("model", App.str(R.string.llm_model), App.str(R.string.llm_model_hint), default = BuildConfig.LLM_MODEL),
    )
    override val languages = LlmLanguages.all
    override val constraints = ImageConstraints(minSide = 1, maxSide = 8192, maxAspect = 100f, maxBytes = Int.MAX_VALUE)

    override fun translate(image: PreparedImage, targetCode: String, config: Map<String, String>, cancel: CancelToken): Bitmap {
        val bmp = BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size) ?: throw TranslateException(App.str(R.string.err_image))
        return translateBitmap(bmp, targetCode, config, cancel, 0)
    }

    /** Debug builds: the last screen's OCR paragraphs and their translations. */
    @Volatile var lastDebug: String = ""

    override fun translateBitmap(src: Bitmap, targetCode: String, config: Map<String, String>, cancel: CancelToken, skipTop: Int): Bitmap {
        val lines = OcrEngine.recognize(src, cancel)
            .filter { it.box.top >= skipTop && it.text.any { c -> c.isLetter() } }
        cancel.throwIfCancelled()
        if (lines.isEmpty()) throw TranslateException(App.str(R.string.err_no_text))
        val paras = LayoutGrouper.group(lines)
        val translations = LlmClient.translate(paras.map { it.text }, targetCode, config, cancel)
        OverlayRenderer.errors.clear()
        if (BuildConfig.DEBUG) lastDebug = paras.indices.joinToString("\n") { i -> "${paras[i].box.toShortString()} [${paras[i].text}] -> [${translations.getOrNull(i)}]" }
        cancel.throwIfCancelled()
        return OverlayRenderer.render(src, paras, translations).also {
            if (BuildConfig.DEBUG) lastDebug += "\n---\n" + OverlayRenderer.errors.joinToString("\n")
        }
    }
}
