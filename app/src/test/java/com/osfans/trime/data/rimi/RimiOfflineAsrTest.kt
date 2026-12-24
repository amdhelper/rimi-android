/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 离线语音兜底（P1-4，2026-12-25）纯逻辑回归锁：WAV 解析 + 兜底策略 + 模型常量。
 *
 * 不加载原生库（JVM 单测没有 Android ABI），只锁纯 Kotlin 部分；
 * 真机/引擎级链路由 sherpa-onnx 自身保证（桌面 rimi_voice 用同一份 int8 模型实测通过）。
 */
class RimiOfflineAsrTest :
    BehaviorSpec({
        fun wav(
            samples: ShortArray,
            rate: Int = 16000,
            bits: Int = 16,
            channels: Int = 1,
            fmt: Short = 1,
        ): ByteArray {
            val dataLen = samples.size * 2
            val buf = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("RIFF".toByteArray(Charsets.US_ASCII))
            buf.putInt(36 + dataLen)
            buf.put("WAVE".toByteArray(Charsets.US_ASCII))
            buf.put("fmt ".toByteArray(Charsets.US_ASCII))
            buf.putInt(16)
            buf.putShort(fmt)
            buf.putShort(channels.toShort())
            buf.putInt(rate)
            buf.putInt(rate * channels * 2)
            buf.putShort((channels * 2).toShort())
            buf.putShort(bits.toShort())
            buf.put("data".toByteArray(Charsets.US_ASCII))
            buf.putInt(dataLen)
            samples.forEach { buf.putShort(it) }
            return buf.array()
        }

        Given("WavPcm.parse") {
            Then("16k 单声道 PCM16 正常解析为 -1..1 浮点样本") {
                val parsed = WavPcm.parse(wav(shortArrayOf(0, 16384, -16384, 32767)))
                parsed.sampleRate shouldBe 16000
                parsed.samples.size shouldBe 4
                parsed.samples[0] shouldBe 0f
                parsed.samples[1] shouldBe 0.5f
                parsed.samples[2] shouldBe -0.5f
                (parsed.samples[3] > 0.99f) shouldBe true
            }
            Then("保留真实采样率（调用方按它喂给引擎）") {
                WavPcm.parse(wav(shortArrayOf(1, 2), rate = 8000)).sampleRate shouldBe 8000
            }
            Then("双声道只取第一声道（Recorder 永不产双声道，防外部文件错位）") {
                val parsed = WavPcm.parse(wav(shortArrayOf(16384, 0, 0, 16384), channels = 2))
                parsed.samples.size shouldBe 2
                parsed.samples[0] shouldBe 0.5f
                parsed.samples[1] shouldBe 0f
            }
            Then("非 WAV / 缺 data 块 / 超过 44 字节但被截断都会抛 IllegalArgumentException") {
                runCatching { WavPcm.parse(ByteArray(100)) }.isFailure shouldBe true
                runCatching { WavPcm.parse(ByteArray(40)) }.isFailure shouldBe true
                val good = wav(shortArrayOf(1, 2, 3, 4))
                runCatching { WavPcm.parse(good.copyOfRange(0, 44)) }.isFailure shouldBe true
            }
            Then("非 16-bit PCM 明确拒绝（避免把 8/24-bit 当噪声识别）") {
                runCatching { WavPcm.parse(wav(shortArrayOf(1, 2), bits = 8)) }.isFailure shouldBe true
            }
        }

        Given("shouldFallback 策略") {
            Then("云端失败 + 模型已装 + 开关开着 才兜底") {
                RimiOfflineAsr.shouldFallback(cloudFailed = true, installed = true, enabled = true) shouldBe true
            }
            Then("云端成功不打扰（云端 paraformer 是主力）") {
                RimiOfflineAsr.shouldFallback(cloudFailed = false, installed = true, enabled = true) shouldBe false
            }
            Then("模型没装 / 开关关了 都不兜底") {
                RimiOfflineAsr.shouldFallback(cloudFailed = true, installed = false, enabled = true) shouldBe false
                RimiOfflineAsr.shouldFallback(cloudFailed = true, installed = true, enabled = false) shouldBe false
            }
        }

        Given("模型常量与下载镜像") {
            Then("sha256 是 64 位十六进制，大小与官方发布件一致") {
                RimiOfflineAsr.MODEL_SHA256.length shouldBe 64
                RimiOfflineAsr.TOKENS_SHA256.length shouldBe 64
                RimiOfflineAsr.MODEL_SHA256.all { it in "0123456789abcdef" } shouldBe true
                RimiOfflineAsr.MODEL_BYTES shouldBe 239_233_841L
                RimiOfflineAsr.TOKENS_BYTES shouldBe 315_894L
            }
            Then("下载地址是 https，且模型/词表同源") {
                RimiOfflineAsr.MODEL_URL.startsWith("https://") shouldBe true
                RimiOfflineAsr.TOKENS_URL.startsWith("https://") shouldBe true
                RimiOfflineAsr.MODEL_URL.substringBeforeLast("/") shouldBe
                    RimiOfflineAsr.TOKENS_URL.substringBeforeLast("/")
            }
        }
    })
