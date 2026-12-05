package com.gaoqi.screentranslator.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue

/** Shared design tokens: light neutral surfaces, one blue accent. */
object Design {
    const val ACCENT = 0xFF2F6BFF.toInt()
    const val ACCENT_PRESSED = 0xFF1F55E0.toInt()
    const val ACCENT_SOFT = 0xFFEAF0FF.toInt()
    const val BG = 0xFFF4F5F7.toInt()
    const val SURFACE = Color.WHITE
    const val TEXT = 0xFF14161A.toInt()
    const val TEXT_2 = 0xFF5F6670.toInt()
    const val TEXT_3 = 0xFF9AA0A8.toInt()
    const val LINE = 0xFFE9EBEF.toInt()
    const val FIELD = 0xFFF4F5F7.toInt()
    const val SUCCESS = 0xFF18A058.toInt()
    const val DANGER = 0xFFE5484D.toInt()

    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun Context.dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    fun Context.dpi(v: Float): Int = dp(v).toInt()

    fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun ripple(bg: GradientDrawable, rippleColor: Int = 0x22000000) =
        RippleDrawable(ColorStateList.valueOf(rippleColor), bg, null)
}
