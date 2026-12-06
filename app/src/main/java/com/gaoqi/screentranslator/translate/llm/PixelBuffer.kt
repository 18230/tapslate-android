package com.gaoqi.screentranslator.translate.llm

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Snapshot of a Bitmap's ARGB pixels in a flat IntArray so colour/ink scans run in pure Kotlin
 * memory without per-pixel JNI getPixel() overhead.
 */
class PixelBuffer(bmp: Bitmap) {
    val width: Int = bmp.width
    val height: Int = bmp.height
    val pixels: IntArray = IntArray(width * height).also {
        bmp.getPixels(it, 0, width, 0, 0, width, height)
    }

    fun get(x: Int, y: Int): Int = pixels[y * width + x]

    companion object {
        fun red(c: Int): Int = (c shr 16) and 0xFF
        fun green(c: Int): Int = (c shr 8) and 0xFF
        fun blue(c: Int): Int = c and 0xFF

        fun dist(a: Int, b: Int): Int =
            abs(red(a) - red(b)) + abs(green(a) - green(b)) + abs(blue(a) - blue(b))

        fun lum(c: Int): Float =
            (0.299f * red(c) + 0.587f * green(c) + 0.114f * blue(c)) / 255f
    }
}
