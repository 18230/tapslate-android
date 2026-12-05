package com.gaoqi.screentranslator

import com.gaoqi.screentranslator.translate.baidu.BaiduProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BaiduProtocolTest {
    @Test fun signatureMatchesMacFixture() {
        // Same fixture as the macOS ProtocolTests (independent Python MD5).
        val sign = BaiduProtocol.sign("123", "imagebytes".toByteArray(), "salt", "a-secret-never-transmitted")
        assertEquals("437a39f79a08f794639530f87252021c", sign)
    }

    @Test fun secretNeverInRequest() {
        val secret = "a-secret-never-transmitted"
        val fields = BaiduProtocol.queryFields("123", secret, "imagebytes".toByteArray(), "zh", "salt")
        val url = BaiduProtocol.url(fields)
        assertTrue(url.startsWith("https://fanyi-api.baidu.com/"))
        assertTrue(!url.contains(secret))
        assertTrue(url.contains("version=3") && url.contains("paste=1") && url.contains("to=zh"))
        val body = String(BaiduProtocol.multipartBody("imagebytes".toByteArray(), "image/png", "b"))
        assertTrue(!body.contains(secret) && body.contains("filename=\"selection.png\""))
    }
}
