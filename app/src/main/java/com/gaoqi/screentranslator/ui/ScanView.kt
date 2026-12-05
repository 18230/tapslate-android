package com.gaoqi.screentranslator.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import com.gaoqi.screentranslator.ui.Design.dp
import kotlin.math.max

/** Frozen full-screen frame with a QR-scanner style sweep while the whole screen is being translated. */
@SuppressLint("ViewConstructor")
class ScanView(
    context: Context,
    private val frame: Bitmap,
    private val onCancel: () -> Unit,
) : View(context) {
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dim = Paint().apply { color = 0x26000000 }
    private val trail = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Design.ACCENT; strokeWidth = context.dp(2.5f); strokeCap = Paint.Cap.ROUND
        setShadowLayer(context.dp(10f), 0f, 0f, 0xCC2F6BFF.toInt())
    }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6202226.toInt() }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = context.dp(14f); typeface = Design.MEDIUM }
    private val pillSub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); textSize = context.dp(14f) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt(); strokeWidth = context.dp(2f); strokeCap = Paint.Cap.ROUND
    }
    private var progress = 0f
    private var sweep = 0f
    private var cancelHit = RectF()
    private val scan = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener { progress = it.animatedValue as Float; invalidate() }
    }
    private val spin = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { sweep = it.animatedValue as Float }
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); isFocusable = true; isFocusableInTouchMode = true }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); requestFocus(); scan.start(); spin.start() }
    override fun onDetachedFromWindow() { scan.cancel(); spin.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawBitmap(frame, null, Rect(0, 0, width, height), bmpPaint)
        c.drawRect(0f, 0f, w, h, dim)
        val y = progress * h
        val trailH = h * 0.22f
        trail.shader = LinearGradient(0f, y - trailH, 0f, y, 0x002F6BFF, 0x552F6BFF, Shader.TileMode.CLAMP)
        c.drawRect(0f, max(0f, y - trailH), w, y, trail)
        val m = context.dp(16f)
        c.drawLine(m, y, w - m, y, line)
        drawPill(c, w / 2f, h - context.dp(110f))
    }

    private fun drawPill(c: Canvas, cx: Float, cy: Float) {
        val pad = context.dp(18f); val gap = context.dp(16f); val h = context.dp(40f); val spinW = context.dp(24f)
        val title = context.getString(com.gaoqi.screentranslator.R.string.scanning); val action = context.getString(com.gaoqi.screentranslator.R.string.cancel)
        val tw = pillText.measureText(title); val aw = pillSub.measureText(action)
        val w = pad + spinW + tw + gap + context.dp(1f) + gap + aw + pad
        val r = RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        c.drawRoundRect(r, h / 2, h / 2, pill)
        val base = cy - (pillText.descent() + pillText.ascent()) / 2
        var x = r.left + pad
        val d = context.dp(14f)
        c.drawArc(RectF(x, cy - d / 2, x + d, cy + d / 2), sweep, 270f, false, arc)
        x += spinW
        c.drawText(title, x, base, pillText); x += tw + gap
        c.drawRect(x, cy - context.dp(8f), x + context.dp(1f), cy + context.dp(8f), pillSub); x += context.dp(1f) + gap
        c.drawText(action, x, base, pillSub)
        cancelHit = RectF(r.left - context.dp(8f), r.top - context.dp(8f), r.right + context.dp(8f), r.bottom + context.dp(8f))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && cancelHit.contains(e.x, e.y)) onCancel()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) onCancel()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
