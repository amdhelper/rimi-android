/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.bar.ui

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * 工具栏按钮宽度回归锁（2026-12-10 真机事故）：
 * 固定方形宽(=scaledCandidateBarHeight)在 3.5×/4× 时三按钮总宽超屏宽，
 * endOfParent 的收键盘按钮叠在倍数标签中心上吞掉点击（表现为「倍数调不动」，
 * scale_debug.log 实锤点标签中心 = hideKeyboardButton clicked）。
 * 宽度必须 wrapContent、高度保留方形倍数；状态切换也不许把 leftMost 改回固定宽。
 *
 * 2026-12-13 爸爸令：三点与倍数之间新增「中/英」直接切换按钮，
 * 三按钮变四按钮，同一套 wrapContent 铁律继续适用。
 */
class AlwaysUiOverlapTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File =
            listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        Given("AlwaysUi 工具栏布局") {
            val src = source("src/main/java/com/osfans/trime/ime/bar/ui/AlwaysUi.kt").readText()
            Then("四个按钮宽度 wrapContent（防高倍数重叠吞点击）") {
                src shouldContain "lParams(wrapContent, leftHeight)"
                src shouldContain "lParams(wrapContent, scaleHeight)"
                src shouldContain "lParams(wrapContent, rightHeight)"
            }
            Then("状态切换保持 leftMost wrapContent") {
                src shouldContain "width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT"
            }
            Then("倍数按钮点击/长按有文件取证日志") {
                src shouldContain "scaleButton CLICK"
                src shouldContain "scaleButton LONGCLICK"
            }
        }

        Given("中英文直接切换按钮（三点与倍数之间）") {
            val src = source("src/main/java/com/osfans/trime/ime/bar/ui/AlwaysUi.kt").readText()
            Then("按钮存在且排在三点之后、倍数之前") {
                src shouldContain "asciiModeButton"
                src shouldContain "after(leftMostButton)"
                src shouldContain "after(asciiModeButton)"
            }
            Then("两种标签：中文态「中」/英文态「英」") {
                src shouldContain "ASCII_LABEL_CN"
                src shouldContain "ASCII_LABEL_EN"
                src shouldContain "const val ASCII_LABEL_CN = \"中\""
                src shouldContain "const val ASCII_LABEL_EN = \"英\""
            }
            Then("标签由引擎真实值回写，不在点击时自翻转") {
                src shouldContain "fun updateAsciiMode(enabled: Boolean)"
                src shouldContain "onAsciiToggle?.invoke()"
            }
        }

        Given("InputBarDelegate 中英文切换接线") {
            val src = source("src/main/java/com/osfans/trime/ime/bar/InputBarDelegate.kt").readText()
            Then("点击回调翻转 ascii_mode 并按 Shift 语义清组合") {
                src shouldContain "onAsciiToggle = { toggleAsciiMode() }"
                src shouldContain "api.setRuntimeOption(\"ascii_mode\", !asciiEnabled)"
                src shouldContain "api.clearComposition()"
            }
            Then("引擎 option 变更即回写「中/英」标签") {
                src shouldContain "if (value.option == \"ascii_mode\") alwaysUi.updateAsciiMode(value.value)"
                src shouldContain "syncAsciiModeButton()"
            }
        }
    })
