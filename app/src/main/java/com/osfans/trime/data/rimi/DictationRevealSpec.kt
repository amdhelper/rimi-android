/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

/**
 * 井同款听写显现+飞入动画规格（2026-12-11 爸爸令）。
 *
 * 与井 [DictationRevealPanel]（apps/wumi/frontend/lib/widgets/chat/dictation_reveal_panel.dart）
 * 逐式一致：
 *  1. 逐字显现：14ms/字，280–650ms 封顶；
 *  2. 显现结束 → 提交文本（乐观落位）→ 两段飞入 560ms：
 *     0–46% 升到顶点并略缩小（1→0.88），46–100% 落向终点缩到 0.82，
 *     第二段末 22% 淡出。
 *
 * 纯逻辑（无 Android 依赖），主机单测可跑。色值事实源 = apps/rimi/design/tokens.json
 * 的 dictation* 族（井面板同款绿）。
 */
object DictationRevealSpec {
    const val FLY_MS = 560L
    const val FLY_SPLIT = 0.46f
    const val REVEAL_MS_PER_CHAR = 14
    const val REVEAL_MIN_MS = 280
    const val REVEAL_MAX_MS = 650
    const val APEX_SCALE = 0.88f
    const val FINAL_SCALE = 0.82f

    /** 逐字显现时长（井 revealDurationFor 同式）。 */
    fun revealDurationMs(charCount: Int): Long =
        (charCount * REVEAL_MS_PER_CHAR).coerceIn(REVEAL_MIN_MS, REVEAL_MAX_MS).toLong()

    /** Flutter Curves.easeInOut = cubic in-out。 */
    fun easeInOut(p: Float): Float =
        if (p < 0.5f) {
            4f * p * p * p
        } else {
            1f - Math.pow((-2f * p + 2f).toDouble(), 3.0).toFloat() / 2f
        }

    data class FlyState(val dy: Float, val scale: Float, val alpha: Float)

    /**
     * 两段飞入轨迹。t∈[0,1]；apexDy/finalDy 为像素位移（负=向上）。
     * 与井 build() 的 flyT 分支逐式一致。
     */
    fun flyState(t: Float, apexDy: Float, finalDy: Float): FlyState {
        val tt = t.coerceIn(0f, 1f)
        if (tt <= 0f) return FlyState(0f, 1f, 1f)
        if (tt < FLY_SPLIT) {
            val p = easeInOut(tt / FLY_SPLIT)
            return FlyState(apexDy * p, 1f - (1f - APEX_SCALE) * p, 1f)
        }
        val p = easeInOut((tt - FLY_SPLIT) / (1f - FLY_SPLIT))
        val dy = apexDy + (finalDy - apexDy) * p
        val scale = APEX_SCALE + (FINAL_SCALE - APEX_SCALE) * p
        val alpha = if (p < 0.78f) 1f else (1f - (p - 0.78f) / 0.22f).coerceAtLeast(0f)
        return FlyState(dy, scale, alpha)
    }

    /** 显现进度 t → 已显示字数（ceil，与井一致）。 */
    fun shownChars(total: Int, t: Float): Int =
        if (t >= 1f) total else Math.ceil(total * t.toDouble()).toInt().coerceIn(0, total)

    /**
     * IME 窗口内飞入轨迹：面板贴键盘区底部，向上飞向应用输入框方向。
     * headroom = 面板顶部到窗口顶部的可用距离（px）。
     * 顶点 = min(110dp, 60% headroom)；终点 = headroom（尽量贴近窗口顶）。
     * headroom ≤ 0 时返回 null（无飞行空间 → 直接提交，零回归）。
     */
    fun imeTrajectory(headroomPx: Float, dp110Px: Float): Pair<Float, Float>? {
        if (headroomPx <= 0f) return null
        val apex = -minOf(dp110Px, headroomPx * 0.6f)
        val final = -maxOf(headroomPx, -apex)
        return Pair(apex, final)
    }
}
