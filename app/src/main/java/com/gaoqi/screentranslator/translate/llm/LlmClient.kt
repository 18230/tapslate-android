package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.CancelledException
import com.gaoqi.screentranslator.translate.TranslateException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** OpenAI-compatible chat-completions client that translates a list of strings in one shot, with context. */
object LlmClient {
    private const val MAX_ITEMS = 200
    private const val MAX_CHARS = 9000

    fun translate(texts: List<String>, target: String, config: Map<String, String>, cancel: CancelToken): List<String> {
        val base = config["baseUrl"].orEmpty().trim().trimEnd('/')
        val key = config["apiKey"].orEmpty().trim()
        val model = config["model"].orEmpty().trim()
        if (base.isEmpty() || key.isEmpty() || model.isEmpty()) throw TranslateException(App.str(R.string.err_llm_config), fatal = true)
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val lang = LlmLanguages.englishName(target)

        // Split very busy screens into chunks and run them in parallel.
        val chunks = ArrayList<IntRange>()
        var start = 0; var chars = 0
        texts.forEachIndexed { i, t ->
            if (i > start && (i - start >= MAX_ITEMS || chars + t.length > MAX_CHARS)) { chunks += start until i; start = i; chars = 0 }
            chars += t.length
        }
        chunks += start until texts.size

        val results = arrayOfNulls<List<String>>(chunks.size)
        val errors = arrayOfNulls<Throwable>(chunks.size)
        val threads = chunks.mapIndexed { ci, r ->
            Thread {
                try { results[ci] = callWithRetry(url, key, model, lang, texts.subList(r.first, r.last + 1), cancel) }
                catch (t: Throwable) { errors[ci] = t }
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        cancel.throwIfCancelled()
        errors.firstOrNull { it != null }?.let { throw it }
        return results.flatMap { it!! }
    }

    private fun callWithRetry(url: String, key: String, model: String, lang: String, items: List<String>, cancel: CancelToken): List<String> {
        val first = runCatching { call(url, key, model, lang, items, cancel) }
        first.getOrNull()?.let { return it }
        val e = first.exceptionOrNull()!!
        if (e is CancelledException || (e is TranslateException && e.fatal)) throw e
        return call(url, key, model, lang, items, cancel) // one retry for a malformed answer / flaky network
    }

    private fun systemPrompt(lang: String) = """
        You are a professional app and web localizer. The user message is a JSON object mapping ids to text that OCR read from ONE phone screenshot, in reading order (top to bottom, left to right). The source language can be anything and may be mixed. Translate every value into $lang.
        How to translate:
        - First read ALL items together to understand what screen this is (settings page, article, chat, shop, game…). Use that context for every item: consistent terminology, the right sense of ambiguous words, and the standard wording that major apps use in $lang for buttons, menus, tabs and system settings.
        - Short items are usually UI labels, buttons or menu entries: keep them short and idiomatic (e.g. a button stays a short verb phrase). Long items are running text: translate naturally and fluently, faithful to the meaning.
        - Each translation is drawn back in the space of its original, so prefer the more concise of equally good wordings.
        - Return an item unchanged if it is already in $lang, or is only a number, price, time, date, URL, email, file name, code, username, hashtag, or a brand/app/product name.
        - Keep numbers, units, punctuation style and placeholders correct for $lang. Silently fix obvious OCR errors (wrong letters, missing spaces, a search icon read as a leading \"Q\", look-alike characters such as 顶 for 项). A user's display name or nickname next to an avatar is a username: keep it unchanged.
        Output ONLY a JSON object with exactly the same ids, each mapped to its translation as a plain string. Never merge, split, drop or reorder ids. No explanations.
    """.trimIndent()

    private fun call(url: String, key: String, model: String, lang: String, items: List<String>, cancel: CancelToken): List<String> {
        cancel.throwIfCancelled()
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0)
            .put("stream", false)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt(lang)))
                .put(JSONObject().put("role", "user").put("content", JSONObject().apply { items.forEachIndexed { i, t -> put((i + 1).toString(), t) } }.toString())))
            .toString().toByteArray(Charsets.UTF_8)
        val conn = URL(url).openConnection() as HttpURLConnection
        cancel.onCancel { conn.disconnect() }
        val text = try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> App.str(R.string.hint_auth)
                    404 -> App.str(R.string.hint_not_found)
                    429 -> App.str(R.string.hint_rate)
                    in 500..599 -> App.str(R.string.hint_server)
                    else -> ""
                }
                throw TranslateException(App.str(R.string.err_llm_http, code, hint).trim(), fatal = true)
            }
            conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } catch (e: IOException) {
            if (cancel.isCancelled) throw CancelledException()
            throw TranslateException(App.str(R.string.err_network))
        } finally {
            conn.disconnect()
        }
        cancel.throwIfCancelled()
        return parse(text, items)
    }

    /** Pulls the model's text out of the response (string content or content parts) and reads {"t": [...]}. */
    fun parse(response: String, items: List<String>): List<String> {
        val root = runCatching { JSONObject(response) }.getOrNull() ?: throw TranslateException(App.str(R.string.err_parse))
        val msg = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw TranslateException(App.str(R.string.err_empty))
        var content = when (val c = msg.opt("content")) {
            is String -> c
            is JSONArray -> buildString {
                for (i in 0 until c.length()) {
                    val part = c.optJSONObject(i) ?: continue
                    if (part.optString("type") == "text") append(part.optString("text"))
                }
            }
            else -> ""
        }
        content = content.replace(Regex("(?s)<think>.*?</think>"), "").trim()
        val s = content.indexOf('{'); val e = content.lastIndexOf('}')
        val obj = if (s >= 0 && e > s) runCatching { JSONObject(content.substring(s, e + 1)) }.getOrNull() else null
        if (obj == null) throw IllegalStateException("bad model output")
        val arr = obj.optJSONArray("t")
        return items.indices.map { i ->
            val v = if (arr != null) arr.optString(i, "") else obj.optString((i + 1).toString(), "")
            v.ifBlank { items[i] }
        }
    }
}
