package com.gaoqi.screentranslator.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue

/** Shared design tokens: neutral surfaces, one blue accent, light and dark palettes. */
object Design {
    @Volatile var night = false
        private set

    /** "system", "light" or "dark", chosen in the app's settings. */
    fun theme(c: Context): String = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("theme", "light")!!

    fun setTheme(c: Context, mode: String) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("theme", mode).apply()
        update(c)
    }

    /** Window theme for the in-app choice (AppTheme.Follow switches with the system via values-night). */
    fun themeRes(c: Context): Int? = when (theme(c)) {
        "light" -> com.gaoqi.screentranslator.R.style.AppTheme_Light
        "dark" -> com.gaoqi.screentranslator.R.style.AppTheme_Dark
        else -> com.gaoqi.screentranslator.R.style.AppTheme_Follow
    }

    fun update(c: Context) {
        val system = (c.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val was = night
        night = when (theme(c)) { "light" -> false; "dark" -> true; else -> system }
        if (was != night) listeners.toList().forEach { it() }
    }

    /** Called when the palette flips, so long-lived overlays (the bubble) can redraw. */
    val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    private fun pick(day: Long, dark: Long) = (if (night) dark else day).toInt()

    val ACCENT get() = pick(0xFF2F6BFF, 0xFF5B8CFF)
    val ACCENT_PRESSED get() = pick(0xFF1F55E0, 0xFF4677F0)
    val ACCENT_SOFT get() = pick(0xFFEAF0FF, 0xFF1D2A4A)
    val BG get() = pick(0xFFF4F5F7, 0xFF0E0F12)
    val SURFACE get() = pick(0xFFFFFFFF, 0xFF1A1C20)
    val TEXT get() = pick(0xFF14161A, 0xFFF2F3F5)
    val TEXT_2 get() = pick(0xFF5F6670, 0xFFA7ADB6)
    val TEXT_3 get() = pick(0xFF9AA0A8, 0xFF6E747D)
    val LINE get() = pick(0xFFE9EBEF, 0xFF2A2D33)
    val FIELD get() = pick(0xFFF4F5F7, 0xFF24272C)
    val SUCCESS get() = pick(0xFF18A058, 0xFF34C77B)
    val SUCCESS_SOFT get() = pick(0xFFE7F6EE, 0xFF15301F)
    val DANGER get() = pick(0xFFE5484D, 0xFFFF6369)
    val DANGER_SOFT get() = pick(0xFFFDECEC, 0xFF3A1D1F)
    /** The floating bubble stays light on every background so it is always easy to find. */
    val BUBBLE get() = pick(0xFFFFFFFF, 0xFF26292F)

    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    fun Context.dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    fun Context.dpi(v: Float): Int = dp(v).toInt()

    fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun ripple(bg: GradientDrawable?, rippleColor: Int = if (night) 0x22FFFFFF else 0x14000000) =
        RippleDrawable(ColorStateList.valueOf(rippleColor), bg, bg ?: GradientDrawable().apply { setColor(-1) })
}
