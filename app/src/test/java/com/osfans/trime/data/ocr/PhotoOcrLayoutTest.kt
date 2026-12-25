/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * 拍照识字版面分析 + 渲染的纯 JVM 测试（P2-6，2026-12-26）。
 *
 * 用合成「字块」（空心方框 = 类似笔画分布）图像验证：
 * 行检测、深色/浅色极性、噪声抑制、长行切块、RecInput 渲染格式。
 * 真实照片/模型精度需真机 arm（x86 模拟器无 libyuyanwriting.so）。
 */
class PhotoOcrLayoutTest :
    BehaviorSpec({
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()

        fun canvas(w: Int, h: Int, bg: Int = white): IntArray = IntArray(w * h) { bg }

        fun fillRect(p: IntArray, w: Int, h: Int, l: Int, t: Int, r: Int, b: Int, color: Int) {
            for (y in t.coerceAtLeast(0) until b.coerceAtMost(h)) {
                for (x in l.coerceAtLeast(0) until r.coerceAtMost(w)) {
                    p[y * w + x] = color
                }
            }
        }

        // 空心方框 + 中竖：笔画分布像汉字，避免整块实心被局部阈值挖空
        fun glyph(p: IntArray, w: Int, h: Int, x: Int, y: Int, size: Int, color: Int) {
            fillRect(p, w, h, x, y, x + size, y + 3, color)
            fillRect(p, w, h, x, y + size - 3, x + size, y + size, color)
            fillRect(p, w, h, x, y, x + 3, y + size, color)
            fillRect(p, w, h, x + size - 3, y, x + size, y + size, color)
            fillRect(p, w, h, x + size / 2 - 1, y + size / 4, x + size / 2 + 2, y + size * 3 / 4, color)
        }

        fun textRow(p: IntArray, w: Int, h: Int, x0: Int, y: Int, count: Int, size: Int, color: Int): Int {
            var x = x0
            repeat(count) {
                glyph(p, w, h, x, y, size, color)
                x += size + 8
            }
            return x
        }

        Given("白底黑字两行") {
            val w = 320
            val h = 140
            val pixels = canvas(w, h)
            textRow(pixels, w, h, 20, 20, 4, 24, black)
            textRow(pixels, w, h, 20, 80, 4, 24, black)

            val analysis = PhotoOcrLayout.analyze(pixels, w, h)
            Then("极性判定为深色字") {
                analysis.mask.darkText shouldBe true
            }
            Then("检出两行且按 y 从上到下") {
                analysis.lines.size shouldBe 2
                val first = analysis.lines[0].box
                val second = analysis.lines[1].box
                (first.top in 16..22) shouldBe true
                (first.bottom in 42..48) shouldBe true
                (second.top in 76..82) shouldBe true
                (second.bottom in 102..108) shouldBe true
                (first.left in 16..22) shouldBe true
            }
            Then("行内每个字块宽高比小 → 不切块（一行 1 块）") {
                analysis.lines[0].chunks.size shouldBe 1
                val chunk = analysis.lines[0].chunks[0]
                chunk.width shouldBe analysis.lines[0].box.width
            }
        }

        Given("深色底浅色字（深色模式截图）") {
            val w = 320
            val h = 100
            val bg = 0xFF101010.toInt()
            val fg = 0xFFF0F0F0.toInt()
            val pixels = canvas(w, h, bg)
            textRow(pixels, w, h, 16, 30, 4, 24, fg)

            val analysis = PhotoOcrLayout.analyze(pixels, w, h)
            Then("极性判定为浅色字且检出 1 行") {
                analysis.mask.darkText shouldBe false
                analysis.lines.size shouldBe 1
            }
        }

        Given("空白图与稀疏噪声") {
            Then("空白图 0 行") {
                val pixels = canvas(200, 100)
                PhotoOcrLayout.analyze(pixels, 200, 100).lines.size shouldBe 0
            }
            Then("稀疏 1px 噪声不构成行") {
                val w = 200
                val h = 100
                val pixels = canvas(w, h)
                // 每 40px 一个孤立暗点：行投影不足、且单点被去噪
                for (y in 10 until h step 20) {
                    for (x in 10 until w step 40) {
                        pixels[y * w + x] = black
                    }
                }
                PhotoOcrLayout.analyze(pixels, w, h).lines.size shouldBe 0
            }
        }

        Given("超宽长行切块") {
            val w = 760
            val h = 90
            val pixels = canvas(w, h)
            textRow(pixels, w, h, 10, 30, 20, 24, black)

            val analysis = PhotoOcrLayout.analyze(pixels, w, h)
            Then("仍是一行") {
                analysis.lines.size shouldBe 1
            }
            Then("长宽比超上限 → 切成多块，每块 <= height*6") {
                val line = analysis.lines[0]
                val maxWidth = (line.box.height * PhotoOcrLayout.MAX_CHUNK_ASPECT).toInt()
                line.chunks.size shouldBeGreaterThan 1
                line.chunks.forEach { chunk ->
                    (chunk.width <= maxWidth + 1) shouldBe true
                    chunk.width shouldBeGreaterThan 0
                }
                // 覆盖整行：首块左边界贴行左，末块右边界贴行右
                line.chunks.first().left shouldBe line.box.left
                line.chunks.last().right shouldBe line.box.right
            }
            Then("切点落在字间空隙（字块间有 8px 空白，切点不该切进字块内部的墨迹列）") {
                val line = analysis.lines[0]
                val mask = analysis.mask
                line.chunks.dropLast(1).forEach { chunk ->
                    val splitX = chunk.right
                    var colInk = 0
                    for (y in line.box.top until line.box.bottom) {
                        if (mask.ink[y * mask.width + splitX]) colInk++
                    }
                    colInk shouldBe 0
                }
            }
        }

        Given("RecInput 渲染") {
            val w = 200
            val h = 80
            val pixels = canvas(w, h)
            textRow(pixels, w, h, 20, 28, 3, 24, black)
            val analysis = PhotoOcrLayout.analyze(pixels, w, h)
            val chunk = analysis.lines[0].chunks[0]
            val input = PhotoOcrPreprocessor.renderChunk(analysis.mask, chunk)

            Then("高 48、宽 <= 320 且 3 通道") {
                input shouldNotBe null
                val rec = input!!
                rec.height shouldBe PhotoOcrPreprocessor.TARGET_HEIGHT
                (rec.width <= PhotoOcrPreprocessor.MAX_WIDTH) shouldBe true
                (rec.width >= 8) shouldBe true
                rec.data.size shouldBe 3 * rec.width * rec.height
            }
            Then("白底 +1、墨迹接近 -1（与手写同归一化）") {
                val rec = input!!
                val ch = rec.width * rec.height
                // 左上角留白
                rec.data[0] shouldBe 1f
                // 找最暗像素（三通道一致）
                var minValue = 1f
                for (i in 0 until ch) {
                    if (rec.data[i] < minValue) minValue = rec.data[i]
                    rec.data[i] shouldBe rec.data[ch + i]
                    rec.data[i] shouldBe rec.data[2 * ch + i]
                }
                (minValue < -0.8f) shouldBe true
            }
            Then("空框返回 null") {
                PhotoOcrPreprocessor.renderChunk(analysis.mask, OcrBox(10, 10, 10, 20)) shouldBe null
            }
        }
    })
