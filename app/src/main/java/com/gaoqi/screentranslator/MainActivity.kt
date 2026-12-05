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
import android.graphics.Typeface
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.gaoqi.screentranslator.capture.CaptureService
import com.gaoqi.screentranslator.store.AppSettings
import com.gaoqi.screentranslator.translate.ImageTranslationProvider
import com.gaoqi.screentranslator.translate.ProviderRegistry
import com.gaoqi.screentranslator.ui.Design
import com.gaoqi.screentranslator.ui.Design.dp
import com.gaoqi.screentranslator.ui.Design.dpi

class MainActivity : Activity() {
    companion object {
        const val ACTION_STATE_CHANGED = "com.gaoqi.screentranslator.STATE"
        private const val REQ_PROJECTION = 1
        private const val REQ_NOTIFY = 2
    }

    private lateinit var settings: AppSettings
    private lateinit var root: LinearLayout
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusBody: TextView
    private lateinit var primary: TextView
    private lateinit var overlayRow: TextView
    private lateinit var providerValue: TextView
    private lateinit var languageValue: TextView
    private lateinit var fieldsBox: LinearLayout
    private lateinit var consoleLink: TextView
    private val inputs = linkedMapOf<String, EditText>()
    private var provider: ImageTranslationProvider = ProviderRegistry.default
    private var pendingStart = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { refreshStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings(this)
        provider = settings.provider
        setContentView(buildUi())
        bindProvider()
        val filter = IntentFilter(ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(stateReceiver, filter)
    }

    override fun onDestroy() { unregisterReceiver(stateReceiver); super.onDestroy() }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        if (pendingStart && Settings.canDrawOverlays(this)) { pendingStart = false; requestProjection() }
    }

    override fun onPause() { saveConfig(); super.onPause() }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Design.BG); clipToPadding = false }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(20f), 0, dpi(20f), dpi(32f)) }
        scroll.addView(root)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom); insets
        }

        // Header
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(4f), dpi(28f), 0, dpi(24f)) }
        header.addView(TextView(this).apply {
            text = "译"; setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = Design.rounded(Design.ACCENT, dp(14f))
        }, LinearLayout.LayoutParams(dpi(48f), dpi(48f)))
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dpi(14f), 0, 0, 0)
            addView(text("截屏翻译", 24f, Design.TEXT, bold = true))
            addView(text("框选屏幕任意区域，原位显示译文", 13.5f, Design.TEXT_2).apply { setPadding(0, dpi(2f), 0, 0) })
        })
        root.addView(header)

        // Status card
        val status = card()
        val statusHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusDot = View(this)
        statusHead.addView(statusDot, LinearLayout.LayoutParams(dpi(8f), dpi(8f)).apply { rightMargin = dpi(10f) })
        statusTitle = text("", 17f, Design.TEXT, bold = true)
        statusHead.addView(statusTitle)
        status.addView(statusHead)
        statusBody = text("", 14f, Design.TEXT_2).apply { setPadding(0, dpi(8f), 0, dpi(18f)); setLineSpacing(dp(3f), 1f) }
        status.addView(statusBody)
        primary = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 16f; typeface = Design.MEDIUM; isClickable = true
            setOnClickListener { onPrimary() }
        }
        status.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(50f)))
        overlayRow = text("", 13f, Design.TEXT_3).apply {
            gravity = Gravity.CENTER; setPadding(0, dpi(12f), 0, 0)
            setOnClickListener { openOverlaySettings() }
        }
        status.addView(overlayRow)
        root.addView(status)

        // Service
        root.addView(sectionTitle("翻译服务"))
        val service = card(padV = 4f)
        providerValue = TextView(this)
        service.addView(row("服务平台", providerValue) { pickProvider() })
        service.addView(divider())
        fieldsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dpi(12f), 0, dpi(4f)) }
        service.addView(fieldsBox)
        consoleLink = text("", 13.5f, Design.ACCENT).apply {
            typeface = Design.MEDIUM; setPadding(0, dpi(6f), 0, dpi(14f))
            setOnClickListener { provider.consoleUrl?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
        }
        service.addView(consoleLink)
        root.addView(service)

        // Language
        root.addView(sectionTitle("语言"))
        val lang = card(padV = 4f)
        lang.addView(row("原文", text("自动识别", 15f, Design.TEXT_3), null))
        lang.addView(divider())
        languageValue = TextView(this)
        lang.addView(row("译为", languageValue) { pickLanguage() })
        root.addView(lang)

        // How to
        root.addView(sectionTitle("使用方法"))
        val how = card()
        listOf(
            "开启悬浮翻译，屏幕边缘会出现“译”悬浮球",
            "在任意应用里点按悬浮球，拖动框选文字区域",
            "译文原位覆盖显示，按住查看原图，点 × 关闭",
        ).forEachIndexed { i, s ->
            how.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, if (i == 0) 0 else dpi(14f), 0, 0)
                addView(TextView(context).apply {
                    text = "${i + 1}"; gravity = Gravity.CENTER; textSize = 12f; typeface = Design.MEDIUM
                    setTextColor(Design.ACCENT); background = Design.rounded(Design.ACCENT_SOFT, dp(11f))
                }, LinearLayout.LayoutParams(dpi(22f), dpi(22f)).apply { rightMargin = dpi(12f) })
                addView(text(s, 14.5f, Design.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        root.addView(how)

        root.addView(text("凭据加密保存在本机，仅上传框选区域，截图不落盘。\n版本 ${packageManager.getPackageInfo(packageName, 0).versionName}", 12f, Design.TEXT_3).apply {
            gravity = Gravity.CENTER; setPadding(0, dpi(24f), 0, 0); setLineSpacing(dp(4f), 1f)
        })
        return scroll
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    private fun card(padV: Float = 20f) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Design.rounded(Design.SURFACE, dp(18f))
        setPadding(dpi(18f), dpi(padV), dpi(18f), dpi(padV))
        elevation = dp(0.5f)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun sectionTitle(s: String) = text(s, 13f, Design.TEXT_2).apply {
        typeface = Design.MEDIUM; setPadding(dpi(6f), dpi(26f), 0, dpi(10f))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Design.LINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun row(label: String, value: TextView, onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dpi(56f)
        addView(text(label, 15.5f, Design.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        value.textSize = 15f
        if (onClick != null) value.setTextColor(Design.TEXT_2)
        addView(value)
        if (onClick != null) {
            addView(text("›", 20f, Design.TEXT_3).apply { setPadding(dpi(8f), 0, 0, dpi(2f)) })
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    private fun bindProvider() {
        providerValue.text = provider.displayName
        fieldsBox.removeAllViews(); inputs.clear()
        val values = settings.config(provider)
        provider.configFields.forEach { f ->
            fieldsBox.addView(text(f.label, 13f, Design.TEXT_2).apply { setPadding(dpi(2f), dpi(4f), 0, dpi(8f)) })
            val box = FrameLayout(this)
            val input = EditText(this).apply {
                setText(values[f.key].orEmpty())
                hint = f.hint; setHintTextColor(Design.TEXT_3); setTextColor(Design.TEXT); textSize = 15f
                isSingleLine = true
                background = GradientDrawable().apply { setColor(Design.FIELD); cornerRadius = dp(12f) }
                setPadding(dpi(14f), 0, dpi(14f), 0)
                // Plain text field: system default keyboard, normal copy/paste (no password variation → no secure keyboard).
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                typeface = Typeface.DEFAULT
            }
            box.addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(48f)))
            fieldsBox.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dpi(10f) })
            inputs[f.key] = input
        }
        consoleLink.visibility = if (provider.consoleUrl != null) View.VISIBLE else View.GONE
        consoleLink.text = "前往${provider.displayName}开放平台开通服务  ›"
        languageValue.text = provider.languages.first { it.code == settings.target(provider) }.label
    }

    private fun saveConfig() {
        settings.saveConfig(provider, inputs.mapValues { it.value.text.toString() })
    }

    private fun pickProvider() {
        val all = ProviderRegistry.all
        val names = all.map { "${it.displayName} · ${it.description}" }.toTypedArray()
        dialog().setTitle("服务平台")
            .setSingleChoiceItems(names, all.indexOf(provider)) { d, which ->
                saveConfig()
                provider = all[which]; settings.providerId = provider.id
                bindProvider(); refreshStatus(); d.dismiss()
            }.show()
    }

    private fun pickLanguage() {
        val langs = provider.languages
        val cur = langs.indexOfFirst { it.code == settings.target(provider) }
        dialog().setTitle("译为")
            .setSingleChoiceItems(langs.map { it.label }.toTypedArray(), cur) { d, which ->
                settings.targetLanguage = langs[which].code
                languageValue.text = langs[which].label; d.dismiss()
            }.show()
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)

    // ---------------- state & actions ----------------

    private fun refreshStatus() {
        val running = CaptureService.isRunning
        statusDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (running) Design.SUCCESS else Design.TEXT_3) }
        statusTitle.text = if (running) "悬浮翻译已开启" else "悬浮翻译未开启"
        statusBody.text = if (running) "切换到任意应用，点按屏幕边缘的“译”即可框选翻译。"
            else "开启后，屏幕边缘出现悬浮球，随时框选翻译当前画面。"
        if (running) {
            primary.text = "关闭悬浮翻译"; primary.setTextColor(Design.DANGER)
            primary.background = Design.ripple(Design.rounded(0xFFFDECEC.toInt(), dp(14f)))
        } else {
            primary.text = "开启悬浮翻译"; primary.setTextColor(Color.WHITE)
            primary.background = Design.ripple(Design.rounded(Design.ACCENT, dp(14f)), 0x33FFFFFF)
        }
        val overlay = Settings.canDrawOverlays(this)
        overlayRow.text = if (overlay) "悬浮窗权限已授权" else "需要悬浮窗权限 · 去开启"
        overlayRow.setTextColor(if (overlay) Design.TEXT_3 else Design.ACCENT)
        overlayRow.isClickable = !overlay
    }

    private fun onPrimary() {
        if (CaptureService.isRunning) { CaptureService.stop(this); primary.postDelayed({ refreshStatus() }, 300); return }
        saveConfig()
        val missing = provider.configFields.firstOrNull { it.required && inputs[it.key]?.text.isNullOrBlank() }
        if (missing != null) {
            Toast.makeText(this, "请先填写${missing.label}", Toast.LENGTH_SHORT).show()
            inputs[missing.key]?.requestFocus(); return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            return // continue in onRequestPermissionsResult
        }
        continueStart()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFY) continueStart()
    }

    private fun continueStart() {
        if (!Settings.canDrawOverlays(this)) {
            dialog().setTitle("需要悬浮窗权限")
                .setMessage("悬浮球和译文需要显示在其他应用上层。请在接下来的页面中允许“截屏翻译”显示在其他应用上层。")
                .setPositiveButton("去开启") { _, _ -> pendingStart = true; openOverlaySettings() }
                .setNegativeButton("取消", null).show()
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
            Toast.makeText(this, "需要允许屏幕录制才能截图翻译", Toast.LENGTH_SHORT).show(); return
        }
        startForegroundService(Intent(this, CaptureService::class.java)
            .setAction(CaptureService.ACTION_START)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data))
        primary.postDelayed({
            refreshStatus()
            if (CaptureService.isRunning) {
                Toast.makeText(this, "已开启，点按“译”悬浮球开始翻译", Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            }
        }, 500)
    }
}
