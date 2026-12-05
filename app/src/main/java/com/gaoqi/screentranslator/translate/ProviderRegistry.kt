package com.gaoqi.screentranslator.translate

import com.gaoqi.screentranslator.translate.baidu.BaiduImageProvider
import com.gaoqi.screentranslator.translate.llm.LlmOverlayProvider

/** All available translation platforms. Add new providers here. */
object ProviderRegistry {
    val all: List<ImageTranslationProvider> = listOf(
        LlmOverlayProvider,
        BaiduImageProvider,
    )

    val default: ImageTranslationProvider get() = all.first()

    fun get(id: String?): ImageTranslationProvider = all.firstOrNull { it.id == id } ?: default
}
