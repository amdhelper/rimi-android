/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * 实时字幕接线回归锁（P2-6，2026-12-26）。
 *
 * 静态断言：设置页入口、Activity 权限/模型守卫/振动报警、会话线程模型
 * （录音线程 + 单线程转写 worker）、离线模型复用、人名匹配接线、三语字符串。
 */
class LiveCaptionsWiringTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File =
            listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        val manifest = source("src/main/AndroidManifest.xml").readText()
        val fragment = source("src/main/java/com/osfans/trime/ui/main/settings/RimiSyncFragment.kt").readText()
        val activity = source("src/main/java/com/osfans/trime/ui/caption/LiveCaptionsActivity.kt").readText()
        val session = source("src/main/java/com/osfans/trime/data/caption/LiveCaptionSession.kt").readText()
        val zhCn = source("src/main/res/values-zh-rCN/strings.xml").readText()
        val zhTw = source("src/main/res/values-zh-rTW/strings.xml").readText()
        val en = source("src/main/res/values/strings.xml").readText()

        Given("入口与清单") {
            Then("Manifest 声明 LiveCaptionsActivity（深色无标题栏、不导出）") {
                manifest shouldContain ".ui.caption.LiveCaptionsActivity"
                manifest shouldContain "Theme.Material.NoActionBar"
            }
            Then("设置页语音分类里有「实时字幕」入口并拉起 Activity") {
                fragment shouldContain "R.string.rimi_live_captions"
                fragment shouldContain "LiveCaptionsActivity::class.java"
            }
            Then("不新增权限（复用已有 RECORD_AUDIO/VIBRATE）") {
                manifest shouldContain "android.permission.RECORD_AUDIO"
                manifest shouldContain "android.permission.VIBRATE"
                manifest shouldNotContain "android.permission.CAMERA"
                manifest shouldNotContain "SYSTEM_ALERT_WINDOW"
            }
        }

        Given("离线语音会话") {
            Then("常驻录音 16k 单声道 VOICE_RECOGNITION") {
                session shouldContain "MediaRecorder.AudioSource.VOICE_RECOGNITION"
                session shouldContain "const val SAMPLE_RATE = 16000"
            }
            Then("VAD 分段 → WAV → 离线 SenseVoice → 人名匹配") {
                session shouldContain "VadSegmenter()"
                session shouldContain "PcmWav.encode(samples, SAMPLE_RATE)"
                session shouldContain "RimiOfflineAsr.transcribe(wav)"
                session shouldContain "CaptionNameMatcher.match(text, CaptionPrefs.names())"
            }
            Then("转写在单独 worker 线程（录音线程不阻塞）") {
                session shouldContain "newSingleThreadExecutor"
                session shouldContain "\"rimi-caption-reader\""
                session shouldContain "\"rimi-caption-asr\""
            }
            Then("模型未安装时拒绝启动（返回 false + ERROR）") {
                session shouldContain "if (!RimiOfflineAsr.isInstalled()) {"
            }
        }

        Given("字幕页交互") {
            Then("权限守卫 + 模型缺失下载引导") {
                activity shouldContain "Manifest.permission.RECORD_AUDIO"
                activity shouldContain "requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)"
                activity shouldContain "RimiOfflineAsr.isInstalled()"
                activity shouldContain "AppUtils.launchMainToRimiSync(this@LiveCaptionsActivity)"
            }
            Then("叫人名：行首 🔔 + 振动（可关）") {
                activity shouldContain "🔔 ${'$'}{line.text}"
                activity shouldContain "if (alert && CaptionPrefs.vibrateOnName) vibrateAlert()"
                activity shouldContain "VibrationEffect.createOneShot(600"
            }
            Then("离开页面即停录音（onStop）") {
                activity shouldContain "override fun onStop()"
                activity shouldContain "if (running) stopCaptions()"
            }
            Then("大字号深色高对比（视障友好）") {
                activity shouldContain "26f"
                activity shouldContain "0xFF0B1220"
            }
        }

        Given("三语文案") {
            Then("简体中文关键文案齐全") {
                zhCn shouldContain ">实时字幕<"
                zhCn shouldContain ">开始字幕<"
                zhCn shouldContain ">叫人名名单<"
                zhCn shouldContain ">离线语音模型未安装<"
            }
            Then("繁体中文齐全") {
                zhTw shouldContain ">即時字幕<"
                zhTw shouldContain ">開始字幕<"
            }
            Then("英文齐全") {
                en shouldContain ">Live captions<"
                en shouldContain ">Start captions<"
            }
        }
    })
