/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import kotlin.math.max
import kotlin.math.min

/**
 * 拍照识字：纯 Kotlin 版面分析（不碰 Android API，JVM 可直接单测）。
 *
 * 为什么需要它：手写输入已经接入雨燕的 PP-OCRv5 **单行识别模型**（rec.nb），
 * 没有官方检测模型（det）。这里用经典图像处理做「行检测 + 行内切块」，
 * 把整张照片切成若干条 ~48px 高的单行图，直接喂给现有 rec.nb 推理，
 * 不新增模型、不联网、不加权限（P2-6 拍照识字）。
 *
 * 算法（对文档/屏幕/白纸黑字稳妥，复杂照片做尽力而为）：
 * 1. 灰度 + 积分图局部均值二值化（抗光照不均），极性由边框像素中位数判定
 *    （边框多数亮 = 深色字；多数暗 = 浅色字，如深色模式截图）；
 * 2. 去孤立噪点（8 邻域无墨迹即丢）；
 * 3. 行检测：逐行墨迹计数 → 连续行合并（小间隙合并）→ 过滤噪点行；
 * 4. 行内切块：列投影找字符间隙，按长宽比上限（rec 输入 48×320）切块。
 */
object PhotoOcrLayout {
    /** rec.nb 单行输入 48×320 → 最大长宽比 ≈ 6.67，留余量取 6.0。 */
    const val MAX_CHUNK_ASPECT = 6.0f

    /** 单张图最多保留的行数（防极噪点图片把推理拖死）。 */
    const val MAX_LINES = 80

    private const val MIN_CONTRAST = 12
    private const val MAX_RADIUS = 48

    data class InkMask(
        val width: Int,
        val height: Int,
        val ink: BooleanArray,
        /** true = 深色字浅色底；false = 浅色字深色底（深色模式截图）。 */
        val darkText: Boolean,
    )

    data class OcrLine(
        val box: OcrBox,
        val chunks: List<OcrBox>,
    )

    data class Analysis(
        val mask: InkMask,
        val lines: List<OcrLine>,
    )

    fun luminance(argb: Int): Int = ((((argb shr 16) and 0xFF) * 299 + ((argb shr 8) and 0xFF) * 587 + (argb and 0xFF) * 114) / 1000)

    /**
     * 灰度 + 局部均值阈值 → 墨迹掩码。
     *
     * 局部均值（窗口半径 = min(w,h)/32，夹在 [8,48]）对拍照的阴影/渐变友好；
     * 阈值偏移 MIN_CONTRAST 防平滑背景被整片判成墨迹。
     */
    fun buildInkMask(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): InkMask {
        require(width > 0 && height > 0 && pixels.size >= width * height) {
            "invalid image ${width}x$height pixels=${pixels.size}"
        }
        val gray = IntArray(width * height) { luminance(pixels[it]) }
        val darkText = borderMedian(gray, width, height) > 110

        val stride = width + 1
        val integral = LongArray(stride * (height + 1))
        for (y in 0 until height) {
            var rowSum = 0L
            val base = y * width
            val cur = (y + 1) * stride
            val prev = y * stride
            for (x in 0 until width) {
                rowSum += gray[base + x]
                integral[cur + x + 1] = integral[prev + x + 1] + rowSum
            }
        }

        val radius = min(MAX_RADIUS, max(8, min(width, height) / 32))
        val ink = BooleanArray(width * height)
        for (y in 0 until height) {
            val y0 = max(0, y - radius)
            val y1 = min(height - 1, y + radius)
            for (x in 0 until width) {
                val x0 = max(0, x - radius)
                val x1 = min(width - 1, x + radius)
                val sum = rectSum(integral, stride, x0, y0, x1, y1)
                val count = (x1 - x0 + 1) * (y1 - y0 + 1)
                val mean = sum.toDouble() / count
                val v = gray[y * width + x]
                ink[y * width + x] =
                    if (darkText) v < mean - MIN_CONTRAST else v > mean + MIN_CONTRAST
            }
        }
        denoise(ink, width, height)
        return InkMask(width, height, ink, darkText)
    }

    /** 文本行检测：返回从上到下的行方框（已去掉噪声行）。 */
    fun findLines(mask: InkMask): List<OcrBox> {
        val w = mask.width
        val h = mask.height
        val ink = mask.ink
        if (w <= 0 || h <= 0) return emptyList()

        val rowCount = IntArray(h)
        for (y in 0 until h) {
            var c = 0
            val base = y * w
            for (x in 0 until w) if (ink[base + x]) c++
            rowCount[y] = c
        }
        // 一行字通常有几百个墨迹像素；阈值随宽度缩放（小图/小字也能过）。
        val rowMin = max(2, w / 300)
        val minHeight = max(5, h / 160)

        // 1) 连续有墨迹的行段
        val bands = ArrayList<IntArray>() // [top, bottom) 半开区间
        var y = 0
        while (y < h) {
            if (rowCount[y] < rowMin) {
                y++
                continue
            }
            val start = y
            while (y < h && rowCount[y] >= rowMin) y++
            mergeBand(bands, start, y)
        }

        // 2) 合并间隙很小的行段（断笔/标点/声调造成的空行），再过滤
        val merged = ArrayList<IntArray>()
        for (b in bands) {
            val last = merged.lastOrNull()
            if (last != null) {
                val gap = b[0] - last[1]
                val lastHeight = last[1] - last[0]
                if (gap <= max(2, lastHeight / 2)) {
                    last[1] = b[1]
                    continue
                }
            }
            merged.add(intArrayOf(b[0], b[1]))
        }

        val out = ArrayList<OcrBox>()
        for (band in merged) {
            val top = band[0]
            val bottom = band[1]
            val height = bottom - top
            if (height < minHeight) continue
            var left = w
            var right = -1
            var inkTotal = 0
            for (yy in top until bottom) {
                val base = yy * w
                for (x in 0 until w) {
                    if (ink[base + x]) {
                        inkTotal++
                        if (x < left) left = x
                        if (x > right) right = x
                    }
                }
            }
            if (right < left) continue
            val width = right - left + 1
            if (width < 4) continue
            // 密度过滤：极稀/极密的块更像噪声/整片背景
            val density = inkTotal.toFloat() / (width * height)
            if (density < 0.004f || density > 0.85f) continue
            if (inkTotal < max(8, height * 2)) continue
            out.add(OcrBox(left, top, right + 1, bottom))
            if (out.size >= MAX_LINES) break
        }
        return out
    }

    /**
     * 行内切块：按列投影找字符间隙，把长行切成若干块，
     * 每块长宽比 <= maxAspect（保证塞进 rec 的 48×320 输入而不压扁字形）。
     */
    fun splitChunks(
        mask: InkMask,
        line: OcrBox,
        maxAspect: Float = MAX_CHUNK_ASPECT,
    ): List<OcrBox> {
        val w = mask.width
        val ink = mask.ink
        val height = line.height
        if (height <= 0 || line.width <= 0) return emptyList()
        val limit = max(16, (height * maxAspect).toInt())

        val colInk = IntArray(line.width)
        for (x in 0 until line.width) {
            var c = 0
            val gx = line.left + x
            if (gx < 0 || gx >= w) continue
            for (y in line.top until line.bottom) {
                if (ink[y * w + gx]) c++
            }
            colInk[x] = c
        }

        var start = 0
        while (start < line.width && colInk[start] == 0) start++
        if (start >= line.width) return emptyList()
        var end = line.width
        while (end > start && colInk[end - 1] == 0) end--

        val out = ArrayList<OcrBox>()
        var cursor = start
        while (end - cursor > limit) {
            // 在 [cursor + 0.4*limit, cursor + limit] 里找最靠近上限的字符间隙（列墨迹为 0）
            val lo = cursor + max(1, (limit * 0.4f).toInt())
            val hi = min(end - 1, cursor + limit)
            var split = hi
            var best = Int.MAX_VALUE
            for (x in hi downTo lo) {
                val v = colInk[x]
                if (v < best) {
                    best = v
                    split = x
                    if (best == 0) break
                }
            }
            if (split <= cursor) split = cursor + 1
            addTrimmed(out, line, colInk, cursor, split)
            cursor = split
            while (cursor < end && colInk[cursor] == 0) cursor++
        }
        if (cursor < end) addTrimmed(out, line, colInk, cursor, end)
        return out
    }

    /** 一步完成：像素 → 掩码 → 行 → 块。 */
    fun analyze(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): Analysis {
        val mask = buildInkMask(pixels, width, height)
        val boxes = findLines(mask)
        val lines =
            boxes.mapNotNull { box ->
                val chunks = splitChunks(mask, box)
                if (chunks.isEmpty()) null else OcrLine(box, chunks)
            }
        return Analysis(mask, lines)
    }

    private fun addTrimmed(
        out: MutableList<OcrBox>,
        line: OcrBox,
        colInk: IntArray,
        from: Int,
        to: Int,
    ) {
        var a = from
        var b = to
        while (a < b && colInk[a] == 0) a++
        while (b > a && colInk[b - 1] == 0) b--
        if (b > a) out.add(OcrBox(line.left + a, line.top, line.left + b, line.bottom))
    }

    private fun mergeBand(
        bands: MutableList<IntArray>,
        start: Int,
        end: Int,
    ) {
        val last = bands.lastOrNull()
        if (last != null && last[1] == start) {
            last[1] = end
        } else {
            bands.add(intArrayOf(start, end))
        }
    }

    private fun rectSum(
        integral: LongArray,
        stride: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
    ): Long = integral[(y1 + 1) * stride + (x1 + 1)] -
        integral[y0 * stride + (x1 + 1)] -
        integral[(y1 + 1) * stride + x0] +
        integral[y0 * stride + x0]

    private fun borderMedian(
        gray: IntArray,
        width: Int,
        height: Int,
    ): Int {
        val samples = ArrayList<Int>(256)
        val stepX = max(1, width / 64)
        val stepY = max(1, height / 64)
        for (x in 0 until width step stepX) {
            samples.add(gray[x])
            samples.add(gray[(height - 1) * width + x])
        }
        for (y in 0 until height step stepY) {
            samples.add(gray[y * width])
            samples.add(gray[y * width + width - 1])
        }
        samples.sort()
        return samples[samples.size / 2]
    }

    /** 去孤立噪点：8 邻域一个墨迹都没有的像素丢掉（照片颗粒/压缩噪声）。 */
    private fun denoise(
        ink: BooleanArray,
        width: Int,
        height: Int,
    ) {
        val copy = ink.copyOf()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                if (!copy[idx]) continue
                var neighbors = 0
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        if (copy[ny * width + nx]) neighbors++
                    }
                }
                if (neighbors == 0) ink[idx] = false
            }
        }
    }
}

/** 图像坐标系矩形（右/下为开区间）。纯数据，JVM 可测。 */
data class OcrBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}
