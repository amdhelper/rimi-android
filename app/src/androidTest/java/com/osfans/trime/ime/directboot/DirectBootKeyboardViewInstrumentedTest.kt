/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.directboot

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机/模拟器级验收（P1-5 收尾：重启未解锁的简化密码键盘）。
 *
 * 直接实例化 [DirectBootKeyboardView]（不启动 IME 服务、不需要真的处于直启态），
 * 在真实 Android 运行时里验证：5 行布局能量出高度、按键点击回调 / 一次性 Shift /
 * Caps Lock 的双击语义 / 符号页切换 / 退格 / 回车都能走通。
 */
@RunWith(AndroidJUnit4::class)
class DirectBootKeyboardViewInstrumentedTest {
    private fun rows(view: DirectBootKeyboardView): List<LinearLayout> =
        (0 until view.childCount).map { view.getChildAt(it) as LinearLayout }

    private fun labels(view: DirectBootKeyboardView): List<String> =
        rows(view).flatMap { row ->
            (0 until row.childCount).map { (row.getChildAt(it) as TextView).text.toString() }
        }

    private fun clickLabel(
        view: DirectBootKeyboardView,
        label: String,
    ) {
        rows(view).forEach { row ->
            (0 until row.childCount).forEach { index ->
                val key = row.getChildAt(index) as TextView
                if (key.text.toString() == label) {
                    key.performClick()
                    return
                }
            }
        }
        throw AssertionError("找不到按键：$label")
    }

    @Test
    fun simplifiedKeyboardTypesAndSwitchesPages() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext

        val texts = mutableListOf<String>()
        var backspaces = 0
        var enters = 0
        var rowCount = 0
        var rowCountOnSymbols = 0
        var measuredWidth = 0
        var measuredHeight = 0
        var lettersRestored = false
        var hasCapsLockLabel = false

        instr.runOnMainSync {
            val view = DirectBootKeyboardView(ctx)
            view.listener =
                object : DirectBootKeyboardView.Listener {
                    override fun onText(text: String) {
                        texts.add(text)
                    }

                    override fun onBackspace() {
                        backspaces++
                    }

                    override fun onEnter() {
                        enters++
                    }
                }

            view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST),
            )
            measuredWidth = view.measuredWidth
            measuredHeight = view.measuredHeight
            rowCount = view.childCount

            // 默认小写：a → "a"
            clickLabel(view, "a")
            // 单击 Shift → 一次性大写：A → "A"，随后自动复位
            clickLabel(view, "⇧")
            clickLabel(view, "A")
            clickLabel(view, "a")
            // 双击 Shift → Caps Lock（Shift 标签变 ⇪）
            clickLabel(view, "⇧")
            clickLabel(view, "⇧")
            hasCapsLockLabel = labels(view).contains("⇪")
            clickLabel(view, "A")
            // 再点一次关闭 Caps Lock
            clickLabel(view, "⇪")
            // 符号页
            clickLabel(view, "符")
            rowCountOnSymbols = view.childCount
            clickLabel(view, "!")
            clickLabel(view, "@")
            clickLabel(view, "⌫")
            clickLabel(view, "回车")
            // 回到字母页
            clickLabel(view, "abc")
            lettersRestored = labels(view).contains("q") && labels(view).contains("空格")
        }

        assertTrue("键盘没量出高度：${measuredWidth}x$measuredHeight", measuredWidth > 0 && measuredHeight > 0)
        assertEquals("默认 5 行（数字/三行字母/底排）", 5, rowCount)
        assertEquals("符号页仍是 5 行（高度不跳）", 5, rowCountOnSymbols)
        assertEquals("小写 + 一次性大写复位 + 大写锁定 + 符号页文本", listOf("a", "A", "a", "A", "!", "@"), texts)
        assertTrue("双击 Shift 应显示 Caps Lock 标签 ⇪", hasCapsLockLabel)
        assertEquals("退格回调一次", 1, backspaces)
        assertEquals("回车回调一次", 1, enters)
        assertTrue("符号页「abc」应回到字母页", lettersRestored)
    }
}
