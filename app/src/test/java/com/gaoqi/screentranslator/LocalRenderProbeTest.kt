package com.gaoqi.screentranslator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.llm.LlmClient
import com.gaoqi.screentranslator.translate.llm.LlmOverlayProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Local macOS JVM probe using Robolectric Native Graphics + desktop ONNX Runtime.
 * Runs only when -DprobeIn=<dir> is provided so normal unit tests stay fast and offline.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LocalRenderProbeTest {
    @Test
    fun renderBatch() {
        val inPath = System.getProperty("probeIn")?.takeIf { it.isNotBlank() } ?: return
        val outPath = System.getProperty("probeOut")?.takeIf { it.isNotBlank() } ?: inPath
        val inDir = File(inPath)
        val outDir = File(outPath).apply { mkdirs() }
        val cfg = LlmOverlayProvider.configFields.associate { it.key to it.default }
        val files = inDir.listFiles { f -> f.name.startsWith("in_") && f.name.endsWith(".png") }?.sorted() ?: return
        for (f in files) {
            val lang = f.name.split('_')[1]
            val src = BitmapFactory.decodeFile(f.absolutePath)
            val skipTop = (src.height * 0.042f).toInt()
            val skipBottom = (src.height * 0.025f).toInt()
            val t0 = System.currentTimeMillis()
            val out = runCatching { LlmOverlayProvider.translateBitmap(src, lang, cfg, CancelToken(), skipTop, skipBottom) }
                .getOrElse { e ->
                    System.err.println("PROBE FAIL ${f.name}: ${e.stackTraceToString()}")
                    continue
                }
            println("PROBE OK ${f.name} in ${System.currentTimeMillis() - t0}ms")
            File(outDir, f.name.replaceFirst("in_", "log_").replace(".png", ".txt")).writeText(LlmOverlayProvider.lastDebug)
            LlmClient.lastVisionJpeg?.let {
                File(outDir, f.name.replaceFirst("in_", "vis_").replace(".png", ".jpg")).writeBytes(it)
                LlmClient.lastVisionJpeg = null
            }
            File(outDir, f.name.replaceFirst("in_", "out_")).outputStream().use {
                out.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
