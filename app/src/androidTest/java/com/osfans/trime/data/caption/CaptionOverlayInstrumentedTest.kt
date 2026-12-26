/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.osfans.trime.data.rimi.RimiOfflineAsr
import com.osfans.trime.ui.caption.CaptionOverlayService
import com.osfans.trime.ui.caption.LiveCaptionsActivity
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 悬浮字幕设备级验收（P2-6 通话/任意界面悬浮字幕，2026-12-26）：
 * 真服务启动 → 前台通知 + TYPE_APPLICATION_OVERLAY 悬浮窗出现在 WindowManager → 停止后消失。
 *
 * 前置（同离线语音测试，由验收脚本 adb 推送到外部私有目录）：
 *   sense-voice-int8.onnx / sense-voice-tokens.txt
 * 悬浮窗/录音权限由测试自己用 shell 授予（appops SYSTEM_ALERT_WINDOW / pm grant RECORD_AUDIO）。
 * 没推模型时跳过（不阻断 CI）。模拟器 x86_64 可跑。
 */
@RunWith(AndroidJUnit4::class)
class CaptionOverlayInstrumentedTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()

    private fun shell(cmd: String): String {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    private fun waitUntil(
        timeoutMs: Long,
        cond: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(100)
        }
        return cond()
    }

    @Test
    fun floatingCaptionWindowShowsAndStops() {
        val ctx = inst.targetContext
        val ext = ctx.getExternalFilesDir(null) ?: return
        val modelSrc = File(ext, RimiOfflineAsr.MODEL_FILE)
        val tokensSrc = File(ext, RimiOfflineAsr.TOKENS_FILE)
        assumeTrue("未推送离线模型，跳过", modelSrc.isFile && tokensSrc.isFile)
        if (!RimiOfflineAsr.isInstalled()) {
            val dir = RimiOfflineAsr.dir().also { it.mkdirs() }
            modelSrc.copyTo(File(dir, RimiOfflineAsr.MODEL_FILE), overwrite = true)
            tokensSrc.copyTo(File(dir, RimiOfflineAsr.TOKENS_FILE), overwrite = true)
        }
        assertTrue("离线模型安装校验失败", RimiOfflineAsr.isInstalled())

        val pkg = ctx.packageName
        shell("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        shell("pm grant $pkg android.permission.RECORD_AUDIO")
        assertTrue("悬浮窗权限未授予", CaptionOverlayService.hasOverlayPermission(ctx))
        assertTrue("录音权限未授予", CaptionOverlayService.hasAudioPermission(ctx))

        // 先把 Activity 拉到前台再起服务（Android 14+ 禁止后台启动 microphone 前台服务）
        val activity =
            inst.startActivitySync(
                Intent(ctx, LiveCaptionsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        val marker = CaptionOverlayService.OVERLAY_WINDOW_TITLE
        try {
            CaptionOverlayService.start(ctx)
            val running = waitUntil(20_000) { CaptionOverlayService.isRunning }
            Log.i("CaptionOverlayTest", "isRunning=$running")
            assertTrue("悬浮字幕服务未运行（模型/权限/前台服务被拒）", running)

            val dump = shell("dumpsys window windows")
            Log.i(
                "CaptionOverlayTest",
                "windowDump hasMarker=${dump.contains(marker)} hasOverlayType=${dump.contains("APPLICATION_OVERLAY")}",
            )
            assertTrue(
                "悬浮窗未出现在 WindowManager（dump 无 $marker）",
                dump.contains(marker),
            )
        } finally {
            CaptionOverlayService.stop(ctx)
            runCatching { activity.finish() }
        }
        assertTrue("停止后服务仍在运行", waitUntil(10_000) { !CaptionOverlayService.isRunning })
        val after = waitUntil(10_000) { !shell("dumpsys window windows").contains(marker) }
        Log.i("CaptionOverlayTest", "windowRemoved=$after")
        assertTrue("停止后悬浮窗仍留在屏幕上", after)
    }

    private fun findText(
        v: android.view.View,
        text: String,
    ): android.view.View? {
        if (v is android.widget.TextView && v.text?.toString() == text) return v
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                findText(v.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }

    /**
     * UI 路径：字幕页「悬浮」按钮 → 停本页录音 → 起悬浮服务 → 悬浮窗出现在 WindowManager，
     * 并留一张截图（外部私有目录 caption_overlay_ui.png）供人工核对悬浮条外观。
     */
    @Test
    fun floatingButtonInLiveCaptionsStartsOverlay() {
        val ctx = inst.targetContext
        val ext = ctx.getExternalFilesDir(null) ?: return
        val modelSrc = File(ext, RimiOfflineAsr.MODEL_FILE)
        val tokensSrc = File(ext, RimiOfflineAsr.TOKENS_FILE)
        assumeTrue("未推送离线模型，跳过", modelSrc.isFile && tokensSrc.isFile)
        if (!RimiOfflineAsr.isInstalled()) {
            val dir = RimiOfflineAsr.dir().also { it.mkdirs() }
            modelSrc.copyTo(File(dir, RimiOfflineAsr.MODEL_FILE), overwrite = true)
            tokensSrc.copyTo(File(dir, RimiOfflineAsr.TOKENS_FILE), overwrite = true)
        }
        assertTrue("离线模型安装校验失败", RimiOfflineAsr.isInstalled())
        val pkg = ctx.packageName
        shell("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        shell("pm grant $pkg android.permission.RECORD_AUDIO")

        val activity =
            inst.startActivitySync(
                Intent(ctx, LiveCaptionsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        val marker = CaptionOverlayService.OVERLAY_WINDOW_TITLE
        try {
            val label = ctx.getString(com.osfans.trime.R.string.captions_overlay_btn)
            var button: android.view.View? = null
            inst.runOnMainSync {
                button = activity.window.decorView.let { findText(it, label) }
                button?.performClick()
            }
            Log.i("CaptionOverlayTest", "buttonFound=${button != null} label=$label")
            assertTrue("字幕页没找到「$label」悬浮按钮", button != null)
            val running = waitUntil(20_000) { CaptionOverlayService.isRunning }
            assertTrue("点「$label」后悬浮字幕服务未运行", running)
            val dump = shell("dumpsys window windows")
            assertTrue("点「$label」后悬浮窗未出现在 WindowManager", dump.contains(marker))
            val shot = inst.uiAutomation.takeScreenshot()
            if (shot != null) {
                val out = File(ext, "caption_overlay_ui.png")
                out.outputStream().use { os -> shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, os) }
                Log.i("CaptionOverlayTest", "screenshot=${out.absolutePath} ${shot.width}x${shot.height}")
            }
        } finally {
            CaptionOverlayService.stop(ctx)
            runCatching { activity.finish() }
        }
        assertTrue("停止后服务仍在运行", waitUntil(10_000) { !CaptionOverlayService.isRunning })
        assertTrue(
            "停止后悬浮窗仍留在屏幕上",
            waitUntil(10_000) { !shell("dumpsys window windows").contains(marker) },
        )
    }
}
