/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

/**
 * 删除键横滑逐字删 / 右滑恢复的宿主抽象。
 *
 * 把 Android [android.view.inputmethod.InputConnection] 从状态机里剥离，
 * 便于纯 JVM 单测覆盖（见 SlideDeleteSessionTest）。
 */
interface SlideDeleteTarget {
    /** 读取光标前最多 [maxChars] 个 UTF-16 字符；没有则返回空串。 */
    fun textBeforeCursor(maxChars: Int): String

    /** 删除光标前 [charCount] 个 UTF-16 字符。 */
    fun deleteBeforeCursor(charCount: Int)

    /** 在光标处插入文本（右滑恢复）。 */
    fun insertAtCursor(text: String)
}

/**
 * 删除键横滑状态机（P2-7 键盘可调性）。
 *
 * - delta < 0：向左滑，逐字删除并压栈（支持一步多字，delta 的绝对值=步数）；
 * - delta > 0：向右滑，把本手势内刚删掉的字按原顺序补回；
 * - 删到文本开头即停（[step] 返回实际执行步数）；
 * - 抬起手指（[clear]）后清空恢复栈，避免跨手势误恢复。
 *
 * 按 code point 取字，代理对（emoji 等）不会被劈成半个字符。
 */
class SlideDeleteSession {
    private val deleted = ArrayDeque<String>()

    val deletedCount: Int
        get() = deleted.size

    fun clear() {
        deleted.clear()
    }

    fun step(delta: Int, target: SlideDeleteTarget): Int {
        if (delta < 0) {
            var done = 0
            repeat(-delta) {
                val before = target.textBeforeCursor(2)
                if (before.isEmpty()) return done
                val cp = before.codePointBefore(before.length)
                val unit = before.substring(before.length - Character.charCount(cp))
                target.deleteBeforeCursor(unit.length)
                deleted.addFirst(unit)
                done++
            }
            return done
        }
        if (delta > 0) {
            var done = 0
            repeat(delta) {
                val text = deleted.removeFirstOrNull() ?: return done
                target.insertAtCursor(text)
                done++
            }
            return done
        }
        return 0
    }
}
