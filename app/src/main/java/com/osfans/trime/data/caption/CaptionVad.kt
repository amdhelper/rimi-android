/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

/**
 * 实时字幕语音分段器接口（P2-6 / P1-4）：把 16k 单声道 PCM16 流切成语音段。
 *
 * 实现：
 * - [VadSegmenter]：能量 VAD（默认兜底，零模型依赖）；
 * - [SileroVadSegmenter]：Silero 神经网络 VAD（[RimiVad] 模型装好后启用，嘈杂环境更稳）。
 */
interface CaptionVad {
    /** 最近一帧 RMS 电平（dBFS，-120=静音），给 UI 电平/状态用。 */
    val lastLevelDb: Float

    /** 是否正在一段语音中。 */
    val isSpeaking: Boolean

    /**
     * 喂入 PCM16 采样，返回本批新收好的语音段（可空）。
     * 不修改入参；返回的每段都是独立副本。
     */
    fun feed(
        samples: ShortArray,
        count: Int = samples.size,
    ): List<ShortArray>

    /** 停止时收尾：把正在说的一段收掉（去掉句尾静音），没有则返回 null。 */
    fun flush(): ShortArray?

    /** 重置状态（复用实例时调用）。 */
    fun reset()

    /** 释放底层资源（神经网络 VAD 持有原生句柄；能量 VAD 无操作）。 */
    fun release() {}
}
