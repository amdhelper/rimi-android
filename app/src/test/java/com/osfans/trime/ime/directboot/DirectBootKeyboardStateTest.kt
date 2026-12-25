/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.directboot

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import kotlin.math.abs

/**
 * 直启简化密码键盘（P1-5 收尾）布局 / 状态机单测。
 *
 * 纯 JVM：DirectBootKeyboardState 不碰 Android，验证 5 行布局、Shift 一次性/Caps Lock、
 * 符号页、数字行、`@` `.` 快捷键与回车/删除动作齐全。
 */
class DirectBootKeyboardStateTest :
    BehaviorSpec({
        Given("默认字母页") {
            val rows = DirectBootKeyboardState().rows()

            Then("5 行，顶行固定数字 1..9 0") {
                rows.size shouldBe 5
                rows[0].map { it.label } shouldBe listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                rows[0].all { it.action == DirectBootKeyAction.TEXT && it.output == it.label } shouldBe true
            }

            Then("QWERTY 三行字母全小写、键数正确") {
                rows[1].map { it.label } shouldBe "qwertyuiop".map { it.toString() }
                rows[2].map { it.label } shouldBe "asdfghjkl".map { it.toString() }
                rows[3].filter { it.action == DirectBootKeyAction.TEXT }.map { it.label } shouldBe
                    "zxcvbnm".map { it.toString() }
                rows[1].all { it.output == it.label } shouldBe true
            }

            Then("第 4 行含 Shift 与删除，底排含 符 / @ / . / 空格 / 回车") {
                rows[3].any { it.action == DirectBootKeyAction.SHIFT && it.label == "⇧" } shouldBe true
                rows[3].any { it.action == DirectBootKeyAction.BACKSPACE } shouldBe true
                val bottom = rows[4]
                bottom.any { it.action == DirectBootKeyAction.TOGGLE_SYMBOLS && it.label == "符" } shouldBe true
                bottom.any { it.output == "@" } shouldBe true
                bottom.any { it.output == "." } shouldBe true
                bottom.any { it.action == DirectBootKeyAction.TEXT && it.output == " " } shouldBe true
                bottom.any { it.action == DirectBootKeyAction.ENTER } shouldBe true
            }

            Then("第 3 行与底排权重合计 10（与数字行/字母行等宽对齐）") {
                listOf(rows[0], rows[3], rows[4]).forEach { row ->
                    (abs(row.sumOf { it.weight.toDouble() } - 10.0) < 0.01) shouldBe true
                }
            }
        }

        Given("Shift 状态机") {
            Then("单击一次性大写，输入一个字母后自动复位") {
                val s = DirectBootKeyboardState()
                s.toggleShift()
                s.shifted shouldBe true
                s.capsLock shouldBe false
                s.upper shouldBe true
                s.rows()[1][0].label shouldBe "Q"
                s.rows()[1][0].output shouldBe "Q"

                s.onTextCommitted("Q")
                s.shifted shouldBe false
                s.rows()[1][0].output shouldBe "q"
            }

            Then("连点两次进入 Caps Lock，输入字母后保持；再点一次全关") {
                val s = DirectBootKeyboardState()
                s.toggleShift()
                s.toggleShift()
                s.capsLock shouldBe true
                s.shifted shouldBe false
                s.rows()[1][0].label shouldBe "Q"
                s.rows()[3][0].label shouldBe "⇪"

                s.onTextCommitted("A")
                s.capsLock shouldBe true
                s.rows()[1][0].output shouldBe "Q"

                s.toggleShift()
                s.capsLock shouldBe false
                s.upper shouldBe false
                s.rows()[1][0].output shouldBe "q"
                s.rows()[3][0].label shouldBe "⇧"
            }

            Then("非字母输入（数字/@/符号）不会复位一次性 Shift") {
                val s = DirectBootKeyboardState()
                s.toggleShift()
                s.onTextCommitted("1")
                s.shifted shouldBe true
                s.onTextCommitted("@")
                s.shifted shouldBe true
            }
        }

        Given("符号页") {
            val s = DirectBootKeyboardState()

            Then("切换后仍是 5 行且顶行固定数字（高度不跳）") {
                s.toggleSymbols()
                s.symbols shouldBe true
                val rows = s.rows()
                rows.size shouldBe 5
                rows[0].map { it.label } shouldBe listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
            }

            Then("含密码常用符号，且所有 TEXT 键都有输出") {
                val keys = s.rows().flatten()
                listOf("@", "#", "\$", "%", "&", "*", "-", "_", "+", "=").forEach { sym ->
                    keys.any { it.action == DirectBootKeyAction.TEXT && it.output == sym } shouldBe true
                }
                listOf("!", "?", "/", "\\", ":", ";", "'", "\"", "(", ")").forEach { sym ->
                    keys.any { it.action == DirectBootKeyAction.TEXT && it.output == sym } shouldBe true
                }
                keys.filter { it.action == DirectBootKeyAction.TEXT }.forEach { (it.output != null) shouldBe true }
            }

            Then("删除 / 回车 / 空格 / 返回字母键都在") {
                val keys = s.rows().flatten()
                keys.any { it.action == DirectBootKeyAction.BACKSPACE } shouldBe true
                keys.any { it.action == DirectBootKeyAction.ENTER } shouldBe true
                keys.any { it.action == DirectBootKeyAction.TEXT && it.output == " " } shouldBe true
                keys.any { it.action == DirectBootKeyAction.TOGGLE_SYMBOLS && it.label == "abc" } shouldBe true
            }

            Then("再切一次回到字母页，且切换符号页会清掉一次性 Shift") {
                s.toggleSymbols()
                s.symbols shouldBe false
                s.rows()[1].map { it.label } shouldBe "qwertyuiop".map { it.toString() }

                s.toggleShift()
                s.shifted shouldBe true
                s.toggleSymbols()
                s.shifted shouldBe false
            }
        }

        Given("startInput") {
            Then("复位 Shift / Caps Lock / 符号页") {
                val s = DirectBootKeyboardState()
                s.toggleSymbols()
                s.toggleShift()
                s.toggleShift()
                s.capsLock shouldBe true
                s.symbols shouldBe true

                s.startInput()
                s.symbols shouldBe false
                s.shifted shouldBe false
                s.capsLock shouldBe false
                s.upper shouldBe false
            }
        }
    })
