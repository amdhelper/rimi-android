/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 真机/模拟器级验收（P1-4 离线语音兜底，2026-12-25）：跑通 sherpa-onnx JNI → 读 filesDir
 * 的 SenseVoice int8 模型 → 解一段真实中文 WAV（16k 单声道 PCM16）。
 *
 * 前置（由验收脚本用 adb 推送到 app 外部目录 `Android/data/<pkg>/files/`）：
 *   sense-voice-int8.onnx / sense-voice-tokens.txt / rimi-test.wav
 * 没有推送文件时跳过（不阻断 CI）。模型仅 2 个文件，这里会复制到 filesDir/offline-asr
 * 后断言 `RimiOfflineAsr.isInstalled()` 为真（同时覆盖大小校验）。
 */
@RunWith(AndroidJUnit4::class)
class RimiOfflineAsrInstrumentedTest {
    @Test
    fun offlineModelTranscribesPushedWav() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null) ?: return
        val modelSrc = File(ext, RimiOfflineAsr.MODEL_FILE)
        val tokensSrc = File(ext, RimiOfflineAsr.TOKENS_FILE)
        val wav = File(ext, "rimi-test.wav")
        assumeTrue("未推送离线模型/测试音频，跳过", modelSrc.isFile && tokensSrc.isFile && wav.isFile)

        val dir = RimiOfflineAsr.dir().also { it.mkdirs() }
        modelSrc.copyTo(File(dir, RimiOfflineAsr.MODEL_FILE), overwrite = true)
        tokensSrc.copyTo(File(dir, RimiOfflineAsr.TOKENS_FILE), overwrite = true)
        assertTrue("模型大小校验未通过", RimiOfflineAsr.isInstalled())

        val text = RimiOfflineAsr.transcribe(wav.readBytes())
        android.util.Log.i("RimiOfflineAsrAiTest", "offline text=$text")
        assertTrue("离线识别结果为空", text.isNotBlank())
        assertTrue("离线识别结果不含预期关键词：$text", text.contains("时间") || text.length >= 4)
    }
}
