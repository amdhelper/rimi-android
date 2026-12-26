/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Silero 神经网络 VAD 的分段器（P1-4 可选升级，2026-12-26）。
 *
 * 真实推理在 [SileroVadBackend]（sherpa-onnx 的 Vad + silero_vad.onnx，见 [RimiVad]）；
 * 本类只做纯 Kotlin 的帧缓冲 / 电平 / 采样格式转换，便于 JVM 单测：
 * - PCM16 按 20ms 帧喂给后端（sherpa-onnx 内部按 512 窗口累积，任意长度都能收）；
 * - 每次喂入后把后端产出的语音段（float[]，[-1,1]）转回 ShortArray 输出；
 * - 句尾静音 / 最短语音 / 最长切段由 Silero 参数负责
 *   （minSilenceDuration / minSpeechDuration / maxSpeechDuration，见 [RimiVad]）。
 *
 * 后端任何异常由调用方（[LiveCaptionSession]）捕获并回退到 [VadSegmenter]，
 * 绝不让神经网络 VAD 失败连坐整场字幕。
 */
class SileroVadSegmenter(
    private val backend: SileroVadBackend,
    private val sampleRate: Int = 16000,
    private val frameMs: Int = 20,
) : CaptionVad {
    private val frameSamples = (sampleRate * frameMs / 1000).coerceAtLeast(1)
    private val frame = ShortArray(frameSamples)
    private var frameFill = 0

    override var lastLevelDb: Float = -120f
        private set

    override val isSpeaking: Boolean get() = backend.isSpeechDetected()

    override fun feed(
        samples: ShortArray,
        count: Int,
    ): List<ShortArray> {
        val out = ArrayList<ShortArray>(2)
        var i = 0
        val n = count.coerceAtMost(samples.size)
        while (i < n) {
            val take = minOf(frameSamples - frameFill, n - i)
            System.arraycopy(samples, i, frame, frameFill, take)
            frameFill += take
            i += take
            if (frameFill == frameSamples) {
                lastLevelDb = levelDb(frame)
                backend.acceptWaveform(toFloat(frame))
                drain(out)
                frameFill = 0
            }
        }
        return out
    }

    override fun flush(): ShortArray? {
        frameFill = 0
        backend.flush()
        val out = ArrayList<ShortArray>(2)
        drain(out)
        if (out.isEmpty()) return null
        if (out.size == 1) return out[0]
        val total = out.sumOf { it.size }
        val joined = ShortArray(total)
        var pos = 0
        for (s in out) {
            System.arraycopy(s, 0, joined, pos, s.size)
            pos += s.size
        }
        return joined
    }

    override fun reset() {
        frameFill = 0
        lastLevelDb = -120f
        backend.reset()
    }

    override fun release() {
        backend.release()
    }

    private fun drain(out: MutableList<ShortArray>) {
        while (backend.hasSegment()) {
            val f = backend.nextSegment()
            if (f != null && f.isNotEmpty()) out.add(toShort(f))
        }
    }

    private fun toFloat(frame: ShortArray): FloatArray =
        FloatArray(frame.size) { frame[it] / 32768f }

    private fun toShort(samples: FloatArray): ShortArray =
        ShortArray(samples.size) { (samples[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }

    private fun levelDb(frame: ShortArray): Float {
        var sum = 0.0
        for (s in frame) {
            val v = s.toDouble()
            sum += v * v
        }
        val rms = sqrt(sum / frame.size)
        if (rms <= 0.0) return -120f
        return (20.0 * log10(rms / 32768.0)).toFloat()
    }
}

/**
 * Silero VAD 后端抽象：真实实现由 [RimiVad] 用 sherpa-onnx [com.k2fsa.sherpa.onnx.Vad] 提供，
 * JVM 单测用假后端驱动 [SileroVadSegmenter] 的缓冲/转换逻辑（不碰原生库）。
 */
interface SileroVadBackend {
    /** 喂入 [-1,1] 浮点采样（任意长度，sherpa-onnx 自己按窗口累积）。 */
    fun acceptWaveform(samples: FloatArray)

    /** 收尾：把正在说的半句推成一个语音段。 */
    fun flush()

    /** 是否有待取出的语音段。 */
    fun hasSegment(): Boolean

    /** 取出一个语音段（同时出队）；没有则返回 null。 */
    fun nextSegment(): FloatArray?

    /** 当前是否检测到语音（正在一段话里）。 */
    fun isSpeechDetected(): Boolean

    /** 重置内部状态。 */
    fun reset()

    /** 释放原生资源。 */
    fun release() {}
}
