package com.gaoqi.screentranslator

import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.CancelledException
import com.gaoqi.screentranslator.translate.TranslateException
import com.gaoqi.screentranslator.translate.llm.LayoutGrouper
import com.gaoqi.screentranslator.translate.llm.LlmClient
import com.gaoqi.screentranslator.translate.llm.LlmOverlayProvider
import com.gaoqi.screentranslator.translate.llm.OcrEngine
import com.gaoqi.screentranslator.translate.llm.TextJoin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TranslateLogicTest {

    @Test
    fun stripMarks_removesUiChromeWithoutHurtingDates() {
        assertEquals("暗色模式", OcrEngine.stripMarks("|暗色模式"))
        assertEquals("已关闭", OcrEngine.stripMarks("已关闭〉"))
        assertEquals("设置", OcrEngine.stripMarks("Q设置"))
        assertEquals("Translators", OcrEngine.stripMarks("v Translators"))
        assertEquals("移动网络", OcrEngine.stripMarks("1移动网络"))
        // Real date/count leading digits must be preserved.
        assertEquals("1月15日", OcrEngine.stripMarks("1月15日"))
        assertEquals("3个应用", OcrEngine.stripMarks("3个应用"))
    }

    @Test
    fun textJoin_handlesCjkLatinAndHyphenation() {
        assertEquals("你好世界", TextJoin.join(listOf("你好", "世界")))
        assertEquals("hello world", TextJoin.join(listOf("hello", "world")))
        assertEquals("configuration", TextJoin.join(listOf("configu-", "ration")))
        assertEquals("使用Android 15", TextJoin.join(listOf("使用", "Android 15")))
    }

    @Test
    fun isRtl_detectsArabicAndHebrew() {
        assertTrue(LayoutGrouper.isRtl("الإعدادات"))
        assertTrue(LayoutGrouper.isRtl("הגדרות"))
        assertFalse(LayoutGrouper.isRtl("Settings"))
        assertFalse(LayoutGrouper.isRtl("设置"))
    }

    @Test
    fun fixDollar_recoversMisreadCashtagWithoutTouchingRealWords() {
        val out = LlmOverlayProvider.fixDollar(
            ts = listOf("Buy SBTC now", "SEND it"),
            ocr = listOf("BTC", "SEND"),
            sources = listOf("SBTC", "BTC"),
        )
        assertEquals(listOf("Buy \$BTC now", "SEND it"), out)
    }

    private fun wrapChoice(content: String): String =
        JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content))
        )).toString()

    @Test
    fun llmParse_handlesStandardMarkdownAndThinkTags() {
        val content = "<think>reasoning</think>\n```json\n{\"1\": \"设置\", \"2\": \"关于\"}\n```"
        val out = LlmClient.parse(wrapChoice(content), listOf("Settings", "About"))
        assertEquals(listOf("设置", "关于"), out)
    }

    @Test
    fun llmParse_recoversTruncatedTextAndVisionJson() {
        val truncatedText = "{\"1\": \"设置\", \"2\": \"关于\", broken"
        val outText = LlmClient.parse(wrapChoice(truncatedText), listOf("Settings", "About", "Help"))
        assertEquals(listOf("设置", "关于", "Help"), outText)

        val truncatedVision = "{\"1\": {\"src\": \"Настройки\", \"t\": \"设置\"}, \"2\": {\"src\": \"Помощь\", \"t\": \"帮助\"}"
        val outVision = LlmClient.parse(wrapChoice(truncatedVision), listOf("x", "y"))
        assertEquals(listOf("设置\u0000Настройки", "帮助\u0000Помощь"), outVision)
    }

    @Test
    fun llmParse_throwsTranslateExceptionOnUnreadableOutput() {
        try {
            LlmClient.parse(wrapChoice("Sorry, I cannot translate that."), listOf("Settings"))
            fail("Expected TranslateException")
        } catch (e: TranslateException) {
            assertFalse(e.fatal)
        }
    }

    @Test
    fun testConnection_rejectsMissingConfigOrInvalidUrl() {
        val emptyCfg = mapOf("baseUrl" to "", "apiKey" to "k", "model" to "m")
        try {
            LlmClient.testConnection(emptyCfg, CancelToken())
            fail("Expected TranslateException")
        } catch (e: TranslateException) {
            assertTrue(e.fatal)
        }

        val badUrlCfg = mapOf("baseUrl" to "ftp://example.com/v1", "apiKey" to "k", "model" to "m")
        try {
            LlmClient.testConnection(badUrlCfg, CancelToken())
            fail("Expected TranslateException")
        } catch (e: TranslateException) {
            assertTrue(e.fatal)
        }
    }

    @Test
    fun cancelToken_invokesHookAndThrowsOnCancel() {
        val token = CancelToken()
        var hooked = false
        token.onCancel { hooked = true }
        token.cancel()
        assertTrue(hooked)
        assertTrue(token.isCancelled)
        try {
            token.throwIfCancelled()
            fail("Expected CancelledException")
        } catch (_: CancelledException) {
        }
    }
}
