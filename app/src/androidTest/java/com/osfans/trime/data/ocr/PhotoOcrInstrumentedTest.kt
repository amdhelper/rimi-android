/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 拍照识字设备级验收（P2-6）：真实 Bitmap → PNG → FileProvider Uri →
 * decodeUri + 版面分析 +（arm 真机）PP-OCRv5 推理。
 *
 * x86/x86_64 模拟器没有 libyuyanwriting.so（上游只给 arm）：断言流程走通、
 * 检出 >=2 行并优雅降级为 ERROR_ENGINE；arm 真机断言真正识别出文字。
 */
@RunWith(AndroidJUnit4::class)
class PhotoOcrInstrumentedTest {
    @Test
    fun readsTwoLinesFromBitmapFile() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bmp = Bitmap.createBitmap(900, 400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 72f
            }
        canvas.drawText("你好世界", 40f, 120f, paint)
        canvas.drawText("拍照识字测试", 40f, 260f, paint)

        val file = File(ctx.cacheDir, "photo_ocr_instrumented.png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)

        val result = runBlocking { PhotoOcrRecognizer.recognizeUri(ctx, uri) }
        Log.i(
            "PhotoOcrAiTest",
            "detected=${result.detectedLines} lines=${result.lines} error=${result.error} ms=${result.elapsedMs}",
        )
        assertTrue("版面分析应检出至少 2 行，实际 ${result.detectedLines}", result.detectedLines >= 2)
        if (result.error == null) {
            assertTrue("识别结果为空", result.lines.isNotEmpty())
            val joined = result.lines.joinToString("")
            assertTrue("识别结果过短：$joined", joined.length >= 4)
        } else {
            assertEquals(PhotoOcrRecognizer.ERROR_ENGINE, result.error)
        }
        file.delete()
    }
}
