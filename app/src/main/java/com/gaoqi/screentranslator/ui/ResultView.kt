package com.gaoqi.screentranslator.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.gaoqi.screentranslator.ui.Design.dp
import kotlin.math.min

/** Translated image placed exactly over the original region. Hold to peek at the original; × to close. */
@SuppressLint("ViewConstructor")
class ResultView(
    context: Context,
    private val translated: Bitmap,
    private val original: Bitmap,
    private val onClose: () -> Unit,
    private val topInset: Float = 0f,
) : View(context) {
    private var peeking = false
    private val bmp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x332F6BFF; strokeWidth = context.dp(1f) }
    private val btn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC202226.toInt() }
    private val x = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeWidth = context.dp(1.6f); strokeCap = Paint.Cap.ROUND }
    private val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = context.dp(10.5f); typeface = Design.MEDIUM }
    private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC202226.toInt() }
    private var closeHit = RectF()

    init { contentDescription = context.getString(com.gaoqi.screentranslator.R.string.result_desc); isFocusable = true; isFocusableInTouchMode = true }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); requestFocus() }

    /** Any back action (key, gesture) closes the translation. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK || event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == android.view.KeyEvent.ACTION_UP) onClose()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDraw(c: Canvas) {
        val dst = Rect(0, 0, width, height)
        c.drawBitmap(if (peeking) original else translated, null, dst, bmp)
        c.drawRect(RectF(dst).apply { inset(edge.strokeWidth / 2, edge.strokeWidth / 2) }, edge)
        val d = min(context.dp(22f), min(width, height) * 0.6f)
        val m = context.dp(4f)
        val full = topInset > 0f
        val dd = if (full) context.dp(32f) else d
        val cx = width - (if (full) context.dp(14f) else m) - dd / 2; val cy = topInset + (if (full) context.dp(10f) else m) + dd / 2
        c.drawCircle(cx, cy, dd / 2, btn)
        val a = dd * 0.2f
        c.drawLine(cx - a, cy - a, cx + a, cy + a, x); c.drawLine(cx + a, cy - a, cx - a, cy + a, x)
        closeHit = RectF(cx - dd, cy - dd, cx + dd, cy + dd)
        if (peeking && height > context.dp(30f)) {
            val t = context.getString(com.gaoqi.screentranslator.R.string.original_tag); val p = context.dp(6f)
            val ty = topInset + (if (full) context.dp(16f) else m)
            val r = RectF(m + (if (full) context.dp(10f) else 0f), ty, m + (if (full) context.dp(10f) else 0f) + tag.measureText(t) + p * 2, ty + context.dp(18f))
            c.drawRoundRect(r, r.height() / 2, r.height() / 2, tagBg)
            c.drawText(t, r.left + p, r.centerY() - (tag.descent() + tag.ascent()) / 2, tag)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (closeHit.contains(e.x, e.y)) { onClose(); return true }
                peeking = true; invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { peeking = false; invalidate() }
        }
        return true
    }
}
