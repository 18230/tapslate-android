package com.gaoqi.screentranslator

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The app's own UI language. Empty = follow the system. Android 13+ stores it with the system's
 * per-app language setting (also reachable from system Settings); older versions keep it in prefs.
 */
object AppLocale {
    /** Same list as res/xml/locales_config.xml. */
    val tags = listOf("en", "zh-Hans", "zh-Hant", "ja", "ko", "es", "fr", "de", "pt", "ru", "ar", "hi", "id", "vi", "th", "tr", "it")

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun current(c: Context): String =
        if (Build.VERSION.SDK_INT >= 33) {
            val l = c.getSystemService(LocaleManager::class.java).applicationLocales
            if (l.isEmpty) "" else match(l[0])
        } else prefs(c).getString("locale", "").orEmpty()

    fun set(c: Context, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            c.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else prefs(c).edit().putString("locale", tag).commit()
    }

    /** Pre-13: applies the stored language to a context (activity, service, application). */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = prefs(base).getString("locale", "").orEmpty()
        if (tag.isEmpty()) return base
        val loc = Locale.forLanguageTag(tag)
        Locale.setDefault(loc)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc); cfg.setLayoutDirection(loc)
        return base.createConfigurationContext(cfg)
    }

    private fun match(l: Locale): String {
        val t = l.toLanguageTag()
        if (t in tags) return t
        if (l.language == "zh") return if (l.script == "Hant" || l.country in setOf("TW", "HK", "MO")) "zh-Hant" else "zh-Hans"
        if (l.language == "in") return "id"
        return tags.firstOrNull { it == l.language } ?: t
    }
}
