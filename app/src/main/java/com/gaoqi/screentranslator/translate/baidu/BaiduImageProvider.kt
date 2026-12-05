package com.gaoqi.screentranslator.translate.baidu

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.gaoqi.screentranslator.image.PreparedImage
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.CancelledException
import com.gaoqi.screentranslator.translate.ConfigField
import com.gaoqi.screentranslator.translate.ImageConstraints
import com.gaoqi.screentranslator.translate.ImageTranslationProvider
import com.gaoqi.screentranslator.translate.Languages
import com.gaoqi.screentranslator.translate.TranslateException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object BaiduImageProvider : ImageTranslationProvider {
    override val id = "baidu"
    override val displayName get() = App.str(R.string.baidu_name)
    override val description get() = App.str(R.string.baidu_desc)
    override val consoleUrl = "https://api.fanyi.baidu.com/product/22"
    override val configFields get() = listOf(
        ConfigField("appId", "APP ID", App.str(R.string.baidu_appid_hint)),
        ConfigField("secret", App.str(R.string.baidu_secret), App.str(R.string.baidu_secret_hint), secret = true),
    )
    override val languages = listOf(Languages.ZH_HANS, Languages.ZH_HANT, Languages.EN, Languages.JA, Languages.KO)
    override val constraints = ImageConstraints(minSide = 30, maxSide = 4096, maxAspect = 3f, maxBytes = 4_000_000)

    private val codes = mapOf("zh-Hans" to "zh", "zh-Hant" to "cht", "en" to "en", "ja" to "jp", "ko" to "kor")
    private const val RESPONSE_LIMIT = 32 * 1024 * 1024

    override fun translate(image: PreparedImage, targetCode: String, config: Map<String, String>, cancel: CancelToken): Bitmap {
        val appId = config["appId"].orEmpty().trim()
        val secret = config["secret"].orEmpty().trim()
        if (appId.isEmpty() || secret.isEmpty()) throw TranslateException(App.str(R.string.baidu_config))
        val target = codes[targetCode] ?: "zh"
        val fields = BaiduProtocol.queryFields(appId, secret, image.bytes, target, UUID.randomUUID().toString())
        val boundary = "Image-" + UUID.randomUUID()
        val body = BaiduProtocol.multipartBody(image.bytes, image.mime, boundary)

        cancel.throwIfCancelled()
        val conn = URL(BaiduProtocol.url(fields)).openConnection() as HttpURLConnection
        cancel.onCancel { conn.disconnect() }
        val data = try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            conn.useCaches = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) throw TranslateException(App.str(R.string.baidu_network))
            if (conn.contentLengthLong > RESPONSE_LIMIT) throw TranslateException(App.str(R.string.baidu_too_large))
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    cancel.throwIfCancelled()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > RESPONSE_LIMIT) throw TranslateException(App.str(R.string.baidu_too_large))
                }
                out.toByteArray()
            }
        } catch (e: IOException) {
            if (cancel.isCancelled) throw CancelledException()
            throw TranslateException(App.str(R.string.baidu_network))
        } finally {
            conn.disconnect()
        }
        cancel.throwIfCancelled()
        return decode(data)
    }

    fun decode(data: ByteArray): Bitmap {
        val root = runCatching { JSONObject(String(data, Charsets.UTF_8)) }.getOrNull()
            ?: throw TranslateException(App.str(R.string.baidu_parse))
        val code = root.opt("error_code")?.takeIf { it != JSONObject.NULL }?.toString() ?: "0"
        if (code != "0" && code != "52000") {
            // Never surface server echoes, signatures or credentials.
            throw TranslateException(App.str(R.string.baidu_api, code, BaiduProtocol.errorHint(code)))
        }
        val payload = when (val d = root.opt("data")) {
            is JSONObject -> d
            is String -> runCatching { JSONObject(d) }.getOrDefault(root)
            else -> root
        }
        var b64 = payload.optString("pasteImg", "")
        if (b64.isEmpty()) throw TranslateException(App.str(R.string.baidu_no_image))
        if (b64.startsWith("data:")) b64 = b64.substringAfter(',')
        val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
            ?: throw TranslateException(App.str(R.string.baidu_bad_image))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth; val h = bounds.outHeight
        if (w <= 0 || h <= 0) throw TranslateException(App.str(R.string.baidu_bad_image))
        if (w > 8192 || h > 8192 || w.toLong() * h > 33_554_432L) throw TranslateException(App.str(R.string.baidu_bad_image))
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw TranslateException(App.str(R.string.baidu_bad_image))
    }
}
