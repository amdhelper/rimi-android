/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.clipboard

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.osfans.trime.R
import com.osfans.trime.data.db.ClipboardHelper
import com.osfans.trime.data.db.DatabaseBean
import com.osfans.trime.ime.clipboard.ClipboardSearch
import com.osfans.trime.ime.clipboard.ClipboardSearchBridge
import com.osfans.trime.ime.keyboard.t9.ChinesePinyinHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 剪贴板搜索（剪贴板深功能，0.1.35）：文字 + 拼音（全拼 / 首字母）边打边筛。
 *
 * 入口：剪贴板面板顶部放大镜按钮 / 设置 → 剪贴板 →「搜索剪贴板」。
 * 输入框故意用 VISIBLE_PASSWORD 变体：Rimi 的 KeyboardWindow 对 `.ascii` 字段会切
 * 英文键盘并开 ascii_mode，打出的字母直接进输入框（拼音搜索要原始字母，不能走 RIME 组字）。
 * 点一条结果 → [ClipboardSearchBridge] 交给 IME，回到应用键盘重弹时直接上屏。
 *
 * 视障友好：深色高对比、大字号（与实时字幕页同色板）。
 */
class ClipboardSearchActivity : Activity() {
    companion object {
        private val BG = 0xFF0B1220.toInt()
        private val PANEL = 0xFF111827.toInt()
        private val TEXT = 0xFFF8FAFC.toInt()
        private val MUTED = 0xFF94A3B8.toInt()
        private val STROKE = 0xFF334155.toInt()
    }

    private val scope = MainScope()
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var rows: LinearLayout
    private var beans: List<DatabaseBean> = emptyList()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(
        bg: Int,
        radiusDp: Int,
        stroke: Int? = null,
    ): GradientDrawable =
        GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        setContentView(buildRoot())
        input.requestFocus()
        input.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?,
                    start: Int,
                    count: Int,
                    after: Int,
                ) = Unit

                override fun onTextChanged(
                    s: CharSequence?,
                    start: Int,
                    before: Int,
                    count: Int,
                ) = Unit

                override fun afterTextChanged(s: Editable?) {
                    applyFilter()
                }
            },
        )
        scope.launch {
            runCatching { ChinesePinyinHelper.init(applicationContext) }
            val loaded = withContext(Dispatchers.IO) { runCatching { ClipboardHelper.allBeansList() }.getOrDefault(emptyList()) }
            beans = loaded
            applyFilter()
        }
    }

    private fun buildRoot(): LinearLayout {
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BG)
            }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(
                dp(16) + bars.left,
                dp(12) + bars.top,
                dp(16) + bars.right,
                dp(12) + maxOf(bars.bottom, ime.bottom),
            )
            insets
        }

        val header =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        val title =
            TextView(this).apply {
                setText(R.string.clipboard_search_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(TEXT)
                setTypeface(typeface, Typeface.BOLD)
            }
        val cancel =
            TextView(this).apply {
                setText(R.string.clipboard_search_cancel)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTextColor(TEXT)
                background = rounded(PANEL, 12, STROKE)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setOnClickListener { finish() }
            }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(
            cancel,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        root.addView(
            header,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            },
        )

        input =
            EditText(this).apply {
                hint = getString(R.string.clipboard_search_hint)
                setHintTextColor(MUTED)
                setTextColor(TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                isSingleLine = true
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                // 可见密码框 → Rimi 切 .ascii 键盘并开 ascii_mode：字母直出，拼音搜索可用
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                background = rounded(PANEL, 12, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
        root.addView(
            input,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        status =
            TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(MUTED)
                setPadding(0, dp(8), 0, dp(4))
            }
        root.addView(status)

        rows =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
        val scroll =
            ScrollView(this).apply {
                addView(
                    rows,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun applyFilter() {
        val query = input.text?.toString().orEmpty()
        val filtered = ClipboardSearch.filter(beans, query) { ch -> ChinesePinyinHelper.pinyinOf(ch) }
        render(filtered)
    }

    private fun render(list: List<DatabaseBean>) {
        rows.removeAllViews()
        status.text =
            when {
                beans.isEmpty() -> getString(R.string.clipboard_search_no_history)
                list.isEmpty() -> getString(R.string.clipboard_search_empty)
                else -> getString(R.string.clipboard_search_count, list.size)
            }
        list.forEach { rows.addView(makeRow(it)) }
    }

    private fun makeRow(bean: DatabaseBean): TextView {
        val content = bean.text.orEmpty()
        val display = (if (bean.pinned) "📌 " else "") + content.trim()
        return TextView(this).apply {
            text = display
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(TEXT)
            background = rounded(PANEL, 12, STROKE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
            setOnClickListener {
                ClipboardSearchBridge.setPending(content)
                finish()
            }
            layoutParams =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
