/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import com.yuyan.imemodule.handwriting.internal.RecInput
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 拍照识字：把版面分析得到的行块渲染成 PP-OCRv5 单行识别模型（rec.nb）的输入。
 *
 * 输入格式与手写一致（ImagePreprocessor.bitmapToRecInput 同款）：
 * NCHW 1×3×48×W，灰度为 [-1,1]（-1=黑字，+1=白底），多宽不超过 320。
 * 这里从二值墨迹掩码双线性采样渲染（白底黑字），比直接用照片灰度更抗
 * 复杂背景/阴影；纯算术不碰 Android API，JVM 可测。
 */
object PhotoOcrPreprocessor {
    const val TARGET_HEIGHT = 48
    const val MAX_WIDTH = 320
    private const val VERTICAL_MARGIN = 2
    private const val HORIZONTAL_MARGIN = 2
    private const val MIN_CANVAS_WIDTH = 8

    /**
     * 渲染一个行块 → RecInput。
     * 高度缩放到 48 以内、宽度不超过 320（保持长宽比，居中白边）。
     */
    fun renderChunk(
        mask: PhotoOcrLayout.InkMask,
        box: OcrBox,
        targetHeight: Int = TARGET_HEIGHT,
        maxWidth: Int = MAX_WIDTH,
    ): RecInput? {
        if (box.width <= 0 || box.height <= 0) return null
        val availH = targetHeight - 2 * VERTICAL_MARGIN
        val availW = maxWidth - 2 * HORIZONTAL_MARGIN
        if (availH <= 0 || availW <= 0) return null

        var scale = availH.toFloat() / box.height
        if (box.width * scale > availW) scale = availW.toFloat() / box.width
        val outW = (box.width * scale).roundToInt().coerceIn(1, availW)
        val outH = (box.height * scale).roundToInt().coerceIn(1, availH)
        val canvasW = max(MIN_CANVAS_WIDTH, outW + 2 * HORIZONTAL_MARGIN)
        val left = (canvasW - outW) / 2
        val top = (targetHeight - outH) / 2

        val canvasH = targetHeight
        val channelSize = canvasH * canvasW
        val data = FloatArray(3 * channelSize) { 1f }

        for (dy in 0 until outH) {
            val sy = box.top + (dy + 0.5f) * box.height / outH - 0.5f
            val rowBase = (top + dy) * canvasW
            for (dx in 0 until outW) {
                val sx = box.left + (dx + 0.5f) * box.width / outW - 0.5f
                val inkness = sampleInk(mask, sx, sy)
                val value = 1f - 2f * inkness
                val idx = rowBase + left + dx
                data[idx] = value
                data[channelSize + idx] = value
                data[2 * channelSize + idx] = value
            }
        }
        return RecInput(data, canvasW, canvasH)
    }

    /** 二值掩码双线性采样：墨迹=1、背景=0（越界按最近边缘）。 */
    private fun sampleInk(
        mask: PhotoOcrLayout.InkMask,
        x: Float,
        y: Float,
    ): Float {
        val w = mask.width
        val h = mask.height
        val ink = mask.ink
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val x1 = x0 + 1
        val y1 = y0 + 1

        fun at(px: Int, py: Int): Float {
            val cx = px.coerceIn(0, w - 1)
            val cy = py.coerceIn(0, h - 1)
            return if (ink[cy * w + cx]) 1f else 0f
        }

        val top = at(x0, y0) * (1 - fx) + at(x1, y0) * fx
        val bottom = at(x0, y1) * (1 - fx) + at(x1, y1) * fx
        return top * (1 - fy) + bottom * fy
    }
}
