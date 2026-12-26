/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 实时字幕：能量 VAD + 分段器（纯 Kotlin，JVM 可直接单测）。
 *
 * 把 16k 单声道 PCM16 按 20ms 帧判语音/静音：
 * - 静音时维持 preRoll（300ms 预卷，防句首吞字）；
 * - 连续语音（连续静音 < silenceMs）聚成一段，句尾静音 >= silenceMs 或段长 >= maxSegmentMs 收段；
 * - 太短的噪声脉冲（语音总长 < minSpeechMs）丢弃；
 * - 收段时去掉句尾静音，保留句首预卷（给 ASR 上下文）。
 *
 * 门槛是 dBFS（RMS 相对满量程 32768）：安静房间噪声约 -60~-50dB，正常说话 -35~-15dB，
 * 默认 thresholdDb = -45f 在两者之间。Silero 级神经网络 VAD 留作后续可选升级。
 */
class VadSegmenter(
    private val sampleRate: Int = 16000,
    private val frameMs: Int = 20,
    private val thresholdDb: Float = -45f,
    private val silenceMs: Int = 550,
    private val minSpeechMs: Int = 200,
    private val maxSegmentMs: Int = 12000,
    private val preRollMs: Int = 300,
) : CaptionVad {
    private val frameSamples = (sampleRate * frameMs / 1000).coerceAtLeast(1)
    private val silenceLimit = sampleRate * silenceMs / 1000
    private val minSpeechSamples = sampleRate * minSpeechMs / 1000
    private val maxSegmentSamples = sampleRate * maxSegmentMs / 1000
    private val preRollSamples = sampleRate * preRollMs / 1000

    private val frame = ShortArray(frameSamples)
    private var frameFill = 0

    private val preRoll = ShortArray(preRollSamples)
    private var preRollFill = 0
    private var preRollNext = 0

    private val segment = ShortArray(maxSegmentSamples + preRollSamples + frameSamples * 2)
    private var segFill = 0
    private var speaking = false
    private var silenceRun = 0
    private var speechRun = 0

    /** 最近一帧的 RMS 电平（dBFS，-120=静音），给 UI 电平/状态用。 */
    override var lastLevelDb: Float = -120f
        private set

    /** 是否正在一段语音中。 */
    override val isSpeaking: Boolean get() = speaking

    /**
     * 喂入 PCM16 采样，返回本批新收好的语音段（可空）。
     * 不修改入参；返回的每段都是独立副本。
     */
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
                processFrame(frame, out)
                frameFill = 0
            }
        }
        return out
    }

    /** 停止时收尾：把正在说的一段收掉（去掉句尾静音），没有则返回 null。 */
    override fun flush(): ShortArray? {
        if (!speaking) return null
        val out = ArrayList<ShortArray>(1)
        finishSegment(out, trimTrailing = silenceRun > 0)
        return out.firstOrNull()
    }

    /** 重置状态（复用实例时调用）。 */
    override fun reset() {
        frameFill = 0
        preRollFill = 0
        preRollNext = 0
        segFill = 0
        speaking = false
        silenceRun = 0
        speechRun = 0
        lastLevelDb = -120f
    }

    private fun processFrame(
        frame: ShortArray,
        out: MutableList<ShortArray>,
    ) {
        val db = levelDb(frame)
        lastLevelDb = db
        val isSpeech = db >= thresholdDb

        if (!speaking) {
            if (!isSpeech) {
                pushPreRoll(frame)
                return
            }
            speaking = true
            segFill = 0
            silenceRun = 0
            speechRun = 0
            appendPreRoll()
            appendSamples(frame, 0, frame.size)
            speechRun = frameSamples
            pushPreRoll(frame)
            return
        }

        appendSamples(frame, 0, frame.size)
        pushPreRoll(frame)
        if (isSpeech) {
            speechRun += frameSamples
            silenceRun = 0
        } else {
            silenceRun += frameSamples
        }

        if (silenceRun >= silenceLimit) {
            finishSegment(out, trimTrailing = true)
        } else if (segFill >= maxSegmentSamples) {
            finishSegment(out, trimTrailing = false)
            // 连续说话超过 maxSegmentMs：收段后当前帧直接起新段，不丢内容
            if (isSpeech) {
                speaking = true
                segFill = 0
                silenceRun = 0
                speechRun = 0
                appendSamples(frame, 0, frame.size)
                speechRun = frameSamples
            }
        }
    }

    private fun finishSegment(
        out: MutableList<ShortArray>,
        trimTrailing: Boolean,
    ) {
        val end = if (trimTrailing) (segFill - silenceRun).coerceAtLeast(0) else segFill
        if (end > 0 && speechRun >= minSpeechSamples) {
            out.add(segment.copyOf(end))
        }
        speaking = false
        segFill = 0
        silenceRun = 0
        speechRun = 0
    }

    private fun appendPreRoll() {
        if (preRollSamples <= 0 || preRollFill == 0) return
        var idx = if (preRollFill < preRollSamples) 0 else preRollNext
        var remaining = preRollFill
        while (remaining > 0) {
            val n = minOf(remaining, preRollSamples - idx)
            appendSamples(preRoll, idx, idx + n)
            remaining -= n
            idx = 0
        }
    }

    private fun appendSamples(
        src: ShortArray,
        from: Int,
        to: Int,
    ) {
        val n = minOf(to - from, segment.size - segFill)
        if (n > 0) {
            System.arraycopy(src, from, segment, segFill, n)
            segFill += n
        }
    }

    private fun pushPreRoll(frame: ShortArray) {
        if (preRollSamples <= 0) return
        for (s in frame) {
            preRoll[preRollNext] = s
            preRollNext = (preRollNext + 1) % preRollSamples
            if (preRollFill < preRollSamples) preRollFill++
        }
    }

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
