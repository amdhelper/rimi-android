/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.osfans.trime.data.rimi.ModelDownloader
import com.osfans.trime.util.appContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * 实时字幕声纹分说话人（P2-6，2026-12-26）：3D-Speaker CAM++ 说话人嵌入模型
 * （sherpa-onnx SpeakerEmbeddingExtractor，离线 CPU，不联网不加权限）。
 *
 * 模型 28.3MB，不随 APK 分发：设置页按需下载到 `filesDir/speaker/`，字节数 + sha256 双校验。
 * 上游（Apache-2.0）：
 *   https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models
 *   3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx
 * 镜像：https://430033.xyz/rimi/models/（VM122 静态文件，与 GitHub 发布件同 sha256）。
 *
 * 只负责「给一段音频算嵌入」；聚类/编号在纯 Kotlin 的 [SpeakerClusterer]，
 * 会话接线在 [LiveCaptionSession]。模型未装时调用方降级为不显示说话人。
 */
object RimiSpeaker {
    private const val TAG = "RimiSpeaker"
    private const val DIR_NAME = "speaker"
    const val MODEL_FILE = "3dspeaker_campplus_zh_16k.onnx"
    const val MODEL_URL = "https://430033.xyz/rimi/models/3dspeaker_campplus_zh_16k.onnx"
    const val MODEL_SHA256 = "e6af4d4c444f3dab01d991bb9b7d5af98eb979e329f6c8880a19d5553561ed25"
    const val MODEL_BYTES = 28_281_139L

    private val lock = Any()
    private var extractor: SpeakerEmbeddingExtractor? = null

    fun dir(): File = File(appContext.filesDir, DIR_NAME)

    fun modelFile(): File = File(dir(), MODEL_FILE)

    fun isInstalled(): Boolean = isInstalled(dir())

    /** 纯逻辑（可单测）：模型文件存在且字节数与官方发布件一致。 */
    fun isInstalled(d: File): Boolean =
        File(d, MODEL_FILE).let { it.isFile && it.length() == MODEL_BYTES }

    @Synchronized
    fun release() {
        extractor?.let { runCatching { it.release() } }
        extractor = null
    }

    private fun getExtractor(): SpeakerEmbeddingExtractor {
        extractor?.let { return it }
        val config =
            SpeakerEmbeddingExtractorConfig(
                model = modelFile().absolutePath,
                numThreads = 1,
                debug = false,
                provider = "cpu",
            )
        // assetManager 传 null → sherpa-onnx 按绝对路径读 filesDir 里的模型
        val ex = SpeakerEmbeddingExtractor(null, config)
        extractor = ex
        return ex
    }

    /**
     * 提取一段 16k 单声道 PCM16 的说话人嵌入（CAM++ 192 维，未归一化）。
     *
     * 模型未装 / 音频过短引擎不就绪 / 原生库异常时抛异常 —— 调用方按「不分说话人」降级，
     * 绝不让声纹失败连坐字幕本身。
     */
    fun embed(
        samples: ShortArray,
        sampleRate: Int = 16000,
    ): FloatArray {
        require(isInstalled()) { "声纹模型未安装" }
        val f = FloatArray(samples.size) { samples[it] / 32768f }
        synchronized(lock) {
            val ex = getExtractor()
            val stream = ex.createStream()
            return try {
                stream.acceptWaveform(f, sampleRate)
                stream.inputFinished()
                check(ex.isReady(stream)) { "声纹特征未就绪" }
                ex.compute(stream)
            } finally {
                runCatching { stream.release() }
            }
        }
    }

    /**
     * 下载声纹模型（原子写入 + 字节数 + sha256 校验）。
     *
     * @param onProgress (已下载字节, 总字节)
     */
    suspend fun download(onProgress: (Long, Long) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            val d = dir().also { it.mkdirs() }
            ModelDownloader.fetch(MODEL_URL, File(d, MODEL_FILE), MODEL_SHA256, MODEL_BYTES, onProgress)
            release()
            check(isInstalled()) { "声纹模型校验失败" }
            Timber.i("%s speaker model installed", TAG)
        }

    /** 删除声纹模型（字幕本身不受影响，只是回到不分说话人）。 */
    fun delete(): Boolean {
        release()
        val d = dir()
        var ok = true
        d.listFiles()?.forEach { f ->
            if (f.exists() && !f.delete()) ok = false
        }
        return ok
    }
}
