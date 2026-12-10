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
 */
class AlwaysUiOverlapTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File =
            listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        Given("AlwaysUi 工具栏布局") {
            val src = source("src/main/java/com/osfans/trime/ime/bar/ui/AlwaysUi.kt").readText()
            Then("三个按钮宽度 wrapContent（防高倍数重叠吞点击）") {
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
    })