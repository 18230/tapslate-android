package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import android.graphics.Rect
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.TranslateException
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** One OCR line: its text, its box in bitmap pixels, and the ML Kit block it came from. */
data class OcrLine(val text: String, val box: Rect, val block: Int)

/** On-device OCR (ML Kit, bundled Chinese + Latin model). Offline, free, no Google Play services needed. */
object OcrEngine {
    private val client by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    fun recognize(bmp: Bitmap, cancel: CancelToken): List<OcrLine> {
        cancel.throwIfCancelled()
        val result = try {
            Tasks.await(client.process(InputImage.fromBitmap(bmp, 0)), 20, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            throw TranslateException("文字识别超时，请重试。")
        } catch (e: ExecutionException) {
            throw TranslateException("文字识别失败，请重试。")
        }
        val out = ArrayList<OcrLine>()
        result.textBlocks.forEachIndexed { bi, block ->
            block.lines.forEach { line ->
                val box = line.boundingBox ?: return@forEach
                val text = line.text.trim()
                if (text.isNotEmpty() && box.width() > 0 && box.height() > 0) out += OcrLine(text, Rect(box), bi)
            }
        }
        return out
    }
}
