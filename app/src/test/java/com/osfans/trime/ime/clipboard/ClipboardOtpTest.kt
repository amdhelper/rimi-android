/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

/**
 * 验证码识别（剪贴板深功能，0.1.35）。纯 JVM 逻辑。
 */
class ClipboardOtpTest :
    BehaviorSpec({
        Given("整条就是验证码") {
            Then("4–8 位纯数字直接识别") {
                ClipboardOtp.extract("1234") shouldBe "1234"
                ClipboardOtp.extract("123456") shouldBe "123456"
                ClipboardOtp.extract("12345678") shouldBe "12345678"
                ClipboardOtp.extract("  654321 \n") shouldBe "654321"
            }
            Then("空格分组也算整条验证码") {
                ClipboardOtp.extract("123 456") shouldBe "123456"
            }
            Then("日期/小数（含 - 或 .）不当整条验证码") {
                ClipboardOtp.extract("2026-12-26") shouldBe null
                ClipboardOtp.extract("2026.12.26") shouldBe null
            }
            Then("3 位 / 9 位 / 空 / 11 位手机号一律不认") {
                ClipboardOtp.extract("123") shouldBe null
                ClipboardOtp.extract("123456789") shouldBe null
                ClipboardOtp.extract("") shouldBe null
                ClipboardOtp.extract(null) shouldBe null
                ClipboardOtp.extract("13800138000") shouldBe null
            }
        }

        Given("短信正文里提取验证码") {
            Then("中文关键词后跟 4-8 位数字") {
                ClipboardOtp.extract("【京东】验证码 123456，您正在登录，5 分钟内有效。") shouldBe "123456"
                ClipboardOtp.extract("您的验证码为8823，请勿泄露给他人") shouldBe "8823"
                ClipboardOtp.extract("校验码：778899（10分钟内有效）") shouldBe "778899"
            }
            Then("英文关键词") {
                ClipboardOtp.extract("Your verification code is 4321") shouldBe "4321"
                ClipboardOtp.extract("G-123456 is your Google verification code.") shouldBe "123456"
                ClipboardOtp.extract("OTP: 908172") shouldBe "908172"
            }
            Then("没有关键词的带号文本不误判") {
                ClipboardOtp.extract("订单号 12345678 已发货") shouldBe null
                ClipboardOtp.extract("余额 1234 元") shouldBe null
                ClipboardOtp.extract("会议时间 2026年12月26日") shouldBe null
            }
            Then("11 位手机号不会被切出 6 位数字") {
                ClipboardOtp.extract("验证码已发送至 13800138000") shouldBe null
            }
            Then("isVerificationCode 与 extract 同口径") {
                ClipboardOtp.isVerificationCode("123456") shouldBe true
                ClipboardOtp.isVerificationCode("订单 123") shouldBe false
            }
        }
    })
