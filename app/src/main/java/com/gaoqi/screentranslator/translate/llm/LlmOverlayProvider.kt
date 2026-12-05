package com.gaoqi.screentranslator.translate.llm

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
    override val displayName = "大模型翻译"
    override val description = "本地识字 · 大模型翻译 · 原位排版"
    override val consoleUrl: String? = null
    override val configFields = listOf(
        ConfigField("baseUrl", "接口地址", "OpenAI 兼容地址，例如 https://…/v1", default = BuildConfig.LLM_BASE_URL),
        ConfigField("apiKey", "API 密钥", "大模型服务的 API Key", default = BuildConfig.LLM_API_KEY),
        ConfigField("model", "模型 ID", "例如 deepseek-ai/deepseek-v4.1-flash-1017", default = BuildConfig.LLM_MODEL),
    )
    override val languages = LlmLanguages.all
    override val constraints = ImageConstraints(minSide = 1, maxSide = 8192, maxAspect = 100f, maxBytes = Int.MAX_VALUE)

    override fun translate(image: PreparedImage, targetCode: String, config: Map<String, String>, cancel: CancelToken): Bitmap {
        val bmp = BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size) ?: throw TranslateException("截图无法读取。")
        return translateBitmap(bmp, targetCode, config, cancel, 0)
    }

    /** Debug builds: the last screen's OCR paragraphs and their translations. */
    @Volatile var lastDebug: String = ""

    override fun translateBitmap(src: Bitmap, targetCode: String, config: Map<String, String>, cancel: CancelToken, skipTop: Int): Bitmap {
        val lines = OcrEngine.recognize(src, cancel)
            .filter { it.box.top >= skipTop && it.text.any { c -> c.isLetter() } }
        cancel.throwIfCancelled()
        if (lines.isEmpty()) throw TranslateException("没有识别到需要翻译的文字。")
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
