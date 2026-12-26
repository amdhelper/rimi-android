/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.osfans.trime.data.rimi.ModelDownloader
import com.osfans.trime.util.appContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * 实时字幕神经网络 VAD（P1-4 可选升级，2026-12-26）：Silero VAD v5
 * （sherpa-onnx 内置 `Vad`，离线 CPU，不联网不加权限）。
 *
 * 模型 628KB，不随 APK 分发：设置页按需下载到 `filesDir/vad/`，字节数 + sha256 双校验。
 * 上游（MIT）：
 *   https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models
 *   silero_vad.onnx
 * 镜像：https://430033.xyz/rimi/models/（VM122 静态文件，与 GitHub 发布件同 sha256）。
 *
 * 模型没装 / 开关关着 / 创建失败时，实时字幕回退到能量 [VadSegmenter]（零回归）。
 * 参数与能量 VAD 默认值对齐：550ms 静音收句 / 200ms 最短语音 / 12s 强制切段。
 */
object RimiVad {
    private const val TAG = "RimiVad"
    private const val DIR_NAME = "vad"
    const val MODEL_FILE = "silero_vad.onnx"
    const val MODEL_URL = "https://430033.xyz/rimi/models/silero_vad.onnx"
    const val MODEL_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
    const val MODEL_BYTES = 643_854L

    /** Silero 语音概率阈值（0~1，默认 0.5）。 */
    const val THRESHOLD = 0.5f

    /** 句尾静音多久算一句结束（秒）。 */
    const val MIN_SILENCE_SECONDS = 0.55f

    /** 最短语音（秒），更短的噪声脉冲丢弃。 */
    const val MIN_SPEECH_SECONDS = 0.2f

    /** 单句最长（秒），超长强制切段（连续说话不丢内容）。 */
    const val MAX_SPEECH_SECONDS = 12f

    /** Silero 16k 推理窗口（采样点数，512 = 32ms）。 */
    const val WINDOW_SIZE = 512

    fun dir(): File = File(appContext.filesDir, DIR_NAME)

    fun modelFile(): File = File(dir(), MODEL_FILE)

    fun isInstalled(): Boolean = isInstalled(dir())

    /** 纯逻辑（可单测）：模型文件存在且字节数与官方发布件一致。 */
    fun isInstalled(d: File): Boolean =
        File(d, MODEL_FILE).let { it.isFile && it.length() == MODEL_BYTES }

    /**
     * 用已装好的 Silero 模型创建实时字幕分段器。
     * 模型未装 / 引擎创建失败时抛异常 —— 调用方回退能量 VAD。
     */
    fun createSegmenter(): CaptionVad {
        check(isInstalled()) { "Silero VAD 模型未安装" }
        return SileroVadSegmenter(SherpaSileroBackend(modelFile().absolutePath))
    }

    /** 纯逻辑（可单测）：实时字幕是否该用神经网络 VAD（开关开着 + 模型已装）。 */
    fun shouldUseSilero(
        enabled: Boolean,
        installed: Boolean,
    ): Boolean = enabled && installed

    /**
     * 下载 Silero VAD 模型（原子写入 + 字节数 + sha256 校验）。
     *
     * @param onProgress (已下载字节, 总字节)
     */
    suspend fun download(onProgress: (Long, Long) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            val d = dir().also { it.mkdirs() }
            ModelDownloader.fetch(MODEL_URL, File(d, MODEL_FILE), MODEL_SHA256, MODEL_BYTES, onProgress)
            check(isInstalled()) { "Silero VAD 模型校验失败" }
            Timber.i("%s silero vad model installed", TAG)
        }

    /** 删除 Silero VAD 模型（实时字幕回到能量 VAD，不影响其它功能）。 */
    fun delete(): Boolean {
        val d = dir()
        var ok = true
        d.listFiles()?.forEach { f ->
            if (f.exists() && !f.delete()) ok = false
        }
        return ok
    }

    /** sherpa-onnx Silero VAD 的真实后端（原生库，JVM 单测不碰）。 */
    private class SherpaSileroBackend(
        modelPath: String,
    ) : SileroVadBackend {
        private val vad: Vad =
            Vad(
                null,
                VadModelConfig(
                    sileroVadModelConfig =
                        SileroVadModelConfig(
                            model = modelPath,
                            threshold = THRESHOLD,
                            minSilenceDuration = MIN_SILENCE_SECONDS,
                            minSpeechDuration = MIN_SPEECH_SECONDS,
                            windowSize = WINDOW_SIZE,
                            maxSpeechDuration = MAX_SPEECH_SECONDS,
                        ),
                    sampleRate = 16000,
                    numThreads = 1,
                    provider = "cpu",
                    debug = false,
                ),
            )

        override fun acceptWaveform(samples: FloatArray) = vad.acceptWaveform(samples)

        override fun flush() = vad.flush()

        override fun hasSegment(): Boolean = !vad.empty()

        override fun nextSegment(): FloatArray? =
            if (vad.empty()) {
                null
            } else {
                val seg = vad.front()
                vad.pop()
                seg.samples
            }

        override fun isSpeechDetected(): Boolean = vad.isSpeechDetected()

        override fun reset() = vad.reset()

        override fun release() = vad.release()
    }
}
