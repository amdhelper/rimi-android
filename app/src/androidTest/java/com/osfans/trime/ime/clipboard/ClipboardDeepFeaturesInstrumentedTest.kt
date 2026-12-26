/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.osfans.trime.data.db.ClipboardHelper
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.ui.clipboard.ClipboardSearchActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 剪贴板深功能设备级验收（0.1.35，模拟器可跑）：
 * 1. 搜索页：真实 ClipboardHelper 数据库 → 拼音首字母筛选 → 点结果写进 ClipboardSearchBridge。
 * 2. 短信验证码自动复制：真广播链路（测试里只等待，宿主侧用 `adb emu sms send` 发短信）→
 *    剪贴板只剩数字。
 */
@RunWith(AndroidJUnit4::class)
class ClipboardDeepFeaturesInstrumentedTest {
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
            Thread.sleep(150)
        }
        return cond()
    }

    private fun texts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out.add(v.text?.toString().orEmpty())
            if (v is ViewGroup) (0 until v.childCount).forEach { walk(v.getChildAt(it)) }
        }
        walk(root)
        return out
    }

    private fun findView(
        root: View,
        pred: (View) -> Boolean,
    ): View? {
        if (pred(root)) return root
        if (root is ViewGroup) {
            (0 until root.childCount).forEach { i ->
                findView(root.getChildAt(i), pred)?.let { return it }
            }
        }
        return null
    }

    @Test
    fun clipboardSearchFiltersByPinyinAndQueuesPaste() {
        val ctx = inst.targetContext
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val marker = "微信公众号文章${System.currentTimeMillis() % 100000}"

        // Android 10+ 后台读不到剪贴板：先把本应用 Activity 拉到前台再写剪贴板，
        // 否则 ClipboardHelper 的监听读到 null，不会落库。
        val warm =
            inst.startActivitySync(
                Intent(ctx, ClipboardSearchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        inst.runOnMainSync { cm.setPrimaryClip(ClipData.newPlainText("t", marker)) }
        var err = ""
        val inserted =
            waitUntil(10_000) {
                try {
                    runBlocking { ClipboardHelper.allBeansList().any { it.text == marker } }
                } catch (e: Throwable) {
                    err = e.toString()
                    false
                }
            }
        val clipNow = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
        assertTrue(
            "剪贴板条目未落库 err=$err clipNow=$clipNow listening=${AppPrefs.defaultInstance().clipboard.clipboardListening.getValue()} lastBean=${ClipboardHelper.lastBean?.text}",
            inserted,
        )
        inst.runOnMainSync { warm.finish() }
        waitUntil(5_000) { warm.isFinishing }
        Thread.sleep(500)

        val activity =
            inst.startActivitySync(
                Intent(ctx, ClipboardSearchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        val edit = findView(activity.window.decorView) { it is EditText } as? EditText
        assertTrue("找不到搜索输入框", edit != null)
        assertTrue(
            "输入框不是 .ascii 目标（拼音直出需要 VISIBLE_PASSWORD 变体）",
            (edit!!.inputType and android.text.InputType.TYPE_MASK_VARIATION) ==
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        )

        // 拼音首字母 wx → 命中文案（拼音表从 assets/shared/cn_dicts/8105.dict.yaml 载入）
        inst.runOnMainSync { edit.setText("wx") }
        val matched =
            waitUntil(15_000) {
                texts(activity.window.decorView).any { it.contains(marker) }
            }
        assertTrue("拼音首字母 wx 没筛出「微信」条目：${texts(activity.window.decorView)}", matched)

        // 不相关查询 → 结果里没有该条
        inst.runOnMainSync { edit.setText("zzzzzz") }
        val hidden =
            waitUntil(5_000) {
                texts(activity.window.decorView).none { it.contains(marker) }
            }
        assertTrue("无关查询仍显示该条", hidden)

        // 全拼也命中
        inst.runOnMainSync { edit.setText("weixin") }
        assertTrue(
            "全拼 weixin 没筛出条目",
            waitUntil(5_000) { texts(activity.window.decorView).any { it.contains(marker) } },
        )

        // 点结果 → 写进一次性上屏通道并关闭搜索页
        val row =
            findView(activity.window.decorView) {
                it is TextView && it.text?.toString()?.contains(marker) == true
            }
        assertTrue("找不到结果行", row != null)
        inst.runOnMainSync { row!!.performClick() }
        assertTrue("点结果后搜索页没关闭", waitUntil(5_000) { activity.isFinishing })
        assertEquals("上屏通道内容不对", marker, ClipboardSearchBridge.consume())
    }

    @Test
    fun smsOtpReceiverCopiesOnlyDigitsToClipboard() {
        val ctx = inst.targetContext
        val pkg = ctx.packageName
        shell("pm grant $pkg android.permission.RECEIVE_SMS")
        assertTrue(
            "RECEIVE_SMS 未授予",
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECEIVE_SMS) ==
                PackageManager.PERMISSION_GRANTED,
        )
        AppPrefs.defaultInstance().clipboard.clipboardSmsOtp.setValue(true)

        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        inst.runOnMainSync { cm.setPrimaryClip(ClipData.newPlainText("reset", "before-sms")) }
        // 前台要有个本应用窗口：Android 10+ 只有拥有焦点的应用才读得到剪贴板
        // （真实场景里 IME 常驻前台，本步骤只为模拟器测试创造同等条件）。
        val fg =
            inst.startActivitySync(
                Intent(ctx, ClipboardSearchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        Thread.sleep(500)

        // 宿主侧用 `adb emu sms send 10086 "【测试】您的验证码是654321，5分钟内有效"` 发短信
        val got =
            waitUntil(60_000) {
                val text = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
                text != null && text.length in 4..8 && text.all { it.isDigit() }
            }
        val text = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
        runCatching { inst.runOnMainSync { fg.finish() } }
        assertTrue("短信验证码没有自动复制到剪贴板（当前=$text）", got)
        assertEquals("剪贴板应只有验证码数字", "654321", text)
    }
}
