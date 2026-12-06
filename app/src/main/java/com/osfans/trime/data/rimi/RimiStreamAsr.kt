/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 流式听写端点推导（纯逻辑，可单测）。
 *
 * 与桌面 rimi_voice._stream_candidates 同口径：把配置的 server（https://1230611.xyz）
 * 映射成 wss://host/asr/stream；主站是井的默认域名时追加 BWG 直连兜底（443 已证可达，
 * 8443 备用）——CF 被墙时流式不至于整段失效。
 */
object RimiStreamEndpoints {
    private const val PATH = "/asr/stream"

    fun derive(server: String): List<String> {
        val base = server.trim().trimEnd('/')
        if (base.isEmpty()) return emptyList()
        val isHttps = base.startsWith("https://", ignoreCase = true)
        val scheme = if (isHttps) "wss" else "ws"
        val hostPart = base.substringAfter("://").substringBefore('/')
        val out = mutableListOf("$scheme://$hostPart$PATH")
        val host = hostPart.substringBefore(':').lowercase(Locale.ROOT)
        if (host == "1230611.xyz") {
            out += "wss://bwg.1230611.xyz$PATH"
            out += "wss://bwg.1230611.xyz:8443$PATH"
        }
        return out
    }
}

/**
 * 井流式听写客户端（Android，2026-12-06）。
 *
 * 服务端 = pve-193 `wumi-asr-stream`（FunASR paraformer-streaming 2pass）：
 *   C->S {"type":"start","req_id":...} → S->C {"type":"ready"}
 *   C->S <binary PCM16/16k/mono>（任意分片，服务端自行攒 600ms）
 *   C->S {"type":"stop"} → S->C {"type":"final","text":...}
 *   S->C {"type":"partial"|"segment","text":"整场累计草稿"}
 *
 * 铁律（skill wumi-streaming-dictation）：
 * - 草稿只展示，永远整段替换；不落库、不上屏、不计入词库学习；
 * - 终稿仍走 RimiCloud.transcribe（paraformer-large 整段）——流式只是让用户边说边看见字；
 * - 连不上/超时/报错一律静默降级：start 返回 false、stop 返回已收到的草稿或 null，
 *   调用方无缝走原整段路径（录音文件始终在，零丢失）。
 */
class RimiStreamAsr(
    private val onPartial: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client =
        OkHttpClient
            .Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // WS 长连接不设读超时，靠 ping 保活
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

    private val lock = Any()
    private val pending = ArrayList<ByteArray>()
    private var pendingBytes = 0
    private var socket: WebSocket? = null
    private var readyLatch: CountDownLatch = CountDownLatch(1)
    private var finalLatch: CountDownLatch = CountDownLatch(1)
    private var readyOk = false
    private var failed = false
    private var closed = false
    private var lastText = ""
    private var finalText: String? = null
    private var reqSeq = 0

    /** 建连并等 ready；失败依次尝试兜底端点，全失败返回 false（调用方走整段离线）。 */
    suspend fun start(): Boolean =
        withContext(Dispatchers.IO) {
            var token = ""
            try {
                token = RimiCloud.ensureToken()
            } catch (e: Exception) {
                Timber.w(e, "stream: no token")
            }
            for (url in RimiStreamEndpoints.derive(RimiCloud.server)) {
                resetAttempt()
                val ok = connectOnce(url, token)
                if (!ok) continue
                if (readyLatch.await(6, TimeUnit.SECONDS) && readyOk && !failed) return@withContext true
                closeQuietly()
            }
            // 首次全候选失败：可能是 JWT 过期（握手 401）→ 用本地 seed 静默重登再试一轮
            try {
                token = RimiCloud.ensureToken(force = true)
                val url = RimiStreamEndpoints.derive(RimiCloud.server).firstOrNull() ?: return@withContext false
                resetAttempt()
                if (connectOnce(url, token) && readyLatch.await(6, TimeUnit.SECONDS) && readyOk && !failed) {
                    return@withContext true
                }
            } catch (e: Exception) {
                Timber.w(e, "stream: relogin failed")
            }
            closeQuietly()
            false
        }

    /** 录音分片入口：握手期缓冲，ready 后按序补发（不丢开头几个字）。 */
    fun addPcm(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        synchronized(lock) {
            if (closed) return
            val ws = socket
            if (readyOk && ws != null && !failed) {
                if (!ws.send(chunk.toByteString())) failed = true
                return
            }
            if (pendingBytes + chunk.size <= MAX_PENDING_BYTES) {
                pending += chunk
                pendingBytes += chunk.size
            }
        }
    }

    /** 松手收尾：等服务端 final（超时/失败返回已收到的最后草稿，绝不丢话）。 */
    fun stop(timeoutMs: Long = 3000): String? {
        val latch: CountDownLatch
        val shouldStop: Boolean
        synchronized(lock) {
            if (closed) return finalText ?: lastText.ifEmpty { null }
            shouldStop = readyOk && !failed
            latch = finalLatch
        }
        // ⚠️ 绝不能在持锁时 await：onMessage("final") 要先拿同一把锁写 finalText → 死锁
        if (shouldStop) {
            socket?.send("{\"type\":\"stop\"}")
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        }
        closeQuietly()
        synchronized(lock) { return finalText ?: lastText.ifEmpty { null } }
    }

    /** 取消（键盘收起/用户取消）：通知服务端丢弃整场。 */
    fun cancel() {
        socket?.send("{\"type\":\"cancel\"}")
        closeQuietly()
    }

    // ---------------- 内部 ----------------

    private fun resetAttempt() {
        synchronized(lock) {
            readyLatch = CountDownLatch(1)
            finalLatch = CountDownLatch(1)
            readyOk = false
            failed = false
            closed = false
            lastText = ""
            finalText = null
            reqSeq += 1
        }
    }

    private fun connectOnce(url: String, token: String): Boolean {
        val req =
            Request
                .Builder()
                .url(url)
                .header("X-Wumi-Client", "rimi-ime")
                .apply { if (token.isNotEmpty()) header("Authorization", "Bearer $token") }
                .build()
        return try {
            socket = client.newWebSocket(req, listener)
            true
        } catch (e: Exception) {
            Timber.w(e, "stream: connect failed $url")
            false
        }
    }

    private val listener =
        object : WebSocketListener() {
            override fun onOpen(
                webSocket: WebSocket,
                response: Response,
            ) {
                webSocket.send("{\"type\":\"start\",\"req_id\":\"rimi-$reqSeq\",\"sample_rate\":16000,\"format\":\"pcm16\"}")
            }

            override fun onMessage(
                webSocket: WebSocket,
                text: String,
            ) {
                handle(text)
            }

            override fun onFailure(
                webSocket: WebSocket,
                t: Throwable,
                response: Response?,
            ) {
                Timber.w(t, "stream: socket failure")
                synchronized(lock) {
                    if (!readyOk) failed = true
                }
                readyLatch.countDown()
                finalLatch.countDown()
            }

            override fun onClosed(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                readyLatch.countDown()
                finalLatch.countDown()
            }
        }

    private fun handle(text: String) {
        val obj =
            runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "ready" -> {
                synchronized(lock) {
                    readyOk = true
                    val queued = pending.toList()
                    pending.clear()
                    pendingBytes = 0
                    val ws = socket
                    for (chunk in queued) {
                        if (ws == null || !ws.send(chunk.toByteString())) {
                            failed = true
                            break
                        }
                    }
                }
                readyLatch.countDown()
            }
            "partial", "segment" -> {
                val t = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (t.isNotEmpty()) {
                    synchronized(lock) { lastText = t }
                    onPartial(t)
                }
            }
            "final" -> {
                val t = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                synchronized(lock) {
                    if (t.isNotEmpty()) lastText = t
                    finalText = lastText.ifEmpty { null }
                }
                finalLatch.countDown()
            }
            "error" -> {
                Timber.w("stream: server error %s", obj["code"]?.jsonPrimitive?.contentOrNull)
                synchronized(lock) { failed = true }
                readyLatch.countDown()
                finalLatch.countDown()
            }
        }
    }

    private fun closeQuietly() {
        synchronized(lock) {
            if (closed) return
            closed = true
            readyOk = false
        }
        runCatching { socket?.close(1000, null) }
        socket = null
    }

    private companion object {
        const val MAX_PENDING_BYTES = 2 * 1024 * 1024 // 60s PCM16/16k
    }
}
