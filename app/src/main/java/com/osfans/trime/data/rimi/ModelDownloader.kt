/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 离线模型下载器（P1-4 离线语音 / P2-6 声纹共用）：流式下载 → 字节数校验 → sha256 校验 → 原子改名。
 *
 * 任何一步失败都删除 `.part`，不在磁盘上留下半截/被替换的模型文件。
 * 大小不符（服务器返回的 content-length != 官方发布件字节数）在建连后立即拒绝，
 * 避免把一份变了的远端文件整份下完才发现不对。
 */
object ModelDownloader {
    fun fetch(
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
