package com.gaoqi.screentranslator.translate.llm

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.BuildConfig
import com.gaoqi.screentranslator.R
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.CancelledException
import com.gaoqi.screentranslator.translate.TranslateException
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** OpenAI-compatible chat-completions client that translates a list of strings in one shot, with context. */
object LlmClient {
    private const val MAX_ITEMS = 200
    private const val MAX_CHARS = 9000

    /**
     * Screenshot attached when the on-device OCR could not read the script (Russian, Thai, Greek, Hebrew…):
     * the model reads each box from the image itself and translates that.
     */
    class Vision(val jpegBase64: String)
    @Volatile var lastVisionJpeg: ByteArray? = null
    @Volatile var lastRaw: String = ""

    /**
     * One image listing every box as its own numbered strip ("[3]" then the cropped text), so the model maps
     * each id to the right text without guessing coordinates.
     */
    fun vision(src: Bitmap, boxes: List<Rect>): Vision {
        // Sized for upload speed: 26 px lines, 900 px wide, grey JPEG q60 (~70 KB a screen) still reads digits and $.
        val lineH = 26f; val tagW = 66; val maxW = 900; val gap = 7
        val crops = boxes.map { b0 ->
            val pad = (b0.height().coerceAtMost(80) * 0.12f).toInt().coerceAtLeast(2)
            val b = Rect(b0.left - pad, b0.top - pad, b0.right + pad, b0.bottom + pad).apply { intersect(0, 0, src.width, src.height) }
            // Scale so one text line is about lineH tall; a multi-line paragraph keeps its lines.
            val lines = (b0.height() / minOf(b0.height().toFloat(), 80f)).coerceAtLeast(1f)
            var k = lineH * lines / b.height().coerceAtLeast(1)
            if (b.width() * k > maxW - tagW) k = (maxW - tagW).toFloat() / b.width()
            Triple(b, k, maxOf(lineH.toInt(), (b.height() * k).toInt()))
        }
        val total = crops.sumOf { it.third + gap } + gap
        val out = Bitmap.createBitmap(maxW, total.coerceAtMost(6000), Bitmap.Config.RGB_565)
        val c = android.graphics.Canvas(out); c.drawColor(android.graphics.Color.rgb(128, 128, 128))
        val tag = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 20f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val tagBg = android.graphics.Paint().apply { color = android.graphics.Color.rgb(200, 0, 0) }
        val grey = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) }) }
        var y = gap
        crops.forEachIndexed { i, (b, k, h) ->
            if (y + h > out.height) return@forEachIndexed
            c.drawRect(0f, y.toFloat(), (tagW - 8).toFloat(), (y + h).toFloat(), tagBg)
            c.drawText("[${i + 1}]", 8f, y + h / 2f + 7f, tag)
            c.drawBitmap(src, b, android.graphics.RectF(tagW.toFloat(), y.toFloat(), tagW + b.width() * k, y + b.height() * k), grey)
            y += h + gap
        }
        val bytes = java.io.ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 60, bytes)
        if (BuildConfig.DEBUG) lastVisionJpeg = bytes.toByteArray()
        lastRaw = ""
        return Vision(Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
    }

    /** Vision mode: the source text the model read in each box (same order as the last translate call). */
    @Volatile var lastSources: List<String> = emptyList()

    fun translate(texts: List<String>, target: String, config: Map<String, String>, cancel: CancelToken, vision: Vision? = null): List<String> {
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
                try { results[ci] = callWithRetry(url, key, model, lang, texts.subList(r.first, r.last + 1), cancel, vision) }
                catch (t: Throwable) { errors[ci] = t }
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        cancel.throwIfCancelled()
        errors.firstOrNull { it != null }?.let { throw it }
        val all = results.flatMap { it!! }
        lastSources = all.map { it.substringAfter('\u0000', "") }
        return all.map { it.substringBefore('\u0000') }
    }

    private fun callWithRetry(url: String, key: String, model: String, lang: String, items: List<String>, cancel: CancelToken, vision: Vision?): List<String> {
        val first = runCatching { call(url, key, model, lang, items, cancel, vision) }
        first.getOrNull()?.let { return it }
        val e = first.exceptionOrNull()!!
        if (e is CancelledException || (e is TranslateException && e.fatal)) throw e
        if (vision != null) runCatching { call(url, key, model, lang, items, cancel, vision) }.getOrNull()?.let { return it }.also { Thread.sleep(600) }
        return call(url, key, model, lang, items, cancel, vision) // one retry for a malformed answer / flaky network
    }

    private fun systemPrompt(lang: String) = """
        You are a professional app and web localizer. The user message is a JSON object mapping ids to text that OCR read from ONE phone screenshot, in reading order (top to bottom, left to right). The source language can be anything and may be mixed. Translate every value into $lang.
        How to translate:
        - First read ALL items together to understand what screen this is (settings page, article, chat, shop, game…). Use that context for every item: consistent terminology, the right sense of ambiguous words, and the standard wording that major apps use in $lang for buttons, menus, tabs and system settings.
        - Short items are usually UI labels, buttons or menu entries: keep them short and idiomatic (e.g. a button stays a short verb phrase). Long items are running text: translate naturally and fluently, faithful to the meaning.
        - Each translation is drawn back in the space of its original, so prefer the more concise of equally good wordings.
        - Return an item unchanged if it is already in $lang, or is only a number, price, time, date, URL, email, file name, code, username or hashtag.
        - Brand, app and product names: if the name is written in Latin letters (e.g. "WLAN", "ColorOS", "WeChat"), keep it unchanged. If it is in another script, give the name that app stores and major apps show in $lang: its official $lang name if it has one (百度地图 = Baidu Maps, 哔哩哔哩 = Bilibili), the translation if the name is made of ordinary words (帮助与反馈 = Help & feedback, 查找 = Find), otherwise a romanization (代练通 = Dailiantong). Never leave an app or menu name in a script $lang readers cannot read, and never replace a name with an unrelated word.
        - Some items may be OCR noise rather than text (random symbols, fragments of icons or images, e.g. "5,4>いA:L)L/A"): return those unchanged. Never invent text that is not there.
        - Keep numbers, units, punctuation style and placeholders correct for $lang. Write digits exactly as the source does (0-9 stays 0-9; never switch to Arabic-Indic, Devanagari or other numerals). Silently fix obvious OCR errors (wrong letters, missing spaces, a search icon read as a leading \"Q\", look-alike characters such as 顶 for 项). A user's display name or nickname next to an avatar is a username: keep it unchanged. OCR sometimes drops a vowel sign or accent and turns one word into another (Hindi "कॉफ़ी" coffee read as "काफ़ी" enough): when an item, above all a page heading, makes no sense next to the rest of the screen, read it as the word the context shows it must be. Space on screen is tight: each translation must fit where the original was. For UI text (menu items, settings subtitles, buttons, tabs, hints) use the shortest wording a native app in $lang would use, e.g. \"Install the new ColorOS version to experience the latest features\" -> \"Get the latest ColorOS features\"; never drop meaning from article or post text. The JSON may carry a "_max" object mapping ids to the most characters that fit in that item's space: for UI items stay within it by choosing shorter wording; never output a "_max" key.
        Output ONLY a JSON object with exactly the same ids, each mapped to its translation as a plain string. Never merge, split, drop or reorder ids. No explanations.
    """.trimIndent()

    private fun visionPrompt(lang: String) = systemPrompt(lang) + "\n" + """
        IMPORTANT: this screen is in a script the OCR cannot read (for example Russian, Ukrainian, Greek, Thai or Hebrew), so the OCR values are garbled; use them only as a hint of length. The attached image is a list of strips cut from the screenshot: the strip tagged with a red label [N] holds the real text of id N. For each id, read the text in strip [N] (all of its lines), then translate that text completely into $lang. If strip [N] holds an icon, logo or picture rather than text, return the id's value unchanged. A "${'$'}" right before letters or digits (a cashtag or a price such as ${'$'}BTC or ${'$'}5) is a dollar sign: keep it as "${'$'}" in both src and t, never read it as the letter "S". Leave arrows, chevrons, dots and toggles out of both src and t. Consecutive strips are often the wrapped lines of ONE title or sentence: translate the whole sentence once and split the translation across those ids in order, so that reading them in sequence gives the correct translation with nothing repeated. Output a JSON object mapping each id to {"src": the text you read in strip [N], "t": its translation into $lang}. The "t" value must be in $lang, never in the source language. A word cut off at the right edge of the screen (a link such as "Узнать боль…") is a truncated UI word: complete it from context ("Узнать больше" = learn more) before translating, never translate the fragment literally.
    """.trimIndent()

    /** Characters that fit in each item's space on screen (0 = no limit), sent as "_max" with the next call. */
    @Volatile var nextLimits: List<Int>? = null

    private fun call(url: String, key: String, model: String, lang: String, items: List<String>, cancel: CancelToken, vision: Vision? = null): List<String> {
        cancel.throwIfCancelled()
        val limits = nextLimits
        val userContent: Any = if (vision == null) JSONObject().apply {
            items.forEachIndexed { i, t -> put((i + 1).toString(), t) }
            if (limits != null && limits.size == items.size) JSONObject().apply { limits.forEachIndexed { i, n -> if (n > 0) put((i + 1).toString(), n) } }.takeIf { it.length() > 0 }?.let { put("_max", it) }
        }.toString()
        else JSONArray()
            .put(JSONObject().put("type", "text").put("text", JSONObject().apply {
                items.forEachIndexed { i, t ->
                    put((i + 1).toString(), t)
                }
            }.toString()))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + vision.jpegBase64)))
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0)
            .put("stream", false)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", if (vision == null) systemPrompt(lang) else visionPrompt(lang)))
                .put(JSONObject().put("role", "user").put("content", userContent)))
            .toString().toByteArray(Charsets.UTF_8)
        val conn = URL(url).openConnection() as HttpURLConnection
        cancel.onCancel { conn.disconnect() }
        val text = try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = if (vision == null) 60_000 else 90_000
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
            if (com.gaoqi.screentranslator.BuildConfig.DEBUG) android.util.Log.w("PROBE", "net: $e")
            throw TranslateException(App.str(R.string.err_network))
        } finally {
            conn.disconnect()
        }
        cancel.throwIfCancelled()
        if (vision != null && BuildConfig.DEBUG) lastRaw = text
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
        val arr = obj?.optJSONArray("t")
        // Models sometimes emit a stray brace mid-object, which ends the JSON early: recover the rest per id.
        val loose = HashMap<String, Pair<String, String>>()
        Regex("""\"(\d+)\"\s*:\s*\{\s*\"src\"\s*:\s*\"((?:[^\"\\\\]|\\.)*)\"\s*,\s*\"t\"\s*:\s*\"((?:[^\"\\\\]|\\.)*)\"""").findAll(content).forEach { m ->
            fun un(x: String) = runCatching { org.json.JSONTokener("\"" + x + "\"").nextValue() as String }.getOrDefault(x)
            loose[m.groupValues[1]] = un(m.groupValues[2]) to un(m.groupValues[3])
        }
        if (obj == null && loose.isEmpty()) throw IllegalStateException("bad model output")
        return items.indices.map { i ->
            val v = if (arr != null) arr.optString(i, "") else when (val o = obj?.opt((i + 1).toString())) {
                is JSONObject -> o.optString("t", "").let { t -> if (t.isBlank()) "" else t + "\u0000" + o.optString("src", "") }
                is String -> o
                else -> loose[(i + 1).toString()]?.let { (src, t) -> if (t.isBlank()) "" else t + "\u0000" + src } ?: ""
            }
            v.ifBlank { items[i] }
        }
    }
}
