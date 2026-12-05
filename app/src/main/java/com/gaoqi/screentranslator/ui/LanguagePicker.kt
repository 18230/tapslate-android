package com.gaoqi.screentranslator.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.gaoqi.screentranslator.R
import com.gaoqi.screentranslator.translate.Language
import com.gaoqi.screentranslator.ui.Design.dp
import com.gaoqi.screentranslator.ui.Design.dpi
import java.util.Locale

/**
 * Bottom sheet for choosing the target language: each row shows the language in its own script and,
 * underneath, its name in the app's language. Rows always read from the start edge, so right-to-left
 * names (Arabic, Urdu, Persian, Hebrew) line up with the rest.
 */
object LanguagePicker {

    /** Name of [code] in the current app language ("阿拉伯语", "Arabic"). */
    fun localizedName(code: String): String {
        if (code.isEmpty()) return ""
        val ui = Locale.getDefault()
        val loc = Locale.forLanguageTag(code)
        val name = when (code) {
            else -> loc.getDisplayName(ui) // zh-Hans → "中文 (简体)" / "Chinese (Simplified)"
        }
        return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(ui) else it.toString() }
    }

    /** No subtitle when it adds nothing: same text, or the row is in the app's own language. */
    fun redundant(code: String, label: String, localized: String) =
        localized.isBlank() || localized.equals(label, ignoreCase = true) ||
            code.substringBefore('-') == Locale.getDefault().language

    fun show(ctx: Context, langs: List<Language>, selected: String, title: String = ctx.getString(R.string.lang_target),
             suggested: Boolean = true, onPick: (Language) -> Unit) {
        val dialog = Dialog(ctx)
        val sheet = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Design.SURFACE)
                cornerRadii = floatArrayOf(ctx.dp(24f), ctx.dp(24f), ctx.dp(24f), ctx.dp(24f), 0f, 0f, 0f, 0f)
            }
        }
        // Grabber + title
        sheet.addView(View(ctx).apply { background = Design.rounded(Design.LINE, ctx.dp(2f)) },
            LinearLayout.LayoutParams(ctx.dpi(36f), ctx.dpi(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ctx.dpi(10f) })
        sheet.addView(TextView(ctx).apply {
            text = title; textSize = 19f; setTextColor(Design.TEXT); typeface = Design.BOLD
            setPadding(ctx.dpi(22f), ctx.dpi(16f), ctx.dpi(22f), ctx.dpi(12f))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        val search = EditText(ctx).apply {
            hint = ctx.getString(R.string.lang_search); setHintTextColor(Design.TEXT_3); setTextColor(Design.TEXT); textSize = 15f
            isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = Design.rounded(Design.FIELD, ctx.dp(12f)); setPadding(ctx.dpi(14f), 0, ctx.dpi(14f), 0)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        sheet.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpi(44f)).apply {
            marginStart = ctx.dpi(18f); marginEnd = ctx.dpi(18f); bottomMargin = ctx.dpi(6f)
        })

        val adapter = Adapter(ctx, langs, selected, suggested)
        val list = ListView(ctx).apply {
            divider = null; selector = ColorDrawable(Color.TRANSPARENT); isVerticalScrollBarEnabled = false
            setPadding(0, 0, 0, ctx.dpi(16f)); clipToPadding = false
            this.adapter = adapter
            setOnItemClickListener { _, _, pos, _ ->
                (adapter.getItem(pos) as? Row.Item)?.let { onPick(it.lang); dialog.dismiss() }
            }
        }
        sheet.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { adapter.filter(s?.toString().orEmpty()); list.setSelection(0) }
        })

        sheet.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION") val nav = insets.systemWindowInsetBottom
            list.setPadding(0, 0, 0, ctx.dpi(16f) + nav); insets
        }
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val h = (ctx.resources.displayMetrics.heightPixels * 0.82f).toInt()
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h)
            setGravity(Gravity.BOTTOM)
            // Reach the very bottom edge (behind the gesture bar) so nothing shows through under the sheet.
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            setDimAmount(0.4f); addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        }
        dialog.show()
        adapter.positionOf(selected).takeIf { it > 3 }?.let { list.setSelection(it - 2) }
    }

    private sealed class Row {
        class Header(val title: String) : Row()
        class Item(val lang: Language, val localized: String) : Row()
    }

    private class Adapter(val ctx: Context, langs: List<Language>, val selected: String, val suggested: Boolean) : BaseAdapter() {
        private val items = langs.map { Row.Item(it, localizedName(it.code)) }
        private var rows: List<Row> = emptyList()

        init { filter("") }

        fun filter(q: String) {
            val query = q.trim().lowercase()
            rows = if (query.isEmpty() && !suggested) items
            else if (query.isEmpty()) {
                // Suggested: the current choice, the phone's language and English, then everything.
                val sys = Locale.getDefault().language
                val sug = items.filter { it.lang.code == selected || it.lang.code.substringBefore('-') == sys || it.lang.code == "en" }
                    .sortedBy { if (it.lang.code == selected) 0 else 1 }
                listOf(Row.Header(ctx.getString(R.string.lang_suggested))) + sug +
                    Row.Header(ctx.getString(R.string.lang_all)) + items
            } else items.filter {
                it.lang.label.lowercase().contains(query) || it.localized.lowercase().contains(query) ||
                    it.lang.code.lowercase().startsWith(query) || Locale.forLanguageTag(it.lang.code).getDisplayName(Locale.ENGLISH).lowercase().contains(query)
            }
            notifyDataSetChanged()
        }

        fun positionOf(code: String) = rows.indexOfLast { it is Row.Item && it.lang.code == code }

        override fun getCount() = rows.size
        override fun getItem(p: Int): Any = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (rows[p] is Row.Header) 0 else 1
        override fun isEnabled(p: Int) = rows[p] is Row.Item

        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View = when (val r = rows[p]) {
            is Row.Header -> ((convert as? TextView) ?: TextView(ctx).apply {
                textSize = 13f; setTextColor(Design.TEXT_2); typeface = Design.MEDIUM
                setPadding(ctx.dpi(22f), ctx.dpi(16f), ctx.dpi(22f), ctx.dpi(6f))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }).apply { text = r.title }
            is Row.Item -> {
                val v = (convert as? LinearLayout) ?: itemView()
                val texts = v.getChildAt(0) as LinearLayout
                val on = r.lang.code == selected
                (texts.getChildAt(0) as TextView).apply { text = r.lang.label; setTextColor(if (on) Design.ACCENT else Design.TEXT) }
                (texts.getChildAt(1) as TextView).apply {
                    text = r.localized
                    visibility = if (redundant(r.lang.code, r.lang.label, r.localized)) View.GONE else View.VISIBLE
                }
                v.getChildAt(1).visibility = if (on) View.VISIBLE else View.INVISIBLE
                v
            }
        }

        private fun itemView() = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpi(60f)
            setPadding(ctx.dpi(22f), ctx.dpi(8f), ctx.dpi(18f), ctx.dpi(8f))
            background = Design.ripple(null)
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    textSize = 16.5f; typeface = Design.MEDIUM
                    // Each name reads in its own direction but always starts at the row's start edge.
                    textDirection = View.TEXT_DIRECTION_LOCALE; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                addView(TextView(ctx).apply {
                    textSize = 13f; setTextColor(Design.TEXT_2); setPadding(0, ctx.dpi(2f), 0, 0)
                    textDirection = View.TEXT_DIRECTION_LOCALE; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(ctx).apply { setImageDrawable(Icons.check(ctx, Design.ACCENT)) },
                LinearLayout.LayoutParams(ctx.dpi(22f), ctx.dpi(22f)))
        }
    }
}
