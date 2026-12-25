/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.directboot

/** 直启简化密码键盘的按键动作。 */
enum class DirectBootKeyAction {
    /** 直接把 [DirectBootKey.output] 提交给输入连接。 */
    TEXT,

    /** 切换大小写：单击一次性 Shift，连点两次 Caps Lock。 */
    SHIFT,

    /** 删除光标前一个字符（长按连删）。 */
    BACKSPACE,

    /** 回车 / 编辑器动作。 */
    ENTER,

    /** 字母页 ↔ 符号页。 */
    TOGGLE_SYMBOLS,
}

/** 直启简化键盘的一个按键（布局与行为都描述在数据里，方便 JVM 单测）。 */
data class DirectBootKey(
    val id: String,
    val label: String,
    val action: DirectBootKeyAction = DirectBootKeyAction.TEXT,
    val output: String? = null,
    val weight: Float = 1f,
) {
    companion object {
        fun text(
            id: String,
            output: String,
            label: String = output,
            weight: Float = 1f,
        ): DirectBootKey = DirectBootKey(
            id = id,
            label = label,
            action = DirectBootKeyAction.TEXT,
            output = output,
            weight = weight,
        )

        fun action(
            id: String,
            label: String,
            action: DirectBootKeyAction,
            weight: Float = 1f,
        ): DirectBootKey = DirectBootKey(id = id, label = label, action = action, weight = weight)
    }
}

/**
 * 直启（开机未解锁）简化密码键盘的状态与布局模型（纯 Kotlin，无 Android 依赖）。
 *
 * 背景：IME 服务是 `directBootAware`，重启后未解锁阶段系统就会绑定它；此时 RIME 的
 * 用户数据在凭据加密存储（`/storage/emulated`）里读不到、主题也只能退到内置兜底，
 * 走正常键盘路径会出现「有键盘但打不出字」。这里给出一个不依赖 RIME / 主题 / 外部存储
 * 的最小键盘：数字行 + 26 字母 + 常用密码符号 + 大小写 / 删除 / 回车 / 空格 / `@` `.`。
 *
 * 状态机：一次性 Shift（输入一个字母后自动复位）、双击 Shift 进入 Caps Lock、
 * 符号页（与字母页同样是 5 行、顶行固定数字，键盘高度不跳）。
 */
class DirectBootKeyboardState {
    /** 一次性大写（输入一个字母后复位）。 */
    var shifted: Boolean = false
        private set

    /** 大写锁定（持续生效直到再点一次 Shift）。 */
    var capsLock: Boolean = false
        private set

    /** 是否处于符号页。 */
    var symbols: Boolean = false
        private set

    val upper: Boolean
        get() = capsLock || shifted

    /** 每次开始输入新字段时复位（Shift / 符号页不跨字段残留）。 */
    fun startInput() {
        shifted = false
        capsLock = false
        symbols = false
    }

    fun toggleSymbols() {
        symbols = !symbols
        shifted = false
    }

    /** 单击 → 一次性大写；再点 → Caps Lock；再点 → 全部关闭。 */
    fun toggleShift() {
        when {
            capsLock -> {
                capsLock = false
                shifted = false
            }

            shifted -> {
                shifted = false
                capsLock = true
            }

            else -> shifted = true
        }
    }

    /** 上屏后调用：一次性 Shift 用完即复位；Caps Lock 保持；非单字母不改变状态。 */
    fun onTextCommitted(text: String) {
        if (!capsLock && shifted && text.length == 1 && text[0].isLetter()) {
            shifted = false
        }
    }

    /** 当前页的按键行（字母页 5 行 / 符号页 5 行，行权重合计都是 10）。 */
    fun rows(): List<List<DirectBootKey>> = if (symbols) symbolRows() else letterRows()

    private fun digitRow(): List<DirectBootKey> = ('1'..'9').map { DirectBootKey.text(it.toString(), it.toString()) } +
        DirectBootKey.text("0", "0")

    private fun letterRows(): List<List<DirectBootKey>> {
        val up = upper
        fun letter(c: Char): DirectBootKey {
            val output = if (up) c.uppercaseChar().toString() else c.toString()
            return DirectBootKey.text(c.toString(), output)
        }

        return listOf(
            digitRow(),
            "qwertyuiop".map(::letter),
            "asdfghjkl".map(::letter),
            listOf(
                DirectBootKey.action(
                    id = "shift",
                    label = if (capsLock) "⇪" else "⇧",
                    action = DirectBootKeyAction.SHIFT,
                    weight = 1.5f,
                ),
            ) +
                "zxcvbnm".map(::letter) +
                listOf(
                    DirectBootKey.action(
                        id = "backspace",
                        label = "⌫",
                        action = DirectBootKeyAction.BACKSPACE,
                        weight = 1.5f,
                    ),
                ),
            listOf(
                DirectBootKey.action(
                    id = "symbols",
                    label = "符",
                    action = DirectBootKeyAction.TOGGLE_SYMBOLS,
                    weight = 1.5f,
                ),
                DirectBootKey.text("at", "@", weight = 1f),
                DirectBootKey.text("dot", ".", weight = 1f),
                DirectBootKey.text("space", " ", label = "空格", weight = 4.5f),
                DirectBootKey.action(
                    id = "enter",
                    label = "回车",
                    action = DirectBootKeyAction.ENTER,
                    weight = 2f,
                ),
            ),
        )
    }

    private fun symbolRows(): List<List<DirectBootKey>> {
        fun symbolsOf(prefix: String, chars: List<String>): List<DirectBootKey> = chars.mapIndexed { index, c -> DirectBootKey.text("$prefix$index", c) }

        return listOf(
            digitRow(),
            symbolsOf("sym2_", SYMBOL_ROW_2),
            symbolsOf("sym3_", SYMBOL_ROW_3),
            symbolsOf("sym4_", SYMBOL_ROW_4),
            listOf(
                DirectBootKey.action(
                    id = "letters",
                    label = "abc",
                    action = DirectBootKeyAction.TOGGLE_SYMBOLS,
                    weight = 2f,
                ),
                DirectBootKey.text("space", " ", label = "空格", weight = 4.5f),
                DirectBootKey.action(
                    id = "backspace",
                    label = "⌫",
                    action = DirectBootKeyAction.BACKSPACE,
                    weight = 1.5f,
                ),
                DirectBootKey.action(
                    id = "enter",
                    label = "回车",
                    action = DirectBootKeyAction.ENTER,
                    weight = 2f,
                ),
            ),
        )
    }

    companion object {
        /** 密码常用符号（不含字母数字，避免和顶行数字重复）。 */
        val SYMBOL_ROW_2 = listOf("@", "#", "$", "%", "&", "*", "-", "_", "+", "=")
        val SYMBOL_ROW_3 = listOf("!", "?", "/", "\\", ":", ";", "'", "\"", "(", ")")
        val SYMBOL_ROW_4 = listOf(".", ",", "[", "]", "{", "}", "<", ">", "~", "^")
    }
}
