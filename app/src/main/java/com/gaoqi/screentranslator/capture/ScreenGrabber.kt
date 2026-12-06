package com.gaoqi.screentranslator.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.WindowManager

/**
 * Mirrors the screen into an ImageReader for the whole session (Android 14+ allows only one
 * VirtualDisplay per consent) and keeps the most recent frame so a capture is instant.
 */
class ScreenGrabber(
    private val context: Context,
    private val projection: MediaProjection,
    private val handler: Handler,
) {
    private val lock = Object()
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var latest: Image? = null
    @Volatile private var frames = 0L
    private var size = Point()

    fun start() {
        size = screenSize()
        reader = newReader(size)
        display = projection.createVirtualDisplay(
            "screen-translator", size.x, size.y, context.resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler,
        )
    }

    /** Re-size the mirror after rotation / display changes. */
    fun refreshSize() {
        val next = screenSize()
        if (next == size || display == null) return
        size = next
        val old = reader
        reader = newReader(next)
        display?.resize(next.x, next.y, context.resources.displayMetrics.densityDpi)
        display?.surface = reader!!.surface
        synchronized(lock) { latest?.close(); latest = null }
        old?.close()
    }

    /** Frame counter, used to wait for a frame rendered after the bubble was hidden. */
    val frameCount: Long get() = frames

    /** Waits (off main thread) for a frame newer than [after], up to [timeoutMs], then copies it. */
    fun grabAfter(after: Long, timeoutMs: Long): Bitmap? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (frames <= after && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(16)
        return grab()
    }

    fun grab(): Bitmap? = synchronized(lock) {
        val img = latest ?: return null
        val plane = img.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val w = img.width; val h = img.height
        val rowPixels = if (pixelStride > 0 && rowStride % pixelStride == 0) rowStride / pixelStride else w
        val padded = Bitmap.createBitmap(rowPixels, h, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        padded.copyPixelsFromBuffer(plane.buffer)
        if (padded.width == w) padded else Bitmap.createBitmap(padded, 0, 0, w, h).also { padded.recycle() }
    }

    fun stop() {
        display?.release(); display = null
        synchronized(lock) { latest?.close(); latest = null }
        reader?.close(); reader = null
    }

    private fun newReader(p: Point) = ImageReader.newInstance(p.x, p.y, PixelFormat.RGBA_8888, 3).apply {
        setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            if (r !== reader) { img.close(); return@setOnImageAvailableListener }
            synchronized(lock) { latest?.close(); latest = img }
            frames++
        }, handler)
    }

    private fun screenSize(): Point {
        val wm = context.getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            @Suppress("DEPRECATION")
            Point().also { wm.defaultDisplay.getRealSize(it) }
        }
    }
}
