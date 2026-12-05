package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.translate.Language

/** Target languages for the LLM provider: label in its own script, plus the English name used in the prompt. */
object LlmLanguages {
    private val table = listOf(
        Triple("zh-Hans", "简体中文", "Simplified Chinese (as used in mainland China)"),
        Triple("zh-Hant", "繁體中文", "Traditional Chinese (as used in Taiwan)"),
        Triple("en", "English", "English"),
        Triple("ja", "日本語", "Japanese"),
        Triple("ko", "한국어", "Korean"),
        Triple("fr", "Français", "French"),
        Triple("de", "Deutsch", "German"),
        Triple("es", "Español", "Spanish"),
        Triple("pt-BR", "Português (Brasil)", "Brazilian Portuguese"),
        Triple("pt-PT", "Português (Portugal)", "European Portuguese"),
        Triple("it", "Italiano", "Italian"),
        Triple("ru", "Русский", "Russian"),
        Triple("ar", "العربية", "Modern Standard Arabic"),
        Triple("hi", "हिन्दी", "Hindi"),
        Triple("bn", "বাংলা", "Bengali"),
        Triple("ur", "اردو", "Urdu"),
        Triple("fa", "فارسی", "Persian"),
        Triple("tr", "Türkçe", "Turkish"),
        Triple("th", "ไทย", "Thai"),
        Triple("vi", "Tiếng Việt", "Vietnamese"),
        Triple("id", "Bahasa Indonesia", "Indonesian"),
        Triple("ms", "Bahasa Melayu", "Malay"),
        Triple("fil", "Filipino", "Filipino (Tagalog)"),
        Triple("nl", "Nederlands", "Dutch"),
        Triple("pl", "Polski", "Polish"),
        Triple("uk", "Українська", "Ukrainian"),
        Triple("cs", "Čeština", "Czech"),
        Triple("ro", "Română", "Romanian"),
        Triple("hu", "Magyar", "Hungarian"),
        Triple("el", "Ελληνικά", "Greek"),
        Triple("sv", "Svenska", "Swedish"),
        Triple("da", "Dansk", "Danish"),
        Triple("no", "Norsk", "Norwegian (Bokmål)"),
        Triple("fi", "Suomi", "Finnish"),
        Triple("he", "עברית", "Hebrew"),
    )
    val all: List<Language> = table.map { Language(it.first, it.second) }
    fun englishName(code: String): String = table.firstOrNull { it.first == code }?.third ?: "Simplified Chinese"
}
