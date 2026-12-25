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
}
