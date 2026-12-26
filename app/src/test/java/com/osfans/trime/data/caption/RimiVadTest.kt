/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.abs

/**
 * Silero 神经网络 VAD（P1-4 可选升级，2026-12-26）回归锁：
 * 模型常量/镜像一致性、isInstalled 纯逻辑、开关选择、[SileroVadSegmenter] 的帧缓冲/格式转换/收尾。
 */
class RimiVadTest :
    BehaviorSpec({
        Given("Silero VAD 模型常量与镜像") {
            Then("sha256 是 64 位十六进制，字节数与上游发布件一致（643,854）") {
                RimiVad.MODEL_SHA256.length shouldBe 64
                RimiVad.MODEL_SHA256.all { it in "0123456789abcdef" } shouldBe true
                RimiVad.MODEL_BYTES shouldBe 643_854L
            }
            Then("下载地址是 https 且与离线语音/声纹模型同一镜像目录") {
                RimiVad.MODEL_URL.startsWith("https://") shouldBe true
                RimiVad.MODEL_URL.substringBeforeLast("/") shouldBe
                    "https://430033.xyz/rimi/models"
                RimiVad.MODEL_URL.endsWith(RimiVad.MODEL_FILE) shouldBe true
                RimiVad.MODEL_FILE shouldBe "silero_vad.onnx"
            }
            Then("参数与能量 VAD 默认值对齐（0.55s 静音 / 0.2s 最短 / 12s 封顶 / 512 窗口）") {
                RimiVad.MIN_SILENCE_SECONDS shouldBe 0.55f
                RimiVad.MIN_SPEECH_SECONDS shouldBe 0.2f
                RimiVad.MAX_SPEECH_SECONDS shouldBe 12f
                RimiVad.WINDOW_SIZE shouldBe 512
            }
        }

        Given("isInstalled(dir) 纯逻辑校验") {
            Then("文件不存在 / 大小不对 都算未安装") {
                val dir = File(System.getProperty("java.io.tmpdir"), "rimi-vad-test-" + System.nanoTime())
                dir.mkdirs()
                try {
                    RimiVad.isInstalled(dir) shouldBe false
                    File(dir, RimiVad.MODEL_FILE).writeBytes(ByteArray(16))
                    RimiVad.isInstalled(dir) shouldBe false
                } finally {
                    dir.deleteRecursively()
                }
            }
        }

        Given("开关选择（shouldUseSilero）") {
            Then("开关开着且模型已装才用神经网络 VAD，否则能量 VAD 兜底") {
                RimiVad.shouldUseSilero(enabled = true, installed = true) shouldBe true
                RimiVad.shouldUseSilero(enabled = true, installed = false) shouldBe false
                RimiVad.shouldUseSilero(enabled = false, installed = true) shouldBe false
                RimiVad.shouldUseSilero(enabled = false, installed = false) shouldBe false
            }
        }

        Given("SileroVadSegmenter 纯逻辑（假后端）") {
            Then("按 20ms 帧喂后端（320 采样），PCM16→[-1,1] 转换正确，不足一帧会缓冲") {
                val backend = FakeSileroBackend()
                val seg = SileroVadSegmenter(backend, sampleRate = 16000, frameMs = 20)
                val chunk = ShortArray(100) { 16384 }
                seg.feed(chunk, chunk.size) shouldBe (emptyList<ShortArray>())
                backend.fed.size shouldBe 0
                val rest = ShortArray(220) { -32768 }
                seg.feed(rest, rest.size) shouldBe (emptyList<ShortArray>())
                backend.fed.size shouldBe 1
                backend.fed[0].size shouldBe 320
                backend.fed[0][0] shouldBe 0.5f
                (abs(backend.fed[0][319] + 1f) < 1e-6f) shouldBe true
            }
            Then("后端产出的语音段转回 ShortArray（1 段/多段都能取干净）") {
                val backend = FakeSileroBackend()
                val seg = SileroVadSegmenter(backend)
                val frame = ShortArray(320)
                backend.enqueue(floatArrayOf(0f, 0.5f, -1f))
                backend.enqueue(floatArrayOf(0.25f))
                val out = seg.feed(frame, frame.size)
                out.size shouldBe 2
                out[0].toList() shouldBe listOf(0, 16384, -32768).map { it.toShort() }
                out[1].toList() shouldBe listOf(8192.toShort())
                backend.hasSegment() shouldBe false
            }
            Then("flush 调后端收尾并把半句取出；没语音返回 null") {
                val backend = FakeSileroBackend()
                val seg = SileroVadSegmenter(backend)
                seg.flush() shouldBe null
                backend.flushCalls shouldBe 1
                backend.enqueue(floatArrayOf(1f, 1f))
                seg.flush()?.toList() shouldBe listOf(32767, 32767).map { it.toShort() }
                backend.flushCalls shouldBe 2
            }
            Then("电平按 RMS 计算（静音 -120dB，满幅约 0dB）") {
                val backend = FakeSileroBackend()
                val seg = SileroVadSegmenter(backend)
                seg.feed(ShortArray(320), 320)
                seg.lastLevelDb shouldBe (-120f)
                seg.feed(ShortArray(320) { 16384 }, 320)
                (abs(seg.lastLevelDb - (-6f)) < 1f) shouldBe true
            }
            Then("isSpeaking 跟随后端；reset/release 转发后端") {
                val backend = FakeSileroBackend()
                val seg = SileroVadSegmenter(backend)
                backend.speech = true
                seg.isSpeaking shouldBe true
                seg.reset()
                backend.resetCalls shouldBe 1
                seg.release()
                backend.released shouldBe 1
            }
        }
    })

private class FakeSileroBackend : SileroVadBackend {
    val fed = ArrayList<FloatArray>()
    private val queue = ArrayDeque<FloatArray>()
    var flushCalls = 0
    var resetCalls = 0
    var released = 0
    var speech = false

    fun enqueue(samples: FloatArray) {
        queue.addLast(samples)
    }

    override fun acceptWaveform(samples: FloatArray) {
        fed.add(samples)
    }

    override fun flush() {
        flushCalls++
    }

    override fun hasSegment(): Boolean = queue.isNotEmpty()

    override fun nextSegment(): FloatArray? = queue.removeFirstOrNull()

    override fun isSpeechDetected(): Boolean = speech

    override fun reset() {
        resetCalls++
        fed.clear()
        queue.clear()
    }

    override fun release() {
        released++
    }
}
