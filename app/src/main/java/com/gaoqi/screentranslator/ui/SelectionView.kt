package com.gaoqi.screentranslator.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import com.gaoqi.screentranslator.ui.Design.dp
import kotlin.math.max
import kotlin.math.min

/** Full-screen frozen frame; drag to select a region. Shows progress while translating. */
@SuppressLint("ViewConstructor")
class SelectionView(
    context: Context,
    private val frame: Bitmap,
    private val onSelected: (RectF) -> Unit,
    private val onCancel: () -> Unit,
) : View(context) {
    private var start: Pair<Float, Float>? = null
    private var sel: RectF? = null
    var translating = false
        set(v) { field = v; if (v) spinner.start() else spinner.cancel(); invalidate() }

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dim = Paint().apply { color = 0x8C000000.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt(); strokeWidth = context.dp(1.2f) }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt(); strokeWidth = context.dp(3.5f); strokeCap = Paint.Cap.ROUND
    }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6202226.toInt() }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = context.dp(14f); typeface = Design.MEDIUM }
    private val pillSub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); textSize = context.dp(14f) }
    private val sizeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = context.dp(11f) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt(); strokeWidth = context.dp(2f); strokeCap = Paint.Cap.ROUND
    }
    private var sweep = 0f
    private val spinner = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { sweep = it.animatedValue as Float; invalidate() }
    }
    private var cancelHit = RectF()

    init { isFocusable = true; isFocusableInTouchMode = true }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); requestFocus() }
    override fun onDetachedFromWindow() { spinner.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        c.drawBitmap(frame, null, Rect(0, 0, width, height), bmpPaint)
        val s = sel
        if (s == null) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
            drawPill(c, "拖动框选要翻译的区域", "取消", width / 2f, context.dp(72f), spin = false)
            return
        }
        c.save(); c.clipOutRect(s); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim); c.restore()
        c.drawRect(s, border)
        val k = min(context.dp(16f), min(s.width(), s.height()) / 2)
        c.drawLine(s.left, s.top, s.left + k, s.top, corner); c.drawLine(s.left, s.top, s.left, s.top + k, corner)
        c.drawLine(s.right, s.top, s.right - k, s.top, corner); c.drawLine(s.right, s.top, s.right, s.top + k, corner)
        c.drawLine(s.left, s.bottom, s.left + k, s.bottom, corner); c.drawLine(s.left, s.bottom, s.left, s.bottom - k, corner)
        c.drawLine(s.right, s.bottom, s.right - k, s.bottom, corner); c.drawLine(s.right, s.bottom, s.right, s.bottom - k, corner)
        if (translating) {
            val below = s.bottom + context.dp(44f) < height - context.dp(24f)
            val y = if (below) s.bottom + context.dp(30f) else max(context.dp(72f), s.top - context.dp(30f))
            drawPill(c, "正在翻译", "取消", s.centerX(), y, spin = true)
        } else if (start != null) {
            val sx = frame.width.toFloat() / width
            c.drawText("${(s.width() * sx).toInt()} × ${(s.height() * sx).toInt()}", s.left, s.top - context.dp(6f), sizeText)
        }
    }

    private fun drawPill(c: Canvas, title: String, action: String, cx: Float, cy: Float, spin: Boolean) {
        val pad = context.dp(18f); val gap = context.dp(16f); val h = context.dp(40f)
        val spinW = if (spin) context.dp(24f) else 0f
        val tw = pillText.measureText(title); val aw = pillSub.measureText(action)
        val w = pad + spinW + tw + gap + context.dp(1f) + gap + aw + pad
        val left = (cx - w / 2).coerceIn(context.dp(12f), max(context.dp(12f), width - w - context.dp(12f)))
        val r = RectF(left, cy - h / 2, left + w, cy + h / 2)
        c.drawRoundRect(r, h / 2, h / 2, pill)
        val base = cy - (pillText.descent() + pillText.ascent()) / 2
        var x = r.left + pad
        if (spin) {
            val d = context.dp(14f)
            c.drawArc(RectF(x, cy - d / 2, x + d, cy + d / 2), sweep, 270f, false, arc)
            x += spinW
        }
        c.drawText(title, x, base, pillText); x += tw + gap
        c.drawRect(x, cy - context.dp(8f), x + context.dp(1f), cy + context.dp(8f), pillSub); x += context.dp(1f) + gap
        c.drawText(action, x, base, pillSub)
        cancelHit = RectF(x - gap, r.top - context.dp(8f), r.right + context.dp(8f), r.bottom + context.dp(8f))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && cancelHit.contains(e.x, e.y)) { onCancel(); return true }
        if (translating) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { start = e.x to e.y; sel = null; cancelHit = RectF(); invalidate() }
            MotionEvent.ACTION_MOVE -> start?.let { (x0, y0) ->
                sel = RectF(min(x0, e.x), min(y0, e.y), max(x0, e.x), max(y0, e.y)).apply {
                    intersect(0f, 0f, width.toFloat(), height.toFloat())
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                start = null
                val s = sel
                if (s == null || s.width() < context.dp(12f) || s.height() < context.dp(12f)) { sel = null; invalidate() }
                else { invalidate(); onSelected(RectF(s)) }
            }
            MotionEvent.ACTION_CANCEL -> { start = null; sel = null; invalidate() }
        }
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
