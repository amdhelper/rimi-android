/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.osfans.trime.util.appContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Android 离线语音兜底（P1-4，2026-12-25）：云端 paraformer 仍是主力，云端不可用
 * （断网 / 服务端错误 / 非医者每日额度用尽）时改用本机 SenseVoice 模型（sherpa-onnx）。
 *
 * 为什么模型不打包进 APK：SenseVoice int8 239MB，打包会把安装包撑到 300MB+；
 * 改为设置页按需下载到 `filesDir/offline-asr/`（桌面端同为 SenseVoice int8，
 * CER 8.8%，见 rimi_voice.py），下载后 sha256 校验，不匹配即删除。
 *
 * 数据来源（上游官方发布，Apache-2.0）：
 *   https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models
 *   sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17
 * 镜像：https://430033.xyz/rimi/models/（VM122 静态文件，与 GitHub 发布件同 sha256）。
 */
object RimiOfflineAsr {
    private const val TAG = "RimiOfflineAsr"
    private const val PREFS = "rimi_offline_asr"
    private const val KEY_FALLBACK = "fallback_enabled"

    private const val DIR_NAME = "offline-asr"
    const val MODEL_FILE = "sense-voice-int8.onnx"
    const val TOKENS_FILE = "sense-voice-tokens.txt"
    const val MODEL_URL = "https://430033.xyz/rimi/models/sense-voice-int8.onnx"
    const val TOKENS_URL = "https://430033.xyz/rimi/models/sense-voice-tokens.txt"
    const val MODEL_SHA256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
    const val TOKENS_SHA256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"
    const val MODEL_BYTES = 239_233_841L
    const val TOKENS_BYTES = 315_894L

    private val lock = Any()
    private var recognizer: OfflineRecognizer? = null

    /**
     * 兜底策略（纯函数，便于单测）：云端失败/空结果 且 模型已装 且 开关开着。
     */
    fun shouldFallback(cloudFailed: Boolean, installed: Boolean, enabled: Boolean): Boolean =
        cloudFailed && installed && enabled

    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }

    /** 云端失败时是否自动改用本机模型（默认开；设置页可关）。 */
    var fallbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_FALLBACK, true)
        set(value) = prefs.edit().putBoolean(KEY_FALLBACK, value).apply()

    fun dir(): File = File(appContext.filesDir, DIR_NAME)

    fun modelFile(): File = File(dir(), MODEL_FILE)

    fun tokensFile(): File = File(dir(), TOKENS_FILE)

    /** 模型是否已装好（两个文件都在且大小与官方发布件一致）。 */
    fun isInstalled(): Boolean {
        val dir = dir()
        if (!File(dir, MODEL_FILE).isFile || !File(dir, TOKENS_FILE).isFile) return false
        // 239MB 的远端发布件字节数固定；大小不符（半截下载/被替换）视为未安装
        // （避免在 JNI 里才失败，或在磁盘上长期挂着一个坏模型）。
        return File(dir, MODEL_FILE).length() == MODEL_BYTES &&
            File(dir, TOKENS_FILE).length() == TOKENS_BYTES
    }

    @Synchronized
    fun release() {
        recognizer?.let { runCatching { it.release() } }
        recognizer = null
    }

    private fun getRecognizer(): OfflineRecognizer {
        recognizer?.let { return it }
        val dir = dir()
        val config =
            OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig =
                    OfflineModelConfig(
                        senseVoice =
                            OfflineSenseVoiceModelConfig(
                                model = File(dir, MODEL_FILE).absolutePath,
                                language = "zh",
                                useInverseTextNormalization = true,
                            ),
                        tokens = File(dir, TOKENS_FILE).absolutePath,
                        numThreads = 2,
                        debug = false,
                        provider = "cpu",
                    ),
                decodingMethod = "greedy_search",
            )
        // 传 null 的 assetManager → sherpa-onnx 走 newFromFile（按绝对路径读 filesDir 的模型）
        val rec = OfflineRecognizer(null, config)
        recognizer = rec
        return rec
    }

    /**
     * 用本机模型转写一段 WAV（16k 单声道 PCM16，Recorder 的产物）。
     *
     * @return 识别文本（可能为空串）；模型未装/音频非法/引擎异常时抛异常，调用方自行降级。
     */
    fun transcribe(wav: ByteArray): String {
        require(isInstalled()) { "离线语音模型未安装" }
        val parsed = WavPcm.parse(wav)
        if (parsed.samples.isEmpty()) return ""
        synchronized(lock) {
            val rec = getRecognizer()
            val stream = rec.createStream()
            return try {
                stream.acceptWaveform(parsed.samples, parsed.sampleRate)
                rec.decode(stream)
                rec.getResult(stream).text.trim()
            } finally {
                runCatching { stream.release() }
            }
        }
    }

    /**
     * 下载模型（先 tokens 后模型，均校验 sha256）。
     *
     * @param onProgress (已下载字节, 总字节) —— 当前文件；tokens 阶段 total 较小，UI 可显示百分比
     */
    suspend fun download(onProgress: (Long, Long) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            val d = dir().also { it.mkdirs() }
            downloadFile(TOKENS_URL, File(d, TOKENS_FILE), TOKENS_SHA256, TOKENS_BYTES, null)
            downloadFile(MODEL_URL, File(d, MODEL_FILE), MODEL_SHA256, MODEL_BYTES, onProgress)
            release()
            check(isInstalled()) { "模型文件校验失败" }
            Timber.i("%s offline model installed", TAG)
        }

    /** 删除离线模型（不影响云端转写）。 */
    fun delete(): Boolean {
        release()
        val d = dir()
        val files = listOf(File(d, MODEL_FILE), File(d, TOKENS_FILE))
        var ok = true
        files.forEach { f ->
            if (f.exists() && !f.delete()) ok = false
        }
        d.listFiles()?.forEach { it.delete() }
        return ok
    }

    private fun downloadFile(
        url: String,
        dst: File,
        sha256: String,
        expectBytes: Long,
        onProgress: ((Long, Long) -> Unit)?,
    ) {
        val part = File(dst.parentFile, dst.name + ".part")
        var lastReport = 0L
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("下载失败 HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectBytes
            if (total != expectBytes) {
                throw IOException("模型大小不符（服务器 $total，期望 $expectBytes）—— 可能是镜像/发布件变了")
            }
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (onProgress != null && done - lastReport >= 512 * 1024) {
                            lastReport = done
                            onProgress(done, total)
                        }
                    }
                    output.flush()
                }
            }
            onProgress?.invoke(done, total)
            if (done != expectBytes) {
                part.delete()
                throw IOException("下载不完整（$done / $expectBytes 字节）")
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(sha256, ignoreCase = true)) {
                part.delete()
                throw IOException("sha256 校验失败（$actual）")
            }
            if (dst.exists()) dst.delete()
            if (!part.renameTo(dst)) {
                part.delete()
                throw IOException("无法写入 ${dst.name}")
            }
        } finally {
            conn.disconnect()
            if (part.exists()) part.delete()
        }
    }
}

/**
 * 极简 WAV 解析（16-bit PCM）。Recorder 产出 44 字节头 + PCM；这里按 chunk 正规解析，
 * 兼容服务端/外部工具拼出来的 WAV。纯 JVM 代码，便于单测。
 */
object WavPcm {
    data class Parsed(val samples: FloatArray, val sampleRate: Int)

    fun parse(wav: ByteArray): Parsed {
        require(wav.size >= 44) { "音频太短" }
        require(String(wav, 0, 4, Charsets.US_ASCII) == "RIFF" && String(wav, 8, 4, Charsets.US_ASCII) == "WAVE") {
            "不是 WAV 数据"
        }
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var sampleRate = 16000
        var channels = 1
        var bits = 16
        var dataOffset = -1
        var dataLen = 0
        while (pos + 8 <= wav.size) {
            val id = String(wav, pos, 4, Charsets.US_ASCII)
            val size = buf.getInt(pos + 4)
            val body = pos + 8
            if (size < 0 || body + size > wav.size + 1) {
                // 截断/损坏的 chunk，停止解析（data 已找到就用已找到的）
                break
            }
            when (id) {
                "fmt " -> {
                    channels = (buf.getShort(body + 2).toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = buf.getInt(body + 4)
                    bits = buf.getShort(body + 14).toInt() and 0xFFFF
                }

                "data" -> {
                    dataOffset = body
                    dataLen = minOf(size, wav.size - body)
                    break
                }
            }
            pos = body + size + (size and 1)
        }
        require(dataOffset >= 0 && dataLen > 0) { "WAV 缺少 data 块" }
        require(bits == 16) { "只支持 16-bit PCM（当前 ${bits}bit）" }
        val frames = dataLen / (2 * channels)
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            out[i] = buf.getShort(dataOffset + i * 2 * channels).toFloat() / 32768f
        }
        return Parsed(out, sampleRate)
    }
}
