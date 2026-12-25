/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PCM16 单声道 → WAV 字节（供 SenseVoice / 现有 WAV 解析链路使用）。纯 Kotlin，JVM 可测。 */
object PcmWav {
    fun encode(
        samples: ShortArray,
        sampleRate: Int = 16000,
    ): ByteArray {
        val pcmBytes = samples.size * 2
        val buf = ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + pcmBytes)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM fmt chunk size
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2) // byte rate
        buf.putShort(2) // block align
        buf.putShort(16) // bits per sample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(pcmBytes)
        for (s in samples) buf.putShort(s)
        return buf.array()
    }
}
