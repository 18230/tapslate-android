package com.gaoqi.screentranslator.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.gaoqi.screentranslator.ui.Design.dp
import kotlin.math.abs

/** Floating launcher: disc, soft shadow, accent language-neutral translate icon (文A). Tap = capture, drag = move. */
@SuppressLint("ViewConstructor")
class BubbleView(
    context: Context,
    private val onTap: () -> Unit,
    private val onDrag: (dx: Int, dy: Int) -> Unit,
    private val onDragEnd: () -> Unit,
) : View(context) {
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Design.BUBBLE
        setShadowLayer(context.dp(6f), 0f, context.dp(2f), 0x33000000)
    }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Design.ACCENT; strokeWidth = context.dp(1.8f)
    }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Design.ACCENT; textAlign = Paint.Align.CENTER; textSize = context.dp(15f); typeface = Design.MEDIUM
    }
    // Same in every language, like the system's own translate symbol.
    private val icon = Icons.translate(context, Design.ACCENT, stroke = 2f)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f
    private var dragging = false
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Design.ACCENT; strokeWidth = context.dp(2.2f); strokeCap = Paint.Cap.ROUND
    }

    /** When a translation is on screen the bubble shows × and a tap closes it. */
    var closeMode = false
        set(v) { field = v }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); contentDescription = context.getString(com.gaoqi.screentranslator.R.string.bubble_desc) }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = width / 2f - context.dp(7f)
        val scale = if (isPressed) 0.94f else 1f
        c.save(); c.scale(scale, scale, cx, cy)
        c.drawCircle(cx, cy, r, disc)
        val f = context.dp(10.5f)
        if (false) {
            val a = context.dp(7f)
            c.drawLine(cx - a, cy - a, cx + a, cy + a, cross); c.drawLine(cx + a, cy - a, cx - a, cy + a, cross)
        } else {
            val h = context.dp(12f)
            icon.setBounds((cx - h).toInt(), (cy - h).toInt(), (cx + h).toInt(), (cy + h).toInt())
            icon.draw(c)
        }
        c.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; lastX = downX; lastY = downY; dragging = false
                isPressed = true; invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) dragging = true
                if (dragging) {
                    onDrag((e.rawX - lastX).toInt(), (e.rawY - lastY).toInt())
                    lastX = e.rawX; lastY = e.rawY
                }
            }
            MotionEvent.ACTION_UP -> {
                isPressed = false; invalidate()
                if (dragging) onDragEnd() else { performClick(); onTap() }
            }
            MotionEvent.ACTION_CANCEL -> { isPressed = false; invalidate(); if (dragging) onDragEnd() }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
