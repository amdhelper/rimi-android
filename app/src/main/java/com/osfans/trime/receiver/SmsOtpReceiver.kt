/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.receiver

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.ime.clipboard.ClipboardOtp
import timber.log.Timber

/**
 * 短信验证码自动复制（剪贴板深功能，0.1.35）。
 *
 * 收到短信 → 识别验证码 → **只把数字复制到剪贴板**（整条短信不进剪贴板）。
 * 复制后剪贴板变化会触发 ClipboardHelper 的监听 → 候选栏的剪贴板提示会显示
 * 「验证码 123456」，点一下直接填入；不用再手动从短信里选数字。
 *
 * 开关：设置 → 剪贴板 → 短信验证码自动复制（默认关，需授予 RECEIVE_SMS）。
 * 与 CyIME 同语义，但不上报短信、不联网，只做本地数字提取。
 */
class SmsOtpReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val prefs =
            runCatching { AppPrefs.defaultInstance().clipboard }.getOrNull() ?: return
        if (!prefs.clipboardSmsOtp.getValue()) return
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECEIVE_SMS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        val body = messages.joinToString(separator = "") { it.messageBody.orEmpty() }
        val code = ClipboardOtp.extract(body) ?: return
        val manager =
            context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching {
            manager.setPrimaryClip(ClipData.newPlainText("verification_code", code))
        }.onSuccess {
            Timber.i("SmsOtpReceiver: copied verification code (%d digits) to clipboard", code.length)
        }.onFailure {
            Timber.w(it, "SmsOtpReceiver: failed to set clipboard")
        }
    }
}
