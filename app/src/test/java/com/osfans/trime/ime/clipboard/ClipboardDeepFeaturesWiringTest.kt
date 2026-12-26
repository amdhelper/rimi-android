/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * 剪贴板深功能接线回归锁（0.1.35）：验证码候选提示 / 短信验证码自动复制 / 拼音搜索 /
 * 固定项不被「清空」连坐。纯 JVM 静态断言（同 PhotoOcrWiringTest 形状）。
 */
class ClipboardDeepFeaturesWiringTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File = listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        Given("验证码候选提示") {
            val inputBar = source("src/main/java/com/osfans/trime/ime/bar/InputBarDelegate.kt").readText()
            val prefs = source("src/main/java/com/osfans/trime/data/prefs/AppPrefs.kt").readText()

            Then("剪贴板回调里识别验证码并换成「验证码 123456」文案") {
                inputBar shouldContain "ClipboardOtp.extract(it.text)"
                inputBar shouldContain "R.string.clipboard_otp_chip, otp"
                inputBar shouldContain "clipboardOtpCode = otp"
            }
            Then("点击只上屏验证码数字（优先于整条剪贴板文本）") {
                inputBar shouldContain "val content = clipboardOtpCode ?: ClipboardHelper.lastBean?.text"
            }
            Then("关闭提示时清空缓存验证码") {
                inputBar shouldContain "clipboardOtpCode = null"
            }
            Then("开关默认开、挂在剪贴板监听与提示开关之下") {
                prefs shouldContain "CLIPBOARD_OTP_SUGGESTION = \"clipboard_otp_suggestion\""
                prefs shouldContain "clipboardListening.getValue() && clipboardSuggestion.getValue()"
            }
        }

        Given("短信验证码自动复制") {
            val receiver = source("src/main/java/com/osfans/trime/receiver/SmsOtpReceiver.kt").readText()
            val manifest = source("src/main/AndroidManifest.xml").readText()

            Then("只把数字写进剪贴板（不写整条短信）") {
                receiver shouldContain "ClipboardOtp.extract(body)"
                receiver shouldContain "ClipData.newPlainText(\"verification_code\", code)"
                receiver shouldContain "setPrimaryClip"
            }
            Then("开关关闭 / 无权限 / 非短信广播直接退出") {
                receiver shouldContain "if (!prefs.clipboardSmsOtp.getValue()) return"
                receiver shouldContain "Manifest.permission.RECEIVE_SMS"
                receiver shouldContain "Telephony.Sms.Intents.SMS_RECEIVED_ACTION"
            }
            Then("Manifest 声明 RECEIVE_SMS 权限 + BROADCAST_SMS 守卫的 receiver") {
                manifest shouldContain "android.permission.RECEIVE_SMS"
                manifest shouldContain ".receiver.SmsOtpReceiver"
                manifest shouldContain "android:permission=\"android.permission.BROADCAST_SMS\""
                manifest shouldContain "android.provider.Telephony.SMS_RECEIVED"
            }
            Then("设置页开关默认关，开启前要短信权限（授权回调里才写开关）") {
                val prefs = source("src/main/java/com/osfans/trime/data/prefs/AppPrefs.kt").readText()
                prefs shouldContain "CLIPBOARD_SMS_OTP = \"clipboard_sms_otp\""
                val fragment =
                    source("src/main/java/com/osfans/trime/ui/main/settings/ClipboardSettingsFragment.kt").readText()
                fragment shouldContain "requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS), REQ_RECEIVE_SMS)"
                fragment shouldContain "clipboardSmsOtp.setValue(true)"
            }
        }

        Given("剪贴板搜索（文字 + 拼音）") {
            val titleUi = source("src/main/java/com/osfans/trime/ime/clipboard/ClipboardTitleUi.kt").readText()
            val window = source("src/main/java/com/osfans/trime/ime/clipboard/ClipboardWindow.kt").readText()
            val activity = source("src/main/java/com/osfans/trime/ui/clipboard/ClipboardSearchActivity.kt").readText()
            val inputView = source("src/main/java/com/osfans/trime/ime/core/InputView.kt").readText()
            val manifest = source("src/main/AndroidManifest.xml").readText()
            val fragment =
                source("src/main/java/com/osfans/trime/ui/main/settings/ClipboardSettingsFragment.kt").readText()

            Then("剪贴板面板顶部有搜索按钮，点了打开搜索页") {
                titleUi shouldContain "val searchButton = ToolButton(ctx, R.drawable.ic_baseline_search_24, scope)"
                window shouldContain "searchButton.setOnClickListener"
                window shouldContain "ClipboardSearchActivity::class.java"
            }
            Then("搜索页用 .ascii 输入框（拼音直出）+ 拼音表 + 搜索逻辑") {
                activity shouldContain "TYPE_TEXT_VARIATION_VISIBLE_PASSWORD"
                activity shouldContain "ChinesePinyinHelper.init(applicationContext)"
                activity shouldContain "ClipboardSearch.filter(beans, query)"
                activity shouldContain "ChinesePinyinHelper.pinyinOf(ch)"
            }
            Then("点结果放进一次性上屏通道，并 finish 返回应用") {
                activity shouldContain "ClipboardSearchBridge.setPending(content)"
                activity shouldContain "finish()"
            }
            Then("InputView.startInput 消费待上屏文本并 commitText（键盘重弹时直接上屏）") {
                inputView shouldContain "val pendingPaste = ClipboardSearchBridge.consume()"
                inputView shouldContain "service.commitText(pendingPaste)"
            }
            Then("设置页剪贴板分类有搜索入口") {
                fragment shouldContain "R.string.clipboard_search_title"
                fragment shouldContain "startActivity<ClipboardSearchActivity>()"
            }
            Then("Manifest 注册搜索页（非导出）") {
                manifest shouldContain ".ui.clipboard.ClipboardSearchActivity"
                manifest shouldContain "windowSoftInputMode=\"stateVisible|adjustResize\""
            }
            Then("Room DAO 支撑全量读取（剪贴板搜索用）") {
                val dao = source("src/main/java/com/osfans/trime/data/db/DatabaseDao.kt").readText()
                val helper = source("src/main/java/com/osfans/trime/data/db/ClipboardHelper.kt").readText()
                dao shouldContain "suspend fun getAll(): List<DatabaseBean>"
                helper shouldContain "suspend fun allBeansList() = clbDao.getAll()"
            }
        }

        Given("固定项保护（顺带修的老 bug）") {
            val window = source("src/main/java/com/osfans/trime/ime/clipboard/ClipboardWindow.kt").readText()

            Then("清空只删未固定，绝不能把 haveUnpinned() 当 skip 参数传（全是固定项时会连固定项一起删）") {
                window shouldContain "ClipboardHelper.deleteAll(skipUnpinned = true)"
                window shouldContain "CollectionHelper.deleteAll(skipPinned = true)"
                window shouldNotContain "ClipboardHelper.deleteAll(ClipboardHelper.haveUnpinned())"
                window shouldNotContain "CollectionHelper.deleteAll(CollectionHelper.haveUnpinned())"
            }
            Then("固定项排最前（DAO 排序）") {
                val dao = source("src/main/java/com/osfans/trime/data/db/DatabaseDao.kt").readText()
                dao shouldContain "ORDER BY pinned DESC, time DESC"
            }
        }
    })
