/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * 「中/英」按钮必须整台换键盘的回归锁（2026-12-13 真机事故）：
 *
 * 爸爸反馈：九宫格（t9 方案）下点工具栏「中/英」，按钮变成「英」，
 * 但屏幕上的键盘只剩 2/4/5 等数字键——是一台数字键盘，不是英文输入键盘。
 * 根因：0.1.25 只翻 ascii_mode；九宫格的西文态标签本来就是数字
 * （preset_keys 的 states + toggle: ascii_mode），光翻开关当然出数字。
 *
 * 修法：方案默认键盘声明 ascii_keyboard（t9 → en），ascii_mode 变化时由
 * KeyboardWindow.followAsciiKeyboard 换成英文键盘 / 换回方案默认键盘。
 */
class AsciiKeyboardSwitchTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File =
            listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        Given("KeyboardWindow 的西文键盘跟随") {
            val src = source("src/main/java/com/osfans/trime/ime/keyboard/KeyboardWindow.kt").readText()

            Then("ascii_mode 双向都触发布局跟随（不是只在回中文时动）") {
                src shouldContain "option == \"ascii_mode\" -> {"
                src shouldContain "followAsciiKeyboard(value.value)"
            }

            Then("跟随逻辑读方案默认键盘声明的 ascii_keyboard 并整台切换") {
                src shouldContain "private fun followAsciiKeyboard(ascii: Boolean)"
                src shouldContain ".asciiKeyboard.orEmpty()"
                src shouldContain "val want = if (ascii) asciiId else defaultId"
                src shouldContain "if (currentKeyboardId != want) switchKeyboard(want)"
            }

            Then("只在默认键盘或其英文键盘时动作，不打断符号/数字等临时键盘") {
                src shouldContain
                    "if (currentKeyboardId != defaultId && currentKeyboardId != asciiId) return"
            }
        }

        Given("trime.yaml 的九宫格英文键盘声明") {
            val yaml = source("src/main/assets/shared/trime.yaml").readText()

            Then("九宫格声明 ascii_keyboard: en") {
                yaml shouldContain "ascii_keyboard: en"
            }

            Then("en 键盘是 qwerty 的强制西文版") {
                yaml shouldContain "__include: /preset_keyboards/qwerty"
                val enBlock =
                    yaml.substringAfter("\n  en:\n").substringBefore("\n  # 九宫格（T9）")
                enBlock shouldContain "ascii_mode: 1"
                enBlock shouldContain "reset_ascii_mode: true"
                enBlock.contains("keys:") shouldBe false
            }
        }
    })
