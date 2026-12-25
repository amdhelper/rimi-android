/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.directboot

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 直启（开机未解锁）简化密码键盘视图（CyIME 对标 P1-5 收尾）。
 *
 * 纯代码构建，不读主题 yaml、不碰 RIME / 外部存储 / 用户偏好——直启阶段这些要么读不到，
 * 要么会触发把词库部署到设备加密分区的无用工作。所有按键直接把文本 / 删除 / 回车交给
 * [TrimeInputMethodService] 的输入连接。
 *
 * 布局与状态在 [DirectBootKeyboardState]（纯 Kotlin，JVM 单测覆盖）；这里只负责把
 * 数据画成按钮并回调 [Listener]。
 */
class DirectBootKeyboardView(context: Context) : LinearLayout(context) {
    interface Listener {
        fun onText(text: String)

        fun onBackspace()

        fun onEnter()
    }

    var listener: Listener? = null

    private val state = DirectBootKeyboardState()
    private val handler = Handler(Looper.getMainLooper())

    private val repeatBackspace =
        object : Runnable {
            override fun run() {
                listener?.onBackspace()
                handler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }

    private val pad = dp(4)
    private val rowHeight = dp(54)
    private val rowGap = dp(5)
    private val keyGap = dp(4)

    init {
        orientation = VERTICAL
        setBackgroundColor(COLOR_BACKGROUND)
        setPadding(pad, pad, pad, pad)
        rebuild()
    }

    /** 每次开始输入新字段时复位 Shift / 符号页并重绘。 */
    fun startInput() {
        handler.removeCallbacks(repeatBackspace)
        state.startInput()
        rebuild()
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics,
    ).toInt()

    private fun rebuild() {
        removeAllViews()
        state.rows().forEach { row ->
            addView(buildRow(row))
        }
    }

    private fun buildRow(keys: List<DirectBootKey>): LinearLayout {
        val row =
            LinearLayout(context).apply {
                orientation = HORIZONTAL
                layoutParams =
                    LayoutParams(LayoutParams.MATCH_PARENT, rowHeight).apply {
                        bottomMargin = rowGap
                    }
            }
        keys.forEachIndexed { index, key ->
            val lp =
                LayoutParams(0, LayoutParams.MATCH_PARENT, key.weight).apply {
                    marginStart = if (index == 0) 0 else keyGap
                }
            row.addView(buildKey(key), lp)
        }
        return row
    }

    private fun buildKey(key: DirectBootKey): TextView {
        val accent = key.action == DirectBootKeyAction.SHIFT && state.upper
        val actionKey = key.action != DirectBootKeyAction.TEXT
        val background =
            GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(
                    if (accent) {
                        COLOR_ACCENT
                    } else if (actionKey) {
                        COLOR_ACTION_KEY
                    } else {
                        COLOR_KEY
                    },
                )
            }
        return TextView(context).apply {
            text = key.label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (key.label.length > 1) 18f else 22f)
            setTextColor(if (accent) COLOR_ON_ACCENT else COLOR_TEXT)
            setBackground(background)
            contentDescription = contentDescriptionFor(key)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                press(key)
            }
            if (key.action == DirectBootKeyAction.BACKSPACE) {
                // 长按连删：长按会吃掉 click，所以长按回调里立刻先删一次再周期重复。
                setOnLongClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    handler.removeCallbacks(repeatBackspace)
                    repeatBackspace.run()
                    true
                }
                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                        handler.removeCallbacks(repeatBackspace)
                    }
                    false
                }
            }
        }
    }

    private fun contentDescriptionFor(key: DirectBootKey): String = when (key.action) {
        DirectBootKeyAction.SHIFT ->
            when {
                state.capsLock -> "大写锁定：开"
                state.shifted -> "大写：开"
                else -> "大写：关"
            }

        DirectBootKeyAction.BACKSPACE -> "删除"

        DirectBootKeyAction.ENTER -> "回车"

        DirectBootKeyAction.TOGGLE_SYMBOLS -> if (state.symbols) "返回字母键盘" else "符号键盘"

        DirectBootKeyAction.TEXT -> key.label
    }

    private fun press(key: DirectBootKey) {
        when (key.action) {
            DirectBootKeyAction.TEXT -> {
                val output = key.output ?: return
                val wasShifted = state.shifted
                listener?.onText(output)
                state.onTextCommitted(output)
                // 一次性 Shift 用完：只有真正从大写回到小写时才需要重绘。
                if (wasShifted && !state.upper) rebuild()
            }

            DirectBootKeyAction.SHIFT -> {
                state.toggleShift()
                rebuild()
            }

            DirectBootKeyAction.BACKSPACE -> listener?.onBackspace()

            DirectBootKeyAction.ENTER -> listener?.onEnter()

            DirectBootKeyAction.TOGGLE_SYMBOLS -> {
                state.toggleSymbols()
                rebuild()
            }
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(repeatBackspace)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val REPEAT_INTERVAL_MS = 70L

        /** 与 trime.yaml 默认深色方案（Catppuccin Mocha）同色板，直启阶段读不到主题时也保持一致。 */
        private const val COLOR_BACKGROUND = 0xFF181825.toInt()
        private const val COLOR_KEY = 0xFF313244.toInt()
        private const val COLOR_ACTION_KEY = 0xFF45475A.toInt()
        private const val COLOR_TEXT = 0xFFCDD6F4.toInt()
        private const val COLOR_ACCENT = 0xFF89B4FA.toInt()
        private const val COLOR_ON_ACCENT = 0xFF1E1E2E.toInt()
    }
}
