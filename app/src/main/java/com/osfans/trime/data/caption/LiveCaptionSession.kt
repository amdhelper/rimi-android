/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.osfans.trime.data.rimi.RimiOfflineAsr
import timber.log.Timber
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * 实时字幕会话（P2-6，2026-12-26）：常驻录音 → VAD 分段 → 离线 SenseVoice 转写 → 大字幕。
 *
 * 线程模型：
 * - reader 线程：AudioRecord（16k 单声道 PCM16，VOICE_RECOGNITION）→ [CaptionVad]（装了 Silero 模型
 *   且开关开着用 [RimiVad] 神经网络 VAD，否则能量 [VadSegmenter]；创建/运行异常自动退回能量 VAD）→
 *   每收一段提交给 worker；
 * - worker 单线程：WAV 编码 → [RimiOfflineAsr.transcribe]（SenseVoice int8，离线）→
 *   人名匹配 → 回调主线程。
 * 转写在 worker 里做，录音线程不停，句子不会因为识别慢而丢。
 *
 * 依赖离线语音模型（239MB，设置页按需下载）；未安装时 start() 返回 false 并报 ERROR，
 * 由 UI 引导下载。声纹分说话人（CAM++，P2-6，2026-12-26）：装了声纹模型且开关开着时，
 * 每句语音再算一次声纹嵌入 → [SpeakerClusterer] 在线聚类 → CaptionLine.speaker 编号；
 * 声纹模型缺失/提取失败一律降级 speaker=-1（不影响字幕本身）。通话悬浮字幕留作后续。
 */
class LiveCaptionSession(
    private val onStatus: (Status) -> Unit,
    private val onCaption: (CaptionLine) -> Unit,
) {
    enum class Status { STARTING, LISTENING, RECOGNIZING, ERROR, STOPPED }

    data class CaptionLine(
        val text: String,
        val matchedNames: List<String>,
        /** 说话人编号（0 起）；-1 = 不分说话人（模型没装/开关关了/提取失败）。 */
        val speaker: Int = -1,
    )

    private val clusterer = SpeakerClusterer()

    private val main = Handler(Looper.getMainLooper())
    private var worker =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "rimi-caption-asr").apply { isDaemon = true }
        }

    @Volatile
    private var running = false
    private var record: AudioRecord? = null
    private var reader: Thread? = null
    private var vad: CaptionVad? = null

    val isRunning: Boolean get() = running

    /** 启动监听；模型未装/录音初始化失败返回 false（状态已回调）。 */
    fun start(): Boolean {
        if (running) return true
        if (!RimiOfflineAsr.isInstalled()) {
            postStatus(Status.ERROR)
            return false
        }
        postStatus(Status.STARTING)
        val minBuf =
            AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        if (minBuf <= 0) {
            postStatus(Status.ERROR)
            return false
        }
        val ar =
            try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf * 2, 8192),
                )
            } catch (t: Throwable) {
                Timber.w(t, "caption AudioRecord create failed")
                postStatus(Status.ERROR)
                return false
            }
        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { ar.release() }
            postStatus(Status.ERROR)
            return false
        }
        try {
            ar.startRecording()
        } catch (t: Throwable) {
            Timber.w(t, "caption AudioRecord start failed")
            runCatching { ar.release() }
            postStatus(Status.ERROR)
            return false
        }
        record = ar
        running = true
        clusterer.reset()
        val segmenter = createVad()
        vad = segmenter
        postStatus(Status.LISTENING)
        reader =
            Thread(
                {
                    val buf = ShortArray(SAMPLE_RATE / 50) // 20ms
                    var seg: CaptionVad = segmenter
                    try {
                        while (running) {
                            val n = ar.read(buf, 0, buf.size)
                            if (n > 0) {
                                try {
                                    seg.feed(buf, n).forEach { s -> submit(s) }
                                } catch (t: Throwable) {
                                    if (seg is VadSegmenter) throw t
                                    // 神经网络 VAD 运行期出错：当场退回能量 VAD，字幕不中断
                                    Timber.w(t, "caption silero vad feed failed, fallback to energy")
                                    runCatching { seg.release() }
                                    seg = VadSegmenter()
                                    vad = seg
                                }
                            } else if (n < 0) {
                                break
                            }
                        }
                    } catch (t: Throwable) {
                        Timber.w(t, "caption reader failed")
                        if (running) postStatus(Status.ERROR)
                    }
                },
                "rimi-caption-reader",
            ).also { it.start() }
        return true
    }

    /** 选 VAD：装了 Silero 模型且开关开着 → 神经网络 VAD；未装/创建失败 → 能量 VAD 兜底。 */
    private fun createVad(): CaptionVad {
        if (RimiVad.shouldUseSilero(CaptionPrefs.sileroVad, RimiVad.isInstalled())) {
            try {
                val s = RimiVad.createSegmenter()
                Timber.i("caption vad: silero")
                return s
            } catch (t: Throwable) {
                Timber.w(t, "caption silero vad create failed, fallback to energy")
            }
        }
        return VadSegmenter()
    }

    /** 停止监听：收尾当前语音段并等 worker 队列跑完（会话一次性，重启请新建实例）。 */
    fun stop() {
        if (!running) return
        running = false
        val ar = record
        runCatching { ar?.stop() }
        runCatching { reader?.join(1500) }
        runCatching { ar?.release() }
        record = null
        reader = null
        val rest = runCatching { vad?.flush() }.getOrNull()
        runCatching { vad?.release() }
        vad = null
        if (rest != null) submit(rest)
        runCatching { worker.shutdown() }
        postStatus(Status.STOPPED)
    }

    private fun submit(samples: ShortArray) {
        val wav = PcmWav.encode(samples, SAMPLE_RATE)
        postStatus(Status.RECOGNIZING)
        try {
            worker.execute {
                val speaker =
                    try {
                        if (CaptionPrefs.diarize && RimiSpeaker.isInstalled()) {
                            val emb = RimiSpeaker.embed(samples, SAMPLE_RATE)
                            clusterer.assign(emb)
                        } else {
                            -1
                        }
                    } catch (t: Throwable) {
                        Timber.w(t, "caption speaker embed failed")
                        -1
                    }
                val text =
                    try {
                        RimiOfflineAsr.transcribe(wav).trim()
                    } catch (t: Throwable) {
                        Timber.w(t, "caption transcribe failed")
                        ""
                    }
                if (running) postStatus(Status.LISTENING)
                if (text.isNotEmpty()) {
                    val matched = CaptionNameMatcher.match(text, CaptionPrefs.names())
                    main.post { onCaption(CaptionLine(text, matched, speaker)) }
                }
            }
        } catch (t: Throwable) {
            Timber.w(t, "caption submit failed")
        }
    }

    private fun postStatus(s: Status) {
        main.post { onStatus(s) }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}
