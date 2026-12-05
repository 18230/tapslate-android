package com.gaoqi.screentranslator.translate

import android.graphics.Bitmap
import com.gaoqi.screentranslator.image.PreparedImage

/** A configurable field a provider needs (API key, region, endpoint...). Rendered generically in settings. */
data class ConfigField(
    val key: String,
    val label: String,
    val hint: String = "",
    val secret: Boolean = false,
    val required: Boolean = true,
    /** Used when the user has not entered a value. */
    val default: String = "",
)

/** Target language, identified by a provider-neutral BCP-47-ish code. Each provider maps it to its own code. */
data class Language(val code: String, val label: String)

object Languages {
    val ZH_HANS = Language("zh-Hans", "简体中文")
    val ZH_HANT = Language("zh-Hant", "繁體中文")
    val EN = Language("en", "English")
    val JA = Language("ja", "日本語")
    val KO = Language("ko", "한국어")
}

/** Image limits a provider accepts; the pipeline pads/scales/compresses to fit. */
data class ImageConstraints(
    val minSide: Int,
    val maxSide: Int,
    val maxAspect: Float,
    val maxBytes: Int,
)

/** [fatal]: a definite answer from the service (bad key, quota...) that a retry will not fix. */
class TranslateException(message: String, val fatal: Boolean = false) : Exception(message)

/** Cooperative cancellation shared between UI and the network thread. */
class CancelToken {
    @Volatile var isCancelled = false
        private set
    private val hooks = mutableListOf<() -> Unit>()

    fun onCancel(hook: () -> Unit) {
        synchronized(hooks) { if (isCancelled) hook() else hooks += hook }
    }

    fun cancel() {
        val run = synchronized(hooks) {
            if (isCancelled) return
            isCancelled = true
            hooks.toList().also { hooks.clear() }
        }
        run.forEach { runCatching(it) }
    }

    fun throwIfCancelled() { if (isCancelled) throw CancelledException() }
}

class CancelledException : Exception("cancelled")

/**
 * An image-translation backend: takes a screenshot region, returns the same image with the text
 * translated in place. To add a platform, implement this and register it in [ProviderRegistry].
 */
interface ImageTranslationProvider {
    val id: String
    val displayName: String
    /** One line shown under the provider in settings. */
    val description: String
    /** Where the user enables the service / gets credentials. */
    val consoleUrl: String?
    val configFields: List<ConfigField>
    val languages: List<Language>
    val constraints: ImageConstraints

    fun isConfigured(config: Map<String, String>): Boolean =
        configFields.filter { it.required }.all { !config[it.key].isNullOrBlank() }

    /**
     * Blocking call, run off the main thread. Returns the translated image at the size of
     * [PreparedImage.bytes] (padding included; the caller removes it).
     */
    fun translate(image: PreparedImage, targetCode: String, config: Map<String, String>, cancel: CancelToken): Bitmap
}

/** A provider that works on the raw screenshot (no upload encoding) and draws the result itself. */
interface BitmapTranslationProvider {
    /** Blocking. [skipTop] px at the top (status bar) are left untouched. */
    fun translateBitmap(src: Bitmap, targetCode: String, config: Map<String, String>, cancel: CancelToken, skipTop: Int): Bitmap
}
