/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * 悬浮字幕纯逻辑（P2-6 通话/任意界面悬浮字幕，2026-12-26）：
 * 行格式（🔔 人名 + 声纹前缀）、滚动窗口、窗口位置夹取、Android 12 trusted-overlay 透明度上限。
 */
class CaptionOverlayModelTest :
    BehaviorSpec({
        Given("行格式") {
            Then("无声纹无报警 = 原文；报警加 🔔；带声纹前缀") {
                CaptionOverlayModel.formatLine("你好") shouldBe "你好"
                CaptionOverlayModel.formatLine("你好", alert = true) shouldBe "🔔 你好"
                CaptionOverlayModel.formatLine("你好", "说话人2：", true) shouldBe "🔔 说话人2：你好"
                CaptionOverlayModel.formatLine("hello", "Speaker 1: ", false) shouldBe "Speaker 1: hello"
            }
        }
        Given("滚动窗口") {
            Then("appendLine 最多保留 MAX_STORED_LINES 行（丢最旧）") {
                val lines = mutableListOf<String>()
                repeat(50) { CaptionOverlayModel.appendLine(lines, "L$it") }
                lines.size shouldBe CaptionOverlayModel.MAX_STORED_LINES
                lines.first() shouldBe "L10"
                lines.last() shouldBe "L49"
            }
            Then("appendLine max<=0 不追加不崩") {
                val lines = mutableListOf<String>()
                CaptionOverlayModel.appendLine(lines, "x", max = 0)
                lines.size shouldBe 0
            }
            Then("tailForDisplay 只取最后 MAX_LINES 行，不足则全给") {
                CaptionOverlayModel.tailForDisplay(listOf("a", "b")) shouldContainExactly listOf("a", "b")
                CaptionOverlayModel.tailForDisplay(listOf("1", "2", "3", "4", "5", "6")) shouldContainExactly
                    listOf("3", "4", "5", "6")
                CaptionOverlayModel.tailForDisplay(emptyList()) shouldBe emptyList()
                CaptionOverlayModel.tailForDisplay(listOf("a"), max = 0) shouldBe emptyList()
            }
        }
        Given("窗口位置夹取") {
            Then("屏幕内原样；越界夹回；窗口比屏幕大贴 0") {
                CaptionOverlayModel.clampPosition(100, 200, 400, 300, 1080, 2400).toList() shouldBe
                    listOf(100, 200)
                CaptionOverlayModel.clampPosition(-50, -10, 400, 300, 1080, 2400).toList() shouldBe
                    listOf(0, 0)
                CaptionOverlayModel.clampPosition(900, 2300, 400, 300, 1080, 2400).toList() shouldBe
                    listOf(680, 2100)
                CaptionOverlayModel.clampPosition(10, 10, 2000, 3000, 1080, 2400).toList() shouldBe
                    listOf(0, 0)
            }
        }
        Given("Android 12 trusted overlay") {
            Then("背景不透明度 ≤ 0.8（否则遮罩区域会拦截底层应用触摸）") {
                (CaptionOverlayModel.OVERLAY_ALPHA <= 0.8f) shouldBe true
                (CaptionOverlayModel.OVERLAY_ALPHA >= 0.5f) shouldBe true
            }
        }
    })
