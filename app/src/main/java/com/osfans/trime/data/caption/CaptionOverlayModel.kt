/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

/**
 * 悬浮字幕纯逻辑（P2-6 通话/任意界面悬浮字幕，2026-12-26）。
 *
 * 不依赖 Android，JVM 可单测：行文本格式（与 [com.osfans.trime.ui.caption.LiveCaptionsActivity] 同规则：
 * 人名命中 🔔 前缀 + 声纹「说话人N：」前缀）、只保留最近几行、拖动窗口位置夹进屏幕。
 */
object CaptionOverlayModel {
    /** 悬浮窗同时显示的行数（只显示最近几句，避免挡住整屏）。 */
    const val MAX_LINES = 4

    /** 内存里保留的历史行数。 */
    const val MAX_STORED_LINES = 40

    /**
     * 悬浮窗背景不透明度上限：Android 12+ 只对 opacity ≤ 0.8 的 overlay 放行底层触摸
     * （不透明遮罩区域会拦截下方应用的触摸），所以背景 alpha 取 0.72。
     */
    const val OVERLAY_ALPHA = 0.72f

    fun formatLine(
        text: String,
        speakerLabel: String = "",
        alert: Boolean = false,
    ): String {
        val prefix = if (alert) "🔔 " else ""
        return "$prefix$speakerLabel$text"
    }

    /** 追加一行并裁剪到最多 [max] 行（旧的在前，超出的从头部丢弃）。 */
    fun appendLine(
        lines: MutableList<String>,
        line: String,
        max: Int = MAX_STORED_LINES,
    ) {
        if (max <= 0) return
        lines.add(line)
        while (lines.size > max) lines.removeAt(0)
    }

    /** 悬浮窗当前要显示的最后 [max] 行。 */
    fun tailForDisplay(
        lines: List<String>,
        max: Int = MAX_LINES,
    ): List<String> {
        if (max <= 0 || lines.isEmpty()) return emptyList()
        return if (lines.size <= max) lines.toList() else lines.subList(lines.size - max, lines.size).toList()
    }

    /**
     * 拖动时把窗口夹进屏幕：(x, y) 是左上角，窗口宽高 [winW]x[winH]。
     * 窗口比屏幕大时贴 0（不出现负坐标）。
     */
    fun clampPosition(
        x: Int,
        y: Int,
        winW: Int,
        winH: Int,
        screenW: Int,
        screenH: Int,
    ): IntArray {
        val maxX = (screenW - winW).coerceAtLeast(0)
        val maxY = (screenH - winH).coerceAtLeast(0)
        return intArrayOf(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }
}
