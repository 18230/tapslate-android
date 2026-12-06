package com.gaoqi.screentranslator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.llm.LlmOverlayProvider
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Dev probe: translates every probe/in_<lang>_*.png in the app's external files dir and writes out_*.png. */
@RunWith(AndroidJUnit4::class)
class RenderProbeTest {
    @Test fun probe() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.filesDir, "probe")
        val cfg = LlmOverlayProvider.configFields.associate { it.key to it.default }
        dir.listFiles { f -> f.name.startsWith("in_") && f.name.endsWith(".png") }?.sorted()?.forEach { f ->
            val lang = f.name.split('_')[1]
            val src = BitmapFactory.decodeFile(f.absolutePath)
            android.util.Log.i("PROBE", "start ${f.name}")
            val t0 = System.currentTimeMillis()
            val skipTop = (src.height * 0.042f).toInt()
            val skipBottom = (src.height * 0.025f).toInt()
            val out = runCatching { LlmOverlayProvider.translateBitmap(src, lang, cfg, CancelToken(), skipTop, skipBottom) }.recoverCatching { LlmOverlayProvider.translateBitmap(src, lang, cfg, CancelToken(), skipTop, skipBottom) }.getOrElse { android.util.Log.i("PROBE", "FAIL ${f.name} $it"); return@forEach }
            android.util.Log.i("PROBE", "${f.name} ${System.currentTimeMillis() - t0}ms")
            File(dir, f.name.replaceFirst("in_", "log_").replace(".png", ".txt")).writeText(LlmOverlayProvider.lastDebug)
            com.gaoqi.screentranslator.translate.llm.LlmClient.lastVisionJpeg?.let { File(dir, f.name.replaceFirst("in_", "vis_").replace(".png", ".jpg")).writeBytes(it); File(dir, f.name.replaceFirst("in_", "raw_").replace(".png", ".txt")).writeText(com.gaoqi.screentranslator.translate.llm.LlmClient.lastRaw); com.gaoqi.screentranslator.translate.llm.LlmClient.lastVisionJpeg = null }
            File(dir, f.name.replaceFirst("in_", "out_")).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
