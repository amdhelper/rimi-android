/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.candidates

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

/**
 * 钉住候选栏字号退避规则：放得下就用倍数原字号，放不下整档退 5%，
 * 最低退到当前倍数的 50% 且不低于 1× 基础字号。
 *
 * 这里不碰 Android 视图，纯 JVM 可跑。
 */
class CandidateBarFitTest :
    BehaviorSpec({
        Given("minStep（最低档）") {
            Then("1× 不缩，2×/4× 最多退到当前倍数的一半") {
                CandidateBarFit.minStep(1f) shouldBe 1f
                CandidateBarFit.minStep(2f) shouldBe 0.5f
                CandidateBarFit.minStep(4f) shouldBe 0.5f
            }
            Then("非整档倍数也不低于 1× 基础字号") {
                // 1.5× 时 1× 基础字号 = 0.667 档，退避下限取它而不是 0.5
                CandidateBarFit.minStep(1.5f) shouldBe (1f / 1.5f)
            }
        }

        Given("fitStep（按可用宽度整档退避）") {
            Then("放得下就保持倍数原字号") {
                CandidateBarFit.fitStep(4f) { step -> step * 1000f <= 1000f } shouldBe 1f
            }
            Then("刚超一点点只退一档") {
                CandidateBarFit.fitStep(4f) { step -> step * 1000f <= 950f } shouldBe 0.95f
            }
            Then("长串按需要的比例逐档退") {
                CandidateBarFit.fitStep(4f) { step -> step * 1000f <= 870f } shouldBe 0.85f
                CandidateBarFit.fitStep(4f) { step -> step * 1000f <= 730f } shouldBe 0.70f
            }
            Then("怎么都放不下也只退到最低档，绝不无限缩小") {
                CandidateBarFit.fitStep(4f) { step -> step * 1000f <= 520f } shouldBe 0.5f
                CandidateBarFit.fitStep(4f) { step -> step * 1000f <= 10f } shouldBe 0.5f
            }
            Then("1× 时没有可退的档位") {
                CandidateBarFit.fitStep(1f) { step -> step * 1000f <= 10f } shouldBe 1f
            }
        }
    })
