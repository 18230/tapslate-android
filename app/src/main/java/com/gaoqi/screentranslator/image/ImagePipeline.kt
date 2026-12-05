package com.gaoqi.screentranslator.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.ImageConstraints
import com.gaoqi.screentranslator.translate.TranslateException
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Encoded upload plus where the real content sits inside the (padded) canvas, in 0..1 coordinates. */
class PreparedImage(val bytes: ByteArray, val mime: String, val content: RectF) {
    fun removePadding(result: Bitmap): Bitmap {
        val r = Rect(
            (content.left * result.width).roundToInt(), (content.top * result.height).roundToInt(),
            (content.right * result.width).roundToInt(), (content.bottom * result.height).roundToInt(),
        )
        if (!r.intersect(0, 0, result.width, result.height) || r.width() <= 0 || r.height() <= 0) {
            throw TranslateException(com.gaoqi.screentranslator.App.str(com.gaoqi.screentranslator.R.string.err_crop))
        }
        if (r.left == 0 && r.top == 0 && r.width() == result.width && r.height() == result.height) return result
        return Bitmap.createBitmap(result, r.left, r.top, r.width(), r.height())
    }
}

object ImagePipeline {
    /** Pads thin selections symmetrically (no stretching), scales down large ones, compresses to the byte limit. */
    fun prepare(src: Bitmap, c: ImageConstraints, cancel: CancelToken): PreparedImage {
        val sw = src.width.toFloat(); val sh = src.height.toFloat()
        val canvasW = maxOf(c.minSide.toFloat(), sw, sh / c.maxAspect)
        val canvasH = maxOf(c.minSide.toFloat(), sh, sw / c.maxAspect)
        var factor = min(1f, c.maxSide / max(canvasW, canvasH))
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        repeat(4) {
            cancel.throwIfCancelled()
            val w = max(c.minSide, ceil(canvasW * factor).toInt())
            val h = max(c.minSide, ceil(canvasH * factor).toInt())
            val canvasBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val dst = RectF((w - sw * factor) / 2f, (h - sh * factor) / 2f, 0f, 0f)
            dst.right = dst.left + sw * factor; dst.bottom = dst.top + sh * factor
            Canvas(canvasBmp).apply { drawColor(Color.WHITE); drawBitmap(src, null, dst, paint) }
            val content = RectF(dst.left / w, dst.top / h, dst.right / w, dst.bottom / h)
            try {
                encode(canvasBmp, Bitmap.CompressFormat.PNG, 100)?.takeIf { it.size < c.maxBytes }
                    ?.let { return PreparedImage(it, "image/png", content) }
                for (q in intArrayOf(90, 75, 55)) {
                    cancel.throwIfCancelled()
                    encode(canvasBmp, Bitmap.CompressFormat.JPEG, q)?.takeIf { it.size < c.maxBytes }
                        ?.let { return PreparedImage(it, "image/jpeg", content) }
                }
            } finally {
                canvasBmp.recycle()
            }
            factor *= 0.7f
        }
        throw TranslateException(com.gaoqi.screentranslator.App.str(com.gaoqi.screentranslator.R.string.err_too_large))
    }

    private fun encode(bmp: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        return if (bmp.compress(format, quality, out)) out.toByteArray() else null
    }
}
