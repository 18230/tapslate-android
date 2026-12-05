package com.gaoqi.screentranslator.translate.baidu

import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.R
import java.net.URLEncoder
import java.security.MessageDigest

/** Pure request-building logic for Baidu Image Translation V1 (unit-testable on the JVM). */
object BaiduProtocol {
    const val ENDPOINT = "https://fanyi-api.baidu.com/api/trans/sdk/picture"
    const val CUID = "APICUID"
    const val MAC = "mac"

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    /** sign = md5(appid + md5(imageBytes) + salt + cuid + mac + secret), over the exact uploaded bytes. */
    fun sign(appId: String, image: ByteArray, salt: String, secret: String): String =
        md5Hex((appId + md5Hex(image) + salt + CUID + MAC + secret).toByteArray(Charsets.UTF_8))

    fun queryFields(appId: String, secret: String, image: ByteArray, target: String, salt: String): List<Pair<String, String>> =
        listOf(
            "from" to "auto", "to" to target, "appid" to appId, "salt" to salt,
            "cuid" to CUID, "mac" to MAC, "version" to "3", "paste" to "1",
            "sign" to sign(appId, image, salt, secret),
        )

    fun url(fields: List<Pair<String, String>>): String =
        ENDPOINT + "?" + fields.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    fun multipartBody(image: ByteArray, mime: String, boundary: String): ByteArray {
        val name = if (mime == "image/png") "selection.png" else "selection.jpg"
        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"$name\"\r\nContent-Type: $mime\r\n\r\n"
        val tail = "\r\n--$boundary--\r\n"
        return head.toByteArray() + image + tail.toByteArray()
    }

    fun errorHint(code: String): String = when (code) {
        "52003", "54001", "58000" -> App.str(R.string.baidu_hint_auth)
        "54003", "54005" -> App.str(R.string.baidu_hint_rate)
        "54004" -> App.str(R.string.baidu_hint_balance)
        "69002", "69003", "69004" -> App.str(R.string.baidu_hint_image)
        else -> App.str(R.string.baidu_hint_other)
    }
}
