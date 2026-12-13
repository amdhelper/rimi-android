/*
 * SPDX-FileCopyrightText: 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.candidates

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 候选栏字号退避梯子（视障放大体验）。
 *
 * 候选栏是单行 flexbox：候选总宽超过屏幕时，flexbox 默认 `flexShrink = 1` 会把每个候选
 * 等比例压窄，[CandidateItemUi] 里的 AutoScaleTextView 再按比例把文字缩掉——结果整排候选
 * （英文/密码这种长串最明显）一起塌成又小又暗的一行，放大倍数形同失效。
 *
 * 这里改成「按档位退避」：放得下就用当前倍数的原字号；放不下就整档降 [STEP]（5%），
 * 逐档试到放得下为止；最低不低于当前倍数的 50%，也绝不低于 1× 基础字号。
 * 于是每多打一个字母最多降一两档，字号是渐变退让而不是断崖式塌缩。
 */
object CandidateBarFit {
    /** 一档 = 当前倍数字号的 5%，大致等于一个多打字符带来的收缩量。 */
    const val STEP = 0.05f

    /** 候选条目的最小宽度（dp），与 [CompactCandidateViewAdapter] 里 key 的最小宽度同值。 */
    const val MIN_ITEM_WIDTH_DP = 40

    /** 测量时的安全余量：宁可多降一档，也不要让 flexbox 再压一次。 */
    const val SAFETY = 0.98f

    /**
     * 最低档：当前倍数的 50%，且不低于 1× 基础字号（[scale] 为当前候选倍数）。
     * 例：1× → 1.0（不缩），2× → 0.5，4× → 0.5（绝对值仍有 2×）。
     */
    fun minStep(scale: Float): Float {
        val floor = if (scale > 0f) 1f / scale else 1f
        return max(0.5f, floor).coerceAtMost(1f)
    }

    /**
     * 从 1.0（当前倍数原字号）逐档往下试，返回第一个满足 [fits] 的档位；
     * 全都放不下时返回 [minStep]。
     */
    fun fitStep(scale: Float, fits: (Float) -> Boolean): Float {
        val topSteps = (1f / STEP).roundToInt()
        val floorSteps = (minStep(scale) / STEP).roundToInt().coerceIn(0, topSteps)
        for (i in topSteps downTo floorSteps) {
            val step = quantize(i * STEP)
            if (fits(step)) return step
        }
        return quantize(floorSteps * STEP)
    }

    /** 档位取两位小数，避免 0.9500001 这类浮点尾巴让 UI 反复重建。 */
    fun quantize(step: Float): Float = (step * 100f).roundToInt() / 100f
}
