/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.osfans.trime.data.rimi.RimiOfflineAsr
import com.osfans.trime.data.rimi.WavPcm
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 实时字幕设备级验收（P2-6）：真实中文 WAV → 100ms 分块喂 VAD → 切出的语音段
 * 编码 WAV → 离线 SenseVoice 转写 → 非空字幕文本。
 *
 * 前置（同 P1-4 离线语音测试，由验收脚本 adb 推送到外部私有目录）：
 *   sense-voice-int8.onnx / sense-voice-tokens.txt / rimi-test.wav
 * 没推文件时跳过（不阻断 CI）。模拟器 x86_64 可跑（sherpa-onnx AAR 含 x86_64）。
 */
@RunWith(AndroidJUnit4::class)
class LiveCaptionsInstrumentedTest {
    @Test
    fun vadAndOfflineAsrProduceCaptionText() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null) ?: return
        val modelSrc = File(ext, RimiOfflineAsr.MODEL_FILE)
        val tokensSrc = File(ext, RimiOfflineAsr.TOKENS_FILE)
        val wav = File(ext, "rimi-test.wav")
        assumeTrue("未推送离线模型/测试音频，跳过", modelSrc.isFile && tokensSrc.isFile && wav.isFile)

        if (!RimiOfflineAsr.isInstalled()) {
            val dir = RimiOfflineAsr.dir().also { it.mkdirs() }
            modelSrc.copyTo(File(dir, RimiOfflineAsr.MODEL_FILE), overwrite = true)
            tokensSrc.copyTo(File(dir, RimiOfflineAsr.TOKENS_FILE), overwrite = true)
        }
        assertTrue("离线模型安装校验失败", RimiOfflineAsr.isInstalled())

        val parsed = WavPcm.parse(wav.readBytes())
        val pcm =
            ShortArray(parsed.samples.size) {
                (parsed.samples[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort()
            }
        val vad = VadSegmenter(sampleRate = parsed.sampleRate)
        val segs = ArrayList<ShortArray>()
        val chunk = (parsed.sampleRate / 10).coerceAtLeast(1) // 100ms 分块，模拟 AudioRecord 回调
        var pos = 0
        while (pos < pcm.size) {
            val n = minOf(chunk, pcm.size - pos)
            segs.addAll(vad.feed(pcm.copyOfRange(pos, pos + n), n))
            pos += n
        }
        vad.flush()?.let { segs.add(it) }
        Log.i("LiveCaptionsAiTest", "pcm=${pcm.size} segs=${segs.size} lens=${segs.map { it.size }}")
        assertTrue("VAD 未切出任何语音段（pcm=${pcm.size}）", segs.isNotEmpty())

        val text =
            segs.mapNotNull { seg ->
                runCatching {
                    RimiOfflineAsr.transcribe(PcmWav.encode(seg, parsed.sampleRate)).trim()
                }.getOrNull()?.takeIf { it.isNotEmpty() }
            }.joinToString("")
        Log.i("LiveCaptionsAiTest", "caption text=$text")
        assertTrue("离线转写结果为空", text.isNotBlank())
    }

    /**
     * Silero 神经网络 VAD 设备级验收（P1-4 可选升级，2026-12-26）：真实中文 WAV →
     * RimiVad.createSegmenter()（sherpa-onnx Silero Vad）→ 切出非空语音段。
     *
     * 前置：adb 推送 silero_vad.onnx + rimi-test.wav 到外部私有目录；没推文件时跳过。
     */
    @Test
    fun sileroVadSegmentsRealSpeech() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null) ?: return
        val modelSrc = File(ext, RimiVad.MODEL_FILE)
        val wav = File(ext, "rimi-test.wav")
        assumeTrue("未推送 Silero VAD 模型/测试音频，跳过", modelSrc.isFile && wav.isFile)

        if (!RimiVad.isInstalled()) {
            val dir = RimiVad.dir().also { it.mkdirs() }
            modelSrc.copyTo(File(dir, RimiVad.MODEL_FILE), overwrite = true)
        }
        assertTrue("Silero VAD 模型安装校验失败", RimiVad.isInstalled())

        val parsed = WavPcm.parse(wav.readBytes())
        val pcm =
            ShortArray(parsed.samples.size) {
                (parsed.samples[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort()
            }
        val vad = RimiVad.createSegmenter()
        val segs = ArrayList<ShortArray>()
        val chunk = (parsed.sampleRate / 10).coerceAtLeast(1) // 100ms 分块，模拟 AudioRecord 回调
        var pos = 0
        try {
            while (pos < pcm.size) {
                val n = minOf(chunk, pcm.size - pos)
                segs.addAll(vad.feed(pcm.copyOfRange(pos, pos + n), n))
                pos += n
            }
            vad.flush()?.let { segs.add(it) }
        } finally {
            vad.release()
        }
        val total = segs.sumOf { it.size }
        Log.i("LiveCaptionsAiTest", "silero pcm=${pcm.size} segs=${segs.size} lens=${segs.map { it.size }}")
        assertTrue("Silero VAD 未切出任何语音段（pcm=${pcm.size}）", segs.isNotEmpty())
        assertTrue("Silero VAD 语音段总长异常（$total / ${pcm.size}）", total >= parsed.sampleRate / 5)
        // 离线模型也在时顺带验证：Silero 切出的段能直接喂 SenseVoice 出字
        if (RimiOfflineAsr.isInstalled()) {
            val text = RimiOfflineAsr.transcribe(PcmWav.encode(segs[0], parsed.sampleRate)).trim()
            Log.i("LiveCaptionsAiTest", "silero text=$text")
            assertTrue("Silero 段离线转写结果为空", text.isNotBlank())
        }
    }

    /**
     * 声纹分说话人设备级验收（P2-6，2026-12-26）：真实中文 WAV → CAM++ 嵌入
     * （sherpa-onnx SpeakerEmbeddingExtractor）→ 同一段音频两次嵌入余弦≈1 → 聚类同一编号。
     *
     * 前置：adb 推送 3dspeaker_campplus_zh_16k.onnx + rimi-test.wav 到外部私有目录；
     * 没推文件时跳过（不阻断 CI）。模拟器 x86_64 可跑。
     */
    @Test
    fun speakerEmbeddingIsStableAndClustersTogether() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null) ?: return
        val modelSrc = File(ext, RimiSpeaker.MODEL_FILE)
        val wav = File(ext, "rimi-test.wav")
        assumeTrue("未推送声纹模型/测试音频，跳过", modelSrc.isFile && wav.isFile)

        if (!RimiSpeaker.isInstalled()) {
            val dir = RimiSpeaker.dir().also { it.mkdirs() }
            modelSrc.copyTo(File(dir, RimiSpeaker.MODEL_FILE), overwrite = true)
        }
        assertTrue("声纹模型安装校验失败", RimiSpeaker.isInstalled())

        val parsed = WavPcm.parse(wav.readBytes())
        val pcm =
            ShortArray(parsed.samples.size) {
                (parsed.samples[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort()
            }
        // 太长截前 8 秒（够算声纹，避免模拟器上单次嵌入过慢）
        val clip = pcm.copyOfRange(0, minOf(pcm.size, parsed.sampleRate * 8))
        val e1 = RimiSpeaker.embed(clip, parsed.sampleRate)
        val e2 = RimiSpeaker.embed(clip, parsed.sampleRate)
        Log.i("LiveCaptionsAiTest", "speaker emb dim=${e1.size} norm=${kotlin.math.sqrt(e1.sumOf { (it * it).toDouble() })}")
        assertTrue("声纹嵌入为空", e1.isNotEmpty() && e1.size == e2.size)
        val sim = SpeakerClusterer.cosine(e1, e2)
        assertTrue("同一音频两次嵌入余弦应≈1（实际 $sim）", sim > 0.99f)

        val clusterer = SpeakerClusterer()
        val s1 = clusterer.assign(e1)
        val s2 = clusterer.assign(e2)
        assertTrue("同一说话人应归同一编号（$s1 vs $s2）", s1 == s2 && s1 >= 0)
        assertTrue("说话人数应为 1", clusterer.speakerCount == 1)
    }
}
