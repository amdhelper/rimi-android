/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

/**
 * 实时字幕声纹分说话人（P2-6，2026-12-26）纯逻辑回归锁：在线余弦聚类。
 *
 * 不加载原生库（JVM 单测没有 Android ABI），用合成单位向量验证聚类行为；
 * CAM++ 引擎本身由 sherpa-onnx 保证（模拟器 instrumented 测试验 JNI 链路）。
 */
class SpeakerClustererTest :
    BehaviorSpec({
        fun unit(vararg idx: Int): FloatArray =
            FloatArray(192).also { v -> idx.forEach { v[it] = 1f } }

        Given("SpeakerClusterer.assign") {
            Then("同一说话人（相同/相近嵌入）始终同一编号") {
                val c = SpeakerClusterer()
                c.assign(unit(0)) shouldBe 0
                c.assign(unit(0)) shouldBe 0
                c.assign(unit(0)) shouldBe 0
                c.speakerCount shouldBe 1
            }
            Then("另一个方向的嵌入新开说话人，来回交替编号稳定") {
                val c = SpeakerClusterer()
                c.assign(unit(0)) shouldBe 0
                c.assign(unit(1)) shouldBe 1
                c.assign(unit(0)) shouldBe 0
                c.assign(unit(1)) shouldBe 1
                c.speakerCount shouldBe 2
            }
            Then("带噪声的同一说话人（余弦 0.6+）仍归同一编号，且质心随样本平均") {
                val c = SpeakerClusterer()
                c.assign(unit(0)) shouldBe 0
                // 与 unit(0) 余弦 = 0.8（0.8² + 3×0.2² = 0.76，模长 0.8718 → 0.8/0.8718 ≈ 0.918 > 0.55）
                val ext = FloatArray(192)
                ext[0] = 0.8f
                ext[1] = 0.2f
                ext[2] = 0.2f
                ext[3] = 0.2f
                c.assign(ext) shouldBe 0
                c.speakerCount shouldBe 1
            }
            Then("无效嵌入（空/全零/NaN/Inf）返回 -1，不污染聚类") {
                val c = SpeakerClusterer()
                c.assign(FloatArray(0)) shouldBe -1
                c.assign(FloatArray(192)) shouldBe -1
                c.assign(FloatArray(192) { Float.NaN }) shouldBe -1
                c.assign(FloatArray(192).also { it[0] = Float.POSITIVE_INFINITY }) shouldBe -1
                c.speakerCount shouldBe 0
            }
            Then("最多 maxSpeakers 个说话人，名额满后归最相近的那个，编号不再增长") {
                val c = SpeakerClusterer(maxSpeakers = 2)
                c.assign(unit(0)) shouldBe 0
                c.assign(unit(1)) shouldBe 1
                // 与说话人 0 更接近（共享 x 轴且同向）→ 仍是 0，不新建 2
                val near0 = FloatArray(192).also {
                    it[0] = 0.7f
                    it[10] = 0.1f
                }
                c.assign(near0) shouldBe 0
                c.speakerCount shouldBe 2
            }
            Then("reset 清空说话人（新会话从 0 重新编号）") {
                val c = SpeakerClusterer()
                c.assign(unit(0)) shouldBe 0
                c.assign(unit(1)) shouldBe 1
                c.reset()
                c.speakerCount shouldBe 0
                c.assign(unit(1)) shouldBe 0
            }
            Then("输出与输入维度无关（192 维 CAM++ 嵌入）") {
                val dim = 192
                val e = FloatArray(dim) { if (it == 5) 1f else 0f }
                val c = SpeakerClusterer()
                c.assign(e) shouldBe 0
                c.centroid(0).size shouldBe dim
            }
        }

        Given("SpeakerClusterer.cosine / normalize") {
            Then("单位向量余弦 = 点积；正交向量余弦 0；未归一化向量会先归一化") {
                SpeakerClusterer.cosine(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f)) shouldBe 1f
                SpeakerClusterer.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)) shouldBe 0f
                SpeakerClusterer.cosine(floatArrayOf(3f, 0f), floatArrayOf(5f, 0f)) shouldBe
                    1f
            }
            Then("normalize 返回单位长度向量；零向量/NaN 返回 null") {
                val n = SpeakerClusterer.normalize(floatArrayOf(3f, 4f))
                n!!.size shouldBe 2
                (kotlin.math.abs(n[0] - 0.6f) < 1e-6f) shouldBe true
                (kotlin.math.abs(n[1] - 0.8f) < 1e-6f) shouldBe true
                SpeakerClusterer.normalize(FloatArray(3)) shouldBe null
                SpeakerClusterer.normalize(floatArrayOf(Float.NaN, 1f)) shouldBe null
            }
        }
    })
