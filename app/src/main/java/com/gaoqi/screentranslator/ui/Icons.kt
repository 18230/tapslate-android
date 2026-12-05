package com.gaoqi.screentranslator.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import com.gaoqi.screentranslator.ui.Design.dp

/** Small line icons drawn in code (24-unit grid), crisp at any density and tinted from the palette. */
object Icons {
    private class Line(
        private val color: Int,
        private val stroke: Float,
        private val mirror: Boolean,
        private val fill: Boolean = false,
        private val draw: (Path) -> Unit,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@Line.color; style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            strokeWidth = stroke; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        override fun draw(c: Canvas) {
            val b = bounds; val s = minOf(b.width(), b.height()) / 24f
            c.save()
            c.translate(b.left + (b.width() - 24 * s) / 2, b.top + (b.height() - 24 * s) / 2)
            if (mirror && layoutDirection == android.util.LayoutDirection.RTL) { c.translate(24 * s, 0f); c.scale(-1f, 1f) }
            c.scale(s, s)
            paint.strokeWidth = stroke / s
            val p = Path().also(draw)
            c.drawPath(p, paint)
            c.restore()
        }
        override fun isAutoMirrored() = mirror
        override fun setAlpha(a: Int) { paint.alpha = a }
        override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    fun check(c: Context, color: Int): Drawable = Line(color, c.dp(2.2f), false) {
        it.moveTo(5f, 12.5f); it.lineTo(10f, 17.5f); it.lineTo(19f, 7f)
    }

    fun chevron(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), true) {
        it.moveTo(9.5f, 6f); it.lineTo(15.5f, 12f); it.lineTo(9.5f, 18f)
    }

    fun chevronDown(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), false) {
        it.moveTo(6f, 9.5f); it.lineTo(12f, 15.5f); it.lineTo(18f, 9.5f)
    }

    fun shield(c: Context, color: Int): Drawable = Line(color, c.dp(1.6f), false) {
        it.moveTo(12f, 3f); it.lineTo(19.5f, 6f); it.lineTo(19.5f, 11.5f)
        it.cubicTo(19.5f, 16f, 16.5f, 19.5f, 12f, 21f); it.cubicTo(7.5f, 19.5f, 4.5f, 16f, 4.5f, 11.5f)
        it.lineTo(4.5f, 6f); it.close()
        it.moveTo(8.8f, 12f); it.lineTo(11.2f, 14.4f); it.lineTo(15.4f, 9.8f)
    }

    fun layers(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), false) {
        it.addRoundRect(android.graphics.RectF(3.5f, 7.5f, 16.5f, 20.5f), 2.5f, 2.5f, Path.Direction.CW)
        it.moveTo(7.5f, 7.5f); it.lineTo(7.5f, 5.5f); it.cubicTo(7.5f, 4.4f, 8.4f, 3.5f, 9.5f, 3.5f)
        it.lineTo(18.5f, 3.5f); it.cubicTo(19.6f, 3.5f, 20.5f, 4.4f, 20.5f, 5.5f); it.lineTo(20.5f, 14.5f)
        it.cubicTo(20.5f, 15.6f, 19.6f, 16.5f, 18.5f, 16.5f); it.lineTo(16.5f, 16.5f)
    }

    fun bell(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), false) {
        it.moveTo(6f, 16.5f); it.lineTo(6f, 11f); it.cubicTo(6f, 7.7f, 8.7f, 5f, 12f, 5f)
        it.cubicTo(15.3f, 5f, 18f, 7.7f, 18f, 11f); it.lineTo(18f, 16.5f); it.lineTo(19.5f, 18f); it.lineTo(4.5f, 18f); it.close()
        it.moveTo(10f, 20.5f); it.lineTo(14f, 20.5f)
    }

    fun globe(c: Context, color: Int): Drawable = Line(color, c.dp(1.7f), false) {
        it.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
        it.moveTo(3.5f, 12f); it.lineTo(20.5f, 12f)
        it.moveTo(12f, 3.5f); it.cubicTo(9.5f, 6f, 8.5f, 9f, 8.5f, 12f); it.cubicTo(8.5f, 15f, 9.5f, 18f, 12f, 20.5f)
        it.moveTo(12f, 3.5f); it.cubicTo(14.5f, 6f, 15.5f, 9f, 15.5f, 12f); it.cubicTo(15.5f, 15f, 14.5f, 18f, 12f, 20.5f)
    }

    fun sliders(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), false) {
        it.moveTo(4f, 7f); it.lineTo(20f, 7f); it.moveTo(4f, 17f); it.lineTo(20f, 17f)
        it.addCircle(9f, 7f, 2.3f, Path.Direction.CW); it.addCircle(15f, 17f, 2.3f, Path.Direction.CW)
    }

    fun sparkle(c: Context, color: Int): Drawable = Line(color, c.dp(1.7f), false) {
        it.moveTo(12f, 3.5f); it.cubicTo(12.8f, 8.5f, 15.5f, 11.2f, 20.5f, 12f)
        it.cubicTo(15.5f, 12.8f, 12.8f, 15.5f, 12f, 20.5f); it.cubicTo(11.2f, 15.5f, 8.5f, 12.8f, 3.5f, 12f)
        it.cubicTo(8.5f, 11.2f, 11.2f, 8.5f, 12f, 3.5f); it.close()
    }

    fun contrast(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), false) {
        it.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
        it.moveTo(12f, 3.5f); it.lineTo(12f, 20.5f)
        it.moveTo(12f, 7.5f); it.lineTo(16f, 7.5f); it.moveTo(12f, 12f); it.lineTo(18f, 12f); it.moveTo(12f, 16.5f); it.lineTo(16f, 16.5f)
    }

    fun translate(c: Context, color: Int, stroke: Float = 1.7f): Drawable = Line(color, c.dp(stroke), false) {
        it.moveTo(3.5f, 6f); it.lineTo(12.5f, 6f); it.moveTo(8f, 3.5f); it.lineTo(8f, 6f)
        it.moveTo(11f, 6f); it.cubicTo(10f, 10f, 7.5f, 13f, 4f, 15f)
        it.moveTo(5.5f, 9f); it.cubicTo(6.8f, 11.5f, 8.6f, 13.2f, 11f, 14.5f)
        it.moveTo(12.5f, 20.5f); it.lineTo(16.5f, 10.5f); it.lineTo(20.5f, 20.5f)
        it.moveTo(14f, 17f); it.lineTo(19f, 17f)
    }

    fun eye(c: Context, color: Int, off: Boolean = false): Drawable = Line(color, c.dp(1.7f), false) {
        it.moveTo(2.5f, 12f); it.cubicTo(5f, 7f, 8.5f, 5f, 12f, 5f); it.cubicTo(15.5f, 5f, 19f, 7f, 21.5f, 12f)
        it.cubicTo(19f, 17f, 15.5f, 19f, 12f, 19f); it.cubicTo(8.5f, 19f, 5f, 17f, 2.5f, 12f)
        it.addCircle(12f, 12f, 3.2f, Path.Direction.CW)
        if (off) { it.moveTo(4f, 4f); it.lineTo(20f, 20f) }
    }

    fun clipboard(c: Context, color: Int): Drawable = Line(color, c.dp(1.7f), false) {
        it.addRoundRect(android.graphics.RectF(5f, 5f, 19f, 21f), 2.5f, 2.5f, Path.Direction.CW)
        it.addRoundRect(android.graphics.RectF(9f, 3f, 15f, 7f), 1.5f, 1.5f, Path.Direction.CW)
        it.moveTo(9f, 12f); it.lineTo(15f, 12f); it.moveTo(9f, 16f); it.lineTo(13f, 16f)
    }

    fun search(c: Context, color: Int): Drawable = Line(color, c.dp(1.8f), true) {
        it.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW); it.moveTo(15f, 15f); it.lineTo(20f, 20f)
    }

    fun clear(c: Context, color: Int): Drawable = Line(color, c.dp(1.7f), false) {
        it.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
        it.moveTo(9.2f, 9.2f); it.lineTo(14.8f, 14.8f); it.moveTo(14.8f, 9.2f); it.lineTo(9.2f, 14.8f)
    }
}
