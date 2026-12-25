/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import com.yuyan.imemodule.handwriting.internal.Predictor
import com.yuyan.inputmethod.core.HandWriting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 拍照识字引擎（P2-6，2026-12-26）：图片 → 版面分析 → 复用雨燕 PP-OCRv5 单行识别模型。
 *
 * 完全离线、不新增权限、不新增模型资产：rec.nb（16.7MB）与字典就是手写输入在用
 * 的那一份（assets/hw/），这里单独创建一个 Predictor 实例（chineseOnly=false，
 * 保留拉丁/数字/标点——手写实例约束汉字，不能共用）。
 *
 * 引擎在 x86/x86_64 模拟器上没有预编译 so（上游只给 arm），ensureModel 返回 false，
 * 窗口显示「识别引擎不可用」；真机 arm 正常。
 */
object PhotoOcrRecognizer {
    /** 分析前把图片长边压到这个尺寸（版面分析 O(W×H)，也防大图 OOM）。 */
    const val MAX_SIDE = 1600

    const val ERROR_ENGINE = "engine"
    const val ERROR_DECODE = "decode"

    data class Result(
        val lines: List<String>,
        val elapsedMs: Long,
        /** 版面分析出的行数（引擎不可用时也给出，便于取证/单测）。 */
        val detectedLines: Int = 0,
        /** null = 成功；[ERROR_ENGINE]/[ERROR_DECODE] = 失败原因。 */
        val error: String? = null,
    )

    private var predictor: Predictor? = null
    private var loadFailed = false
    private val inferLock = Any()

    private val cpuThreads: Int by lazy {
        val cores = Runtime.getRuntime().availableProcessors()
        when {
            cores >= 6 -> 4
            cores >= 4 -> 3
            else -> 2
        }
    }

    val isReady: Boolean get() = predictor?.isReady() == true

    /** 拷贝模型（如需）并加载推理引擎；失败只记一次，不反复重试。 */
    @Synchronized
    fun ensureModel(context: Context): Boolean {
        predictor?.let { if (it.isReady()) return true }
        if (loadFailed) return false
        val ctx = context.applicationContext
        if (!HandWriting.isAvailable()) {
            loadFailed = true
            return false
        }
        val model = Predictor.materializeModel(ctx)
        if (model == null || model.length() < 100 * 1024) {
            loadFailed = true
            return false
        }
        return try {
            val p = Predictor(ctx, cpuThreads, HandWriting.POWER_MODE_HIGH)
            // OCR 要保留拉丁/数字/标点（与手写只收汉字不同）。
            p.chineseOnly = false
            val ok = p.load()
            if (ok) {
                predictor = p
                Timber.i("Photo OCR engine ready (Paddle-Lite + PP-OCRv5 rec)")
            } else {
                loadFailed = true
            }
            ok
        } catch (t: Throwable) {
            Timber.e(t, "Photo OCR engine load failed")
            loadFailed = true
            false
        }
    }

    /** 读取图片 Uri（相册/相机 FileProvider）并识别。IO 线程调用。 */
    suspend fun recognizeUri(
        context: Context,
        uri: Uri,
    ): Result = withContext(Dispatchers.IO) {
        val bitmap = decodeUri(context, uri)
        if (bitmap == null) {
            Result(emptyList(), 0, 0, ERROR_DECODE)
        } else {
            try {
                recognizeBitmap(context, bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    /** 解码图片（按长边 <= MAX_SIDE 采样，防大图 OOM）。 */
    fun decodeUri(
        context: Context,
        uri: Uri,
    ): Bitmap? = try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / (sample * 2) >= MAX_SIDE) sample *= 2
        val opts =
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val decoded =
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
        val scaled = scaleDown(decoded)
        if (scaled !== decoded) decoded.recycle()
        scaled
    } catch (t: Throwable) {
        Timber.w(t, "Photo OCR decode failed")
        null
    }

    /** 识别一张已解码的图片；返回按行文本（空行已去）。 */
    fun recognizeBitmap(
        context: Context,
        bitmap: Bitmap,
    ): Result {
        val t0 = SystemClock.elapsedRealtime()
        val scaled = scaleDown(bitmap)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== bitmap) scaled.recycle()

        val analysis = PhotoOcrLayout.analyze(pixels, w, h)
        val detected = analysis.lines.size
        if (detected == 0) return Result(emptyList(), elapsed(t0), 0)
        if (!ensureModel(context)) {
            return Result(emptyList(), elapsed(t0), detected, ERROR_ENGINE)
        }
        val p = predictor ?: return Result(emptyList(), elapsed(t0), detected, ERROR_ENGINE)

        val out = ArrayList<String>()
        var chunks = 0
        synchronized(inferLock) {
            for (line in analysis.lines) {
                val sb = StringBuilder()
                for (chunk in line.chunks) {
                    val input = PhotoOcrPreprocessor.renderChunk(analysis.mask, chunk) ?: continue
                    chunks++
                    val text =
                        try {
                            p.predict(input).firstOrNull()?.text?.trim().orEmpty()
                        } catch (t: Throwable) {
                            Timber.w(t, "Photo OCR infer failed on chunk")
                            ""
                        }
                    if (text.isNotEmpty()) sb.append(text)
                }
                val lineText = sb.toString().trim()
                if (lineText.isNotEmpty()) out.add(lineText)
            }
        }
        // release 的 Timber 只放行 INFO+（同手写取证约定）。
        Timber.i("ocr: lines=%d chunks=%d read=%d ms=%d", detected, chunks, out.size, elapsed(t0))
        return Result(out, elapsed(t0), detected)
    }

    /** 长边超过 MAX_SIDE 就等比缩小；未超则原样返回（调用方判断是否新分配）。 */
    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= MAX_SIDE) return bitmap
        val ratio = MAX_SIDE.toFloat() / maxSide
        val w = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        return scaled
    }

    private fun elapsed(t0: Long): Long = SystemClock.elapsedRealtime() - t0
}
