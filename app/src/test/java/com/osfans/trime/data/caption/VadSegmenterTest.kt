/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import com.osfans.trime.data.rimi.WavPcm
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * 实时字幕纯逻辑测试（P2-6，2026-12-26）：VAD 分段器 / WAV 编码 / 人名名单匹配。
 * 合成正弦「说话」+ 静音验证分段边界、句尾静音裁剪、噪声脉冲丢弃、超长切段、
 * 连续说话不丢内容；真实 SenseVoice 转写由 androidTest 用推送的 WAV/模型验证。
 */
class VadSegmenterTest :
    BehaviorSpec({
        val sr = 16000

        fun tone(ms: Int, amp: Int = 6000, freq: Double = 220.0): ShortArray =
            ShortArray(sr * ms / 1000) { i ->
                (amp * sin(2 * PI * freq * i / sr)).toInt().toShort()
            }

        fun silence(ms: Int): ShortArray = ShortArray(sr * ms / 1000)

        fun feedAll(
            vad: VadSegmenter,
            vararg parts: ShortArray,
        ): List<ShortArray> {
            val out = ArrayList<ShortArray>()
            parts.forEach { out.addAll(vad.feed(it)) }
            vad.flush()?.let { out.add(it) }
            return out
        }

        Given("纯静音") {
            Then("不产生语音段，电平很低") {
                val vad = VadSegmenter()
                val segs = feedAll(vad, silence(2000))
                segs.shouldBeEmpty()
                (vad.lastLevelDb < -100f) shouldBe true
            }
        }

        Given("一段 1 秒说话 + 前后静音") {
            val vad = VadSegmenter()
            val segs = feedAll(vad, silence(500), tone(1000), silence(800))

            Then("只出一段，含 300ms 预卷、去掉句尾静音") {
                segs.size shouldBe 1
                val ms = segs[0].size * 1000 / sr
                (ms in 1200..1400) shouldBe true
            }
            Then("段内主体是语音（RMS dB 高）") {
                val seg = segs[0]
                var sum = 0.0
                for (s in seg) sum += s.toDouble() * s
                val rms = kotlin.math.sqrt(sum / seg.size)
                val db = 20 * kotlin.math.log10(rms / 32768.0)
                (db > -40.0) shouldBe true
            }
        }

        Given("两句间隔 1 秒静音") {
            Then("切成两段") {
                val vad = VadSegmenter()
                val segs = feedAll(vad, silence(300), tone(800), silence(1000), tone(600), silence(800))
                segs.size shouldBe 2
                (segs[0].size in sr * 1000 / 1000..sr * 1400 / 1000) shouldBe true
                (segs[1].size in sr * 800 / 1000..sr * 1100 / 1000) shouldBe true
            }
        }

        Given("短噪声脉冲 100ms") {
            Then("短于 minSpeechMs（200ms）丢弃") {
                val vad = VadSegmenter()
                val segs = feedAll(vad, silence(300), tone(100, amp = 9000), silence(700))
                segs.shouldBeEmpty()
            }
        }

        Given("安静小声音（-53dB，低于阈值）") {
            Then("不当作说话") {
                val vad = VadSegmenter()
                val segs = feedAll(vad, silence(200), tone(1000, amp = 100), silence(600))
                segs.shouldBeEmpty()
            }
        }

        Given("连续说话 15 秒") {
            val vad = VadSegmenter(maxSegmentMs = 12000)
            val total = tone(15000)
            val segs = feedAll(vad, total)
            Then("超过 maxSegmentMs 自动切段（>=2 段）") {
                (segs.size >= 2) shouldBe true
            }
            Then("总采样不丢（15s ± 1 帧）") {
                val sum = segs.sumOf { it.size }
                (abs(sum - total.size) <= 320 * 2) shouldBe true
            }
        }

        Given("不到一段就停止（flush）") {
            Then("flush 收尾当前语音") {
                val vad = VadSegmenter()
                val during = vad.feed(tone(600))
                during.shouldBeEmpty()
                val rest = vad.flush()
                rest shouldNotBe null
                (rest!!.size in sr * 500 / 1000..sr * 700 / 1000) shouldBe true
            }
        }

        Given("PcmWav 编码") {
            Then("与 WavPcm 解析往返一致") {
                val samples = tone(200)
                val wav = PcmWav.encode(samples, sr)
                val parsed = WavPcm.parse(wav)
                parsed.sampleRate shouldBe sr
                parsed.samples.size shouldBe samples.size
                parsed.samples[100] shouldBe (samples[100].toFloat() / 32768f)
            }
        }

        Given("人名名单") {
            Then("逗号/顿号/分号/空白分隔，去重保序") {
                CaptionNameMatcher.parseNames("爸爸，妈妈; 小明、爸爸\n Tom  ") shouldBe
                    listOf("爸爸", "妈妈", "小明", "Tom")
            }
            Then("匹配出现过的名字（拉丁忽略大小写）") {
                CaptionNameMatcher.match("tom 你过来一下", listOf("Tom", "爸爸")) shouldBe listOf("Tom")
                CaptionNameMatcher.match("今天天气不错", listOf("爸爸")) shouldBe emptyList()
            }
        }
    })
