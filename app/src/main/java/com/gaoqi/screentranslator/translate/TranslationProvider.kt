package com.gaoqi.screentranslator.translate

import android.graphics.Bitmap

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

/** The translation backend: takes the raw screenshot and returns it with the text translated in place. */
interface ImageTranslationProvider {
    val id: String
    val configFields: List<ConfigField>
    val languages: List<Language>

    fun isConfigured(config: Map<String, String>): Boolean =
        configFields.filter { it.required }.all { !config[it.key].isNullOrBlank() }

    /** Verifies credentials and connectivity off the main thread; returns round-trip latency in ms or throws [TranslateException]. */
    fun testConnection(config: Map<String, String>, cancel: CancelToken): Long = 0L

    /** Blocking, run off the main thread. [skipTop] px at top and [skipBottom] px at bottom are left untouched. */
    fun translateBitmap(
        src: Bitmap,
        targetCode: String,
        config: Map<String, String>,
        cancel: CancelToken,
        skipTop: Int,
        skipBottom: Int = 0,
    ): Bitmap
}
