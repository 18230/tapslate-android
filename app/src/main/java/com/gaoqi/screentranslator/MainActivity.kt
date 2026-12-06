package com.gaoqi.screentranslator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.gaoqi.screentranslator.capture.CaptureService
import com.gaoqi.screentranslator.store.AppSettings
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.CancelledException
import com.gaoqi.screentranslator.translate.ImageTranslationProvider
import com.gaoqi.screentranslator.translate.TranslateException
import com.gaoqi.screentranslator.ui.Design
import com.gaoqi.screentranslator.ui.Design.dp
import com.gaoqi.screentranslator.ui.Design.dpi
import com.gaoqi.screentranslator.ui.Icons
import com.gaoqi.screentranslator.ui.LanguagePicker

class MainActivity : Activity() {
    companion object {
        private const val SPLASH_MS = 1200L
        const val ACTION_STATE_CHANGED = "com.gaoqi.screentranslator.STATE"
        private const val REQ_PROJECTION = 1
        private const val REQ_NOTIFY = 2
    }

    private lateinit var settings: AppSettings
    private lateinit var root: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusBody: TextView
    private lateinit var primary: TextView
    private lateinit var permBox: LinearLayout
    private lateinit var overlayState: TextView
    private lateinit var notifyState: TextView
    private lateinit var languageValue: TextView
    private lateinit var languageSub: TextView
    private lateinit var themeValue: TextView
    private lateinit var appLangValue: TextView
    private lateinit var fieldsBox: LinearLayout
    private lateinit var advancedBody: LinearLayout
    private lateinit var advancedArrow: ImageView
    private lateinit var testBtn: TextView
    private lateinit var testStatus: TextView
    private val inputs = linkedMapOf<String, EditText>()
    private var provider: ImageTranslationProvider = com.gaoqi.screentranslator.translate.llm.LlmOverlayProvider
    private var pendingStart = false
    private var pendingMoveToBack = false
    private var testCancel: CancelToken? = null

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            refreshStatus()
            if (pendingMoveToBack && CaptureService.isRunning) {
                pendingMoveToBack = false
                Toast.makeText(this@MainActivity, R.string.started_toast, Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            }
        }
    }

    override fun attachBaseContext(base: Context) { super.attachBaseContext(AppLocale.wrap(base)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        Design.themeRes(this)?.let { setTheme(it) }
        applySplashTheme()
        super.onCreate(savedInstanceState)
        Design.update(this)
        settings = AppSettings(this)
        provider = settings.provider
        styleWindow()
        setContentView(buildUi()); holdSplash(savedInstanceState)
        bindProvider()
        val filter = IntentFilter(ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(stateReceiver, filter)
    }

    override fun onDestroy() {
        testCancel?.cancel(); testCancel = null
        unregisterReceiver(stateReceiver)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        if (pendingStart && Settings.canDrawOverlays(this)) { pendingStart = false; onPrimary() }
    }

    override fun onPause() { saveConfig(); super.onPause() }

    /** Android 13+: the launch splash uses the in-app Light/Dark choice from the next launch on. */
    /** Holds the launch splash for about 1.2 s (cold start only), then lets the system remove it (no custom exit: taking over the splash view makes ColorOS redraw it and blink). */
    private fun holdSplash(saved: Bundle?) {
        if (saved != null) return
        val start = android.os.SystemClock.uptimeMillis()
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (android.os.SystemClock.uptimeMillis() - start < SPLASH_MS) { content.postInvalidateDelayed(50); return false }
                content.viewTreeObserver.removeOnPreDrawListener(this); return true
            }
        })
    }

    private fun applySplashTheme() {
        if (Build.VERSION.SDK_INT >= 33) runCatching { splashScreen.setSplashScreenTheme(Design.themeRes(this) ?: 0) }
    }

    private fun styleWindow() {
        window.decorView.setBackgroundColor(Design.BG)
        if (Build.VERSION.SDK_INT >= 30) {
            val light = if (Design.night) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(light,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        }
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Design.BG); clipToPadding = false; isVerticalScrollBarEnabled = false }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPaddingRelative(dpi(18f), 0, dpi(18f), dpi(28f)) }
        scroll.addView(root)
        // Opaque strip behind the status bar, so scrolled content never runs under the clock and icons.
        val scrim = View(this).apply { setBackgroundColor(Design.BG) }
        val frame = android.widget.FrameLayout(this).apply {
            addView(scroll, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(scrim, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        }
        frame.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION") val top = insets.systemWindowInsetTop
            @Suppress("DEPRECATION") val bottom = insets.systemWindowInsetBottom
            scroll.setPadding(0, top, 0, bottom)
            scrim.layoutParams = scrim.layoutParams.apply { height = top }
            insets
        }

        // Header: app icon, name, one-line promise.
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPaddingRelative(dpi(4f), dpi(26f), 0, dpi(22f)) }
        header.addView(ImageView(this).apply {
            setImageDrawable(packageManager.getApplicationIcon(packageName))
        }, LinearLayout.LayoutParams(dpi(52f), dpi(52f)))
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPaddingRelative(dpi(14f), 0, 0, 0)
            addView(text(getString(R.string.app_title), 24f, Design.TEXT, bold = true))
            addView(text(getString(R.string.tagline), 14f, Design.TEXT_2).apply { setPadding(0, dpi(3f), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        // Status card: state, one action, and what is still needed.
        val status = card(padV = 20f)
        statusTitle = text("", 20f, Design.TEXT, bold = true)
        status.addView(statusTitle)
        statusBody = text("", 14.5f, Design.TEXT_2).apply { setPadding(0, dpi(6f), 0, dpi(18f)); setLineSpacing(dp(3f), 1f) }
        status.addView(statusBody)
        primary = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 16f; typeface = Design.MEDIUM; isClickable = true
            setOnClickListener { onPrimary() }
        }
        status.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(52f)))
        permBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dpi(14f), 0, 0) }
        overlayState = TextView(this)
        notifyState = TextView(this)
        permBox.addView(permRow(Icons.layers(this, Design.TEXT_2), getString(R.string.perm_overlay), overlayState) { openOverlaySettings() })
        if (Build.VERSION.SDK_INT >= 33) {
            permBox.addView(permRow(Icons.bell(this, Design.TEXT_2), getString(R.string.perm_notify), notifyState) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            })
        }
        status.addView(permBox)
        root.addView(status)

        // Language
        root.addView(sectionTitle(getString(R.string.section_language)))
        val lang = card(padV = 4f)
        lang.addView(row(Icons.globe(this, Design.TEXT_2), getString(R.string.lang_source), text(getString(R.string.lang_auto), 15f, Design.TEXT_3), null))
        lang.addView(divider(inset = 36f))
        languageValue = TextView(this).apply { textSize = 15f; setTextColor(Design.TEXT); typeface = Design.MEDIUM; textDirection = View.TEXT_DIRECTION_LOCALE }
        languageSub = TextView(this).apply { textSize = 12f; setTextColor(Design.TEXT_3) }
        val valueBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.END
            addView(languageValue); addView(languageSub)
        }
        lang.addView(row(Icons.sparkle(this, Design.ACCENT), getString(R.string.lang_target), valueBox) { pickLanguage() })
        root.addView(lang)

        // How it works
        root.addView(sectionTitle(getString(R.string.section_howto)))
        val how = card(padV = 18f)
        listOf(R.string.step1, R.string.step2, R.string.step3).forEachIndexed { i, s ->
            how.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
                setPadding(0, if (i == 0) 0 else dpi(14f), 0, 0)
                addView(TextView(context).apply {
                    text = "${i + 1}"; gravity = Gravity.CENTER; textSize = 12f; typeface = Design.MEDIUM
                    setTextColor(Design.ACCENT); background = Design.rounded(Design.ACCENT_SOFT, dp(11f))
                }, LinearLayout.LayoutParams(dpi(22f), dpi(22f)).apply { marginEnd = dpi(12f) })
                addView(text(getString(s), 14.5f, Design.TEXT).apply { setLineSpacing(dp(2.5f), 1f) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        root.addView(how)

        // General: appearance and app language.
        root.addView(sectionTitle(getString(R.string.section_general)))
        val general = card(padV = 4f)
        themeValue = TextView(this).apply { textSize = 15f; setTextColor(Design.TEXT_2) }
        general.addView(row(Icons.contrast(this, Design.TEXT_2), getString(R.string.appearance), themeValue) { pickTheme() })
        general.addView(divider(inset = 36f))
        appLangValue = TextView(this).apply { textSize = 15f; setTextColor(Design.TEXT_2); textDirection = View.TEXT_DIRECTION_LOCALE }
        general.addView(row(Icons.translate(this, Design.TEXT_2), getString(R.string.app_language), appLangValue) { pickAppLanguage() })
        root.addView(general)
        bindGeneral()

        // Advanced: translation service and its settings, collapsed by default.
        root.addView(View(this), LinearLayout.LayoutParams(1, dpi(14f)))
        val adv = card(padV = 4f)
        advancedArrow = ImageView(this).apply { setImageDrawable(Icons.chevronDown(this@MainActivity, Design.TEXT_3)) }
        adv.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dpi(56f)
            addView(icon(Icons.sliders(this@MainActivity, Design.TEXT_2)))
            addView(text(getString(R.string.section_advanced), 15.5f, Design.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(advancedArrow, LinearLayout.LayoutParams(dpi(20f), dpi(20f)))
            isClickable = true; background = Design.ripple(null)
            setOnClickListener { toggleAdvanced() }
        })
        advancedBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        advancedBody.addView(divider())
        fieldsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dpi(12f), 0, dpi(4f)) }
        advancedBody.addView(fieldsBox)
        testBtn = TextView(this).apply {
            text = getString(R.string.test_connection); gravity = Gravity.CENTER; textSize = 14.5f; typeface = Design.MEDIUM
            setTextColor(Design.ACCENT); background = Design.ripple(Design.rounded(Design.ACCENT_SOFT, dp(12f)))
            isClickable = true; isFocusable = true; setOnClickListener { onTestConnection() }
        }
        advancedBody.addView(testBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(44f)).apply {
            topMargin = dpi(2f); bottomMargin = dpi(12f)
        })
        testStatus = text("", 13f, Design.TEXT_2).apply {
            visibility = View.GONE; setLineSpacing(dp(2.5f), 1f)
            setPaddingRelative(dpi(2f), 0, dpi(2f), dpi(14f))
        }
        advancedBody.addView(testStatus)
        adv.addView(advancedBody)
        root.addView(adv)

        // Privacy + version
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP; setPaddingRelative(dpi(6f), dpi(22f), dpi(6f), 0)
            addView(ImageView(context).apply { setImageDrawable(Icons.shield(this@MainActivity, Design.TEXT_3)) },
                LinearLayout.LayoutParams(dpi(16f), dpi(16f)).apply { marginEnd = dpi(8f); topMargin = dpi(1f) })
            addView(text(getString(R.string.privacy_note), 12.5f, Design.TEXT_3).apply { setLineSpacing(dp(3f), 1f) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        root.addView(text(getString(R.string.version, packageManager.getPackageInfo(packageName, 0).versionName ?: ""), 12f, Design.TEXT_3).apply {
            gravity = Gravity.CENTER_HORIZONTAL; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(0, dpi(18f), 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return frame
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        // Japanese/Korean: wrap at phrase (word) boundaries so a word is never split mid-way.
        if (Build.VERSION.SDK_INT >= 33) lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
        if (bold) {
            typeface = Design.BOLD
            // Titles: break CJK at phrase boundaries and balance lines, so no single character is left alone.
            if (Build.VERSION.SDK_INT >= 33) lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        }
    }

    private fun fieldButton(d: Drawable, desc: String) = ImageView(this).apply {
        setImageDrawable(d); contentDescription = desc
        scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(dpi(9f), dpi(9f), dpi(9f), dpi(9f))
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Design.LINE), null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF000000.toInt()) })
        isClickable = true; isFocusable = true
    }

    private fun icon(d: Drawable) = ImageView(this).apply {
        setImageDrawable(d)
        layoutParams = LinearLayout.LayoutParams(dpi(22f), dpi(22f)).apply { marginEnd = dpi(14f) }
    }

    private fun card(padV: Float = 20f) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Design.rounded(Design.SURFACE, dp(20f))
        setPaddingRelative(dpi(18f), dpi(padV), dpi(18f), dpi(padV))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun sectionTitle(s: String) = text(s, 13f, Design.TEXT_2).apply {
        typeface = Design.MEDIUM; setPaddingRelative(dpi(6f), dpi(24f), 0, dpi(10f))
    }

    private fun divider(inset: Float = 0f) = View(this).apply {
        setBackgroundColor(Design.LINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dpi(inset) }
    }

    private fun row(icon: Drawable?, label: String, value: View, onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dpi(58f); setPadding(0, dpi(8f), 0, dpi(8f))
        if (icon != null) addView(icon(icon))
        addView(text(label, 15.5f, Design.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(value)
        if (onClick != null) {
            addView(ImageView(context).apply { setImageDrawable(Icons.chevron(this@MainActivity, Design.TEXT_3)) },
                LinearLayout.LayoutParams(dpi(18f), dpi(18f)).apply { marginStart = dpi(6f) })
            isClickable = true; background = Design.ripple(null)
            setOnClickListener { onClick() }
        }
    }

    private fun permRow(icon: Drawable, label: String, state: TextView, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dpi(46f)
        addView(icon(icon).apply { layoutParams = LinearLayout.LayoutParams(dpi(20f), dpi(20f)).apply { marginEnd = dpi(12f) } })
        addView(text(label, 14.5f, Design.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        state.textSize = 13.5f; state.typeface = Design.MEDIUM; state.compoundDrawablePadding = dpi(4f)
        state.setPaddingRelative(dpi(12f), dpi(6f), dpi(12f), dpi(6f))
        addView(state)
        tag = onClick
    }

    private fun toggleAdvanced() {
        val open = advancedBody.visibility != View.VISIBLE
        advancedBody.visibility = if (open) View.VISIBLE else View.GONE
        advancedArrow.animate().rotation(if (open) 180f else 0f).setDuration(180).start()
    }

    private fun bindProvider() {
        fieldsBox.removeAllViews(); inputs.clear()
        val values = settings.config(provider)
        provider.configFields.forEach { f ->
            fieldsBox.addView(text(f.label, 13f, Design.TEXT_2).apply { setPaddingRelative(dpi(2f), dpi(4f), 0, dpi(8f)) })
            val input = EditText(this).apply {
                setText(values[f.key].orEmpty())
                hint = f.hint; setHintTextColor(Design.TEXT_3); setTextColor(Design.TEXT); textSize = 15f
                isSingleLine = true
                background = null
                setPadding(dpi(14f), 0, dpi(if (f.secret) 4f else 14f), 0)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                // Plain text field: system default keyboard, normal copy/paste (no password variation → no secure keyboard).
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                textDirection = View.TEXT_DIRECTION_LTR
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { setColor(Design.FIELD); cornerRadius = dp(12f) }
                addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            if (f.secret) {
                // Masked like a password, but the input type stays plain text: the system keyboard
                // (not OPPO's secure one) is used, so long-press paste and the paste button both work.
                input.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
                val eye = fieldButton(Icons.eye(this, Design.TEXT_2), getString(R.string.show_key))
                eye.setOnClickListener {
                    val hidden = input.transformationMethod != null
                    input.transformationMethod = if (hidden) null else android.text.method.PasswordTransformationMethod.getInstance()
                    input.setSelection(input.text.length)
                    eye.setImageDrawable(Icons.eye(this, Design.TEXT_2, off = hidden))
                    eye.contentDescription = getString(if (hidden) R.string.hide_key else R.string.show_key)
                }
                val paste = fieldButton(Icons.clipboard(this, Design.TEXT_2), getString(R.string.paste))
                paste.setOnClickListener {
                    val clip = getSystemService(android.content.ClipboardManager::class.java).primaryClip
                    val s = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
                    if (s.isNotEmpty()) { input.setText(s); input.setSelection(s.length) }
                }
                box.addView(paste, LinearLayout.LayoutParams(dpi(40f), dpi(40f)))
                box.addView(eye, LinearLayout.LayoutParams(dpi(40f), dpi(40f)).apply { marginEnd = dpi(4f) })
            }
            fieldsBox.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(48f)).apply { bottomMargin = dpi(10f) })
            inputs[f.key] = input
        }
        bindLanguage()
    }

    private fun bindLanguage() {
        val code = settings.target(provider)
        val l = provider.languages.first { it.code == code }
        languageValue.text = l.label
        val loc = LanguagePicker.localizedName(code)
        languageSub.text = loc
        languageSub.visibility = if (LanguagePicker.redundant(code, l.label, loc)) View.GONE else View.VISIBLE
    }

    private fun saveConfig() {
        settings.saveConfig(provider, inputs.mapValues { it.value.text.toString() })
    }

    private fun onTestConnection() {
        saveConfig()
        val cfg = settings.config(provider)
        val missing = provider.configFields.firstOrNull { it.required && cfg[it.key].isNullOrBlank() }
        if (missing != null) {
            Toast.makeText(this, getString(R.string.fill_first, missing.label), Toast.LENGTH_SHORT).show()
            inputs[missing.key]?.requestFocus()
            return
        }
        testCancel?.cancel()
        val token = CancelToken().also { testCancel = it }
        testBtn.isEnabled = false
        testBtn.alpha = 0.6f
        testBtn.text = getString(R.string.testing_connection)
        testStatus.visibility = View.GONE
        Thread {
            val outcome = runCatching { provider.testConnection(cfg, token) }
            runOnUiThread {
                if (isDestroyed || isFinishing || token.isCancelled) return@runOnUiThread
                testCancel = null
                testBtn.isEnabled = true
                testBtn.alpha = 1f
                testBtn.text = getString(R.string.test_connection)
                outcome.onSuccess { ms ->
                    testStatus.setTextColor(Design.SUCCESS)
                    testStatus.text = "✓ " + getString(R.string.test_success, ms)
                    testStatus.visibility = View.VISIBLE
                }.onFailure { e ->
                    if (e is CancelledException) return@onFailure
                    testStatus.setTextColor(Design.DANGER)
                    testStatus.text = when (e) {
                        is TranslateException -> e.message
                        else -> getString(R.string.translate_failed, e.javaClass.simpleName)
                    }
                    testStatus.visibility = View.VISIBLE
                }
            }
        }.start()
    }


    private val themes = listOf("system" to R.string.theme_system, "light" to R.string.theme_light, "dark" to R.string.theme_dark)

    private fun appLangLabel(tag: String): String = when (tag) {
        "" -> getString(R.string.theme_system)
        "pt" -> "Português"
        else -> com.gaoqi.screentranslator.translate.llm.LlmLanguages.all.firstOrNull { it.code == tag }?.label
            ?: java.util.Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
    }

    /** Redraws the screen with the current palette (theme switch takes effect at once). */
    private fun rebuild() {
        testCancel?.cancel(); testCancel = null
        styleWindow()
        setContentView(buildUi())
        bindProvider(); refreshStatus()
    }

    private fun bindGeneral() {
        themeValue.text = getString(themes.first { it.first == Design.theme(this) }.second)
        appLangValue.text = appLangLabel(AppLocale.current(this))
    }

    private fun pickTheme() {
        val cur = themes.indexOfFirst { it.first == Design.theme(this) }
        dialog().setTitle(R.string.appearance)
            .setSingleChoiceItems(themes.map { getString(it.second) }.toTypedArray(), cur) { d, which ->
                d.dismiss()
                if (which == cur) return@setSingleChoiceItems
                saveConfig()
                Design.setTheme(this, themes[which].first)
                Design.themeRes(this)?.let { setTheme(it) }
                applySplashTheme()
                rebuild()
            }.show()
    }

    private fun pickAppLanguage() {
        val opts = listOf(com.gaoqi.screentranslator.translate.Language("", getString(R.string.theme_system))) +
            AppLocale.tags.map { com.gaoqi.screentranslator.translate.Language(it, appLangLabel(it)) }
        LanguagePicker.show(this, opts, AppLocale.current(this), getString(R.string.app_language), suggested = false) { l ->
            if (l.code == AppLocale.current(this)) return@show
            saveConfig()
            AppLocale.set(this, l.code)
            if (Build.VERSION.SDK_INT < 33) recreate() // 13+ recreates by itself
        }
    }

    private fun pickLanguage() {
        LanguagePicker.show(this, provider.languages, settings.target(provider)) { l ->
            settings.targetLanguage = l.code
            bindLanguage()
        }
    }

    private fun dialog() = AlertDialog.Builder(this,
        if (Design.night) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)

    // ---------------- state & actions ----------------

    /** The status dot sits beside the first line of the title, not in the middle of a two-line title. */
    private fun alignDotToFirstLine() {
        if (statusTitle.getTag(R.id.dot_align) == null) {
            statusTitle.setTag(R.id.dot_align, true)
            statusTitle.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignDotToFirstLine() }
        }
        val l = statusTitle.layout ?: return
        val d = statusTitle.compoundDrawablesRelative[0] ?: return
        val size = dpi(9f)
        val dy = (l.getLineTop(0) + l.getLineBottom(0)) / 2 - l.height / 2 - size / 2
        if (d.bounds.top != dy) { d.setBounds(0, dy, size, dy + size); statusTitle.invalidate() }
    }

    private fun refreshStatus() {
        val running = CaptureService.isRunning
        statusTitle.text = getString(if (running) R.string.status_on_title else R.string.status_off_title)
        statusTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(if (running) Design.SUCCESS else Design.TEXT_3); setSize(dpi(9f), dpi(9f))
        }, null, null, null)
        statusTitle.compoundDrawablePadding = dpi(10f)
        alignDotToFirstLine()
        statusBody.text = getString(if (running) R.string.status_on_body else R.string.status_off_body)
        if (running) {
            primary.text = getString(R.string.action_stop); primary.setTextColor(Design.DANGER)
            primary.background = Design.ripple(Design.rounded(Design.DANGER_SOFT, dp(16f)))
        } else {
            primary.text = getString(R.string.action_start); primary.setTextColor(Color.WHITE)
            primary.background = Design.ripple(Design.rounded(Design.ACCENT, dp(16f)), 0x33FFFFFF)
        }
        val overlay = Settings.canDrawOverlays(this)
        val notify = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        bindPerm(overlayState, overlay)
        bindPerm(notifyState, notify)
        // Once everything is granted and running, the checklist has done its job.
        permBox.visibility = if (running && overlay && notify) View.GONE else View.VISIBLE
    }

    private fun bindPerm(state: TextView, granted: Boolean) {
        val row = state.parent as? View ?: return
        if (granted) {
            state.text = getString(R.string.perm_granted); state.setTextColor(Design.SUCCESS); state.background = null
            state.setCompoundDrawablesRelative(Icons.check(this, Design.SUCCESS).apply { setBounds(0, 0, dpi(16f), dpi(16f)) }, null, null, null)
            state.setPaddingRelative(0, dpi(6f), 0, dpi(6f))
            row.isClickable = false; row.setOnClickListener(null); row.background = null
        } else {
            state.text = getString(R.string.perm_allow); state.setTextColor(Design.ACCENT)
            state.background = Design.rounded(Design.ACCENT_SOFT, dp(14f))
            state.setCompoundDrawablesRelative(null, null, null, null)
            state.setPaddingRelative(dpi(12f), dpi(6f), dpi(12f), dpi(6f))
            @Suppress("UNCHECKED_CAST") val action = row.tag as? () -> Unit
            row.isClickable = true; row.setOnClickListener { action?.invoke() }
        }
    }

    private fun onPrimary() {
        if (CaptureService.isRunning) { CaptureService.stop(this); primary.postDelayed({ refreshStatus() }, 400); return }
        saveConfig()
        val missing = provider.configFields.firstOrNull { it.required && settings.config(provider)[it.key].isNullOrBlank() }
        if (missing != null) {
            Toast.makeText(this, getString(R.string.fill_first, missing.label), Toast.LENGTH_SHORT).show()
            if (advancedBody.visibility != View.VISIBLE) toggleAdvanced()
            inputs[missing.key]?.requestFocus(); return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("ui", MODE_PRIVATE).getBoolean("askedNotify", false)) {
            getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("askedNotify", true).apply()
            pendingAfterNotify = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            return // continue in onRequestPermissionsResult
        }
        continueStart()
    }

    private var pendingAfterNotify = false

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_NOTIFY) return
        refreshStatus()
        if (pendingAfterNotify) { pendingAfterNotify = false; continueStart() }
    }

    private fun continueStart() {
        if (!Settings.canDrawOverlays(this)) {
            dialog().setTitle(R.string.overlay_title)
                .setMessage(getString(R.string.overlay_msg, getString(R.string.app_name)))
                .setPositiveButton(R.string.go_allow) { _, _ -> pendingStart = true; openOverlaySettings() }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        requestProjection()
    }

    private fun openOverlaySettings() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun requestProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent()
        @Suppress("DEPRECATION") startActivityForResult(intent, REQ_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, R.string.projection_denied, Toast.LENGTH_SHORT).show(); return
        }
        pendingMoveToBack = true
        startForegroundService(Intent(this, CaptureService::class.java)
            .setAction(CaptureService.ACTION_START)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data))
        primary.postDelayed({
            refreshStatus()
            if (pendingMoveToBack && CaptureService.isRunning) {
                pendingMoveToBack = false
                Toast.makeText(this, R.string.started_toast, Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            } else {
                pendingMoveToBack = false
            }
        }, 800)
    }
}
