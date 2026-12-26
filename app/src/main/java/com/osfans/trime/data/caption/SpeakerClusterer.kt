/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import kotlin.math.sqrt

/**
 * 实时字幕声纹分说话人（P2-6，2026-12-26）：对每句语音的声纹嵌入（CAM++ 192 维，见 [RimiSpeaker]）
 * 做在线余弦聚类，给每句分配「说话人1/2/…」编号。
 *
 * 纯 Kotlin（JVM 可单测），不依赖 sherpa-onnx：
 * - 嵌入先 L2 归一化；空 / NaN / Inf / 近零范数视为无效，返回 -1（UI 不显示说话人）；
 * - 与每个已有说话人的质心（归一化均值）算余弦相似度，取最大者；
 * - 最大相似度 >= threshold → 归给该说话人，并把嵌入累进它的和向量（质心随之更新）；
 * - 否则新开一个说话人，至多 maxSpeakers 个；满了以后归给最相近的已有说话人（编号不再膨胀）。
 *
 * 阈值 0.55：CAM++ 同人余弦通常 0.6+，异人 0.3 以下（sherpa-onnx diarization 官方示例 0.5–0.7）。
 */
class SpeakerClusterer(
    private val threshold: Float = 0.55f,
    private val maxSpeakers: Int = 6,
) {
    private val sums = ArrayList<FloatArray>()
    private val counts = ArrayList<Int>()

    /** 当前已发现的说话人数（1..maxSpeakers）。 */
    val speakerCount: Int get() = sums.size

    /**
     * 给一条声纹嵌入分配说话人下标（0 起）。返回 -1 表示嵌入无效（不参与聚类）。
     */
    fun assign(embedding: FloatArray): Int {
        val v = normalize(embedding) ?: return -1
        if (sums.isEmpty()) return addSpeaker(v)
        var best = 0
        var bestSim = -2f
        for (i in sums.indices) {
            val sim = cosine(sums[i], v)
            if (sim > bestSim) {
                bestSim = sim
                best = i
            }
        }
        if (bestSim >= threshold) {
            merge(best, v)
            return best
        }
        if (sums.size < maxSpeakers) return addSpeaker(v)
        // 名额已满：归给最相近的已有说话人，但不再更新质心（避免被异人慢慢污染）
        return best
    }

    /** 清空所有说话人（新会话/重新开始字幕时调用）。 */
    fun reset() {
        sums.clear()
        counts.clear()
    }

    private fun addSpeaker(v: FloatArray): Int {
        sums.add(v.copyOf())
        counts.add(1)
        return sums.size - 1
    }

    private fun merge(
        i: Int,
        v: FloatArray,
    ) {
        val s = sums[i]
        for (k in s.indices) s[k] += v[k]
        counts[i] = counts[i] + 1
    }

    /** 第 i 个说话人的质心（未归一化的和向量 → 单位向量）。测试用。 */
    internal fun centroid(i: Int): FloatArray = normalize(sums[i]) ?: FloatArray(0)

    companion object {
        /** L2 归一化；无效输入返回 null。 */
        internal fun normalize(v: FloatArray): FloatArray? {
            if (v.isEmpty()) return null
            var sum = 0.0
            for (x in v) {
                if (x.isNaN() || x.isInfinite()) return null
                sum += x.toDouble() * x
            }
            val norm = sqrt(sum)
            if (norm < 1e-4) return null
            return FloatArray(v.size) { (v[it] / norm).toFloat() }
        }

        /** 余弦相似度（两边都归一化时等于点积；这里除以各自范数，容忍未归一化的和向量）。 */
        internal fun cosine(
            a: FloatArray,
            b: FloatArray,
        ): Float {
            val na = normalize(a) ?: return -2f
            val nb = normalize(b) ?: return -2f
            val n = minOf(na.size, nb.size)
            var s = 0f
            for (i in 0 until n) s += na[i] * nb[i]
            return s
        }
    }
}
