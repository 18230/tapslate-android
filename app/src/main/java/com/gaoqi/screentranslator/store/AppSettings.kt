package com.gaoqi.screentranslator.store

import android.content.Context
import com.gaoqi.screentranslator.translate.ImageTranslationProvider
import com.gaoqi.screentranslator.translate.ProviderRegistry

/** Non-secret preferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    var providerId: String
        get() = prefs.getString("provider", ProviderRegistry.default.id)!!
        set(v) = prefs.edit().putString("provider", v).apply()

    var targetLanguage: String
        get() = prefs.getString("target", null) ?: systemTarget()
        set(v) = prefs.edit().putString("target", v).apply()

    var bubbleX: Int
        get() = prefs.getInt("bubbleX", -1)
        set(v) = prefs.edit().putInt("bubbleX", v).apply()

    var bubbleY: Int
        get() = prefs.getInt("bubbleY", -1)
        set(v) = prefs.edit().putInt("bubbleY", v).apply()

    /** First run: translate into the phone's own language. */
    private fun systemTarget(): String {
        val l = java.util.Locale.getDefault()
        val lang = l.language
        return when {
            lang == "zh" -> if (l.script == "Hant" || l.country in setOf("TW", "HK", "MO")) "zh-Hant" else "zh-Hans"
            lang == "pt" -> if (l.country == "BR") "pt-BR" else "pt-PT"
            lang in setOf("nb", "nn", "no") -> "no"
            lang == "iw" || lang == "he" -> "he"
            lang == "in" || lang == "id" -> "id"
            lang == "tl" || lang == "fil" -> "fil"
            else -> lang
        }
    }

    val provider: ImageTranslationProvider get() = ProviderRegistry.get(providerId)

    fun config(p: ImageTranslationProvider = provider): Map<String, String> {
        val saved = secure.providerConfig(p.id, p.configFields.map { it.key })
        return p.configFields.associate { f -> f.key to saved[f.key].orEmpty().ifBlank { f.default } }
    }

    fun saveConfig(p: ImageTranslationProvider, values: Map<String, String>) = secure.saveProviderConfig(p.id, values)

    /** Target code valid for the provider (falls back to its first language). */
    fun target(p: ImageTranslationProvider = provider): String =
        p.languages.firstOrNull { it.code == targetLanguage }?.code ?: p.languages.firstOrNull { it.code == "en" }?.code ?: p.languages.first().code
}
