/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

/**
 * 验证码识别（剪贴板深功能：短信验证码自动复制 / 候选栏验证码提示）。
 *
 * 纯逻辑，JVM 可测。两种来源：
 * - 短信正文（SmsOtpReceiver）：`【银行】您正在登录，验证码 123456，请勿泄露`
 * - 剪贴板整条内容：用户从通知栏/短信里复制下来的验证码或整条短信
 */
object ClipboardOtp {
    private const val MIN_LEN = 4
    private const val MAX_LEN = 8

    /** 关键词命中才在长文本里找数字，避免把任意订单号/金额当验证码。 */
    private val keywords =
        listOf(
            "验证码",
            "校验码",
            "确认码",
            "动态码",
            "安全码",
            "动态密码",
            "verification",
            "verify",
            "otp",
            "passcode",
            "one-time",
            "code",
        )

    /** 前后都不能紧挨数字：11 位手机号 / 订单号不会被切出 4-8 位数字。 */
    private val digitGroup = Regex("(?<!\\d)(\\d{4,8})(?!\\d)")

    /**
     * 从文本里提取验证码数字；识别不出返回 null。
     *
     * - 整条就是验证码（4–8 位数字，允许空格 / 全角空格分组）→ 直接返回；
     * - 否则必须含「验证码 / OTP / code」等关键词，取第一个 4–8 位独立数字串。
     */
    fun extract(text: String?): String? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        extractStandalone(raw)?.let { return it }
        val lower = raw.lowercase()
        if (keywords.none { lower.contains(it) }) return null
        return digitGroup.find(raw)?.groupValues?.get(1)
    }

    fun isVerificationCode(text: String?): Boolean = extract(text) != null

    /**
     * 整条内容就是验证码。
     * 只接受数字 + 空格（"123 456" / "123456"）；带 `-` `.` 的（日期 2026-12-26、
     * 小数）一律不当整条验证码，避免把日期识别成 8 位验证码。
     */
    private fun extractStandalone(raw: String): String? {
        if (raw.length > 16) return null
        if (!raw.all { it.isDigit() || it == ' ' || it == '　' }) return null
        val digits = raw.filter { it.isDigit() }
        return digits.takeIf { it.length in MIN_LEN..MAX_LEN }
    }
}
