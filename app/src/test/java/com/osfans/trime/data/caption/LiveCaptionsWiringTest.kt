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
        val overlayService = source("src/main/java/com/osfans/trime/ui/caption/CaptionOverlayService.kt").readText()
        val overlayModel = source("src/main/java/com/osfans/trime/data/caption/CaptionOverlayModel.kt").readText()
        val session = source("src/main/java/com/osfans/trime/data/caption/LiveCaptionSession.kt").readText()
        val speaker = source("src/main/java/com/osfans/trime/data/caption/RimiSpeaker.kt").readText()
        val vad = source("src/main/java/com/osfans/trime/data/caption/RimiVad.kt").readText()
        val sileroVad = source("src/main/java/com/osfans/trime/data/caption/SileroVadSegmenter.kt").readText()
        val captionVad = source("src/main/java/com/osfans/trime/data/caption/CaptionVad.kt").readText()
        val clusterer = source("src/main/java/com/osfans/trime/data/caption/SpeakerClusterer.kt").readText()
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
            Then("权限：录音/振动已有；悬浮字幕（P2-6）SYSTEM_ALERT_WINDOW + 前台服务 microphone；无相机") {
                manifest shouldContain "android.permission.RECORD_AUDIO"
                manifest shouldContain "android.permission.VIBRATE"
                manifest shouldNotContain "android.permission.CAMERA"
                manifest shouldContain "android.permission.SYSTEM_ALERT_WINDOW"
                manifest shouldContain "android.permission.FOREGROUND_SERVICE\""
                manifest shouldContain "android.permission.FOREGROUND_SERVICE_MICROPHONE"
                manifest shouldContain "android:foregroundServiceType=\"microphone\""
                manifest shouldContain ".ui.caption.CaptionOverlayService"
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
                activity shouldContain "🔔 \$prefix\${line.text}"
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

        Given("声纹分说话人（P2-6，2026-12-26）") {
            Then("会话接线：开关 + 模型已装才提嵌入 → 聚类 → CaptionLine.speaker") {
                session shouldContain "CaptionPrefs.diarize && RimiSpeaker.isInstalled()"
                session shouldContain "RimiSpeaker.embed(samples, SAMPLE_RATE)"
                session shouldContain "clusterer.assign(emb)"
                session shouldContain "CaptionLine(text, matched, speaker)"
                session shouldContain "clusterer.reset()"
            }
            Then("声纹失败不连坐字幕（embed 异常降级 speaker=-1）") {
                session shouldContain "caption speaker embed failed"
                session shouldContain "-1"
            }
            Then("声纹模型：CAM++ 同镜像 + sha256 + 字节数校验 + sherpa-onnx 提取器") {
                speaker shouldContain "3dspeaker_campplus_zh_16k.onnx"
                speaker shouldContain "https://430033.xyz/rimi/models/"
                speaker shouldContain "MODEL_SHA256"
                speaker shouldContain "MODEL_BYTES"
                speaker shouldContain "SpeakerEmbeddingExtractor"
                speaker shouldContain "ModelDownloader.fetch"
            }
            Then("聚类器是纯 Kotlin 余弦聚类（JVM 可测），最多 6 个说话人、无效嵌入 -1") {
                clusterer shouldContain "threshold: Float = 0.55f"
                clusterer shouldContain "maxSpeakers: Int = 6"
                clusterer shouldContain "fun assign(embedding: FloatArray): Int"
            }
            Then("字幕页：每句前加「说话人N：」+ 状态行「声纹」开关按钮") {
                activity shouldContain "R.string.captions_speaker_label"
                activity shouldContain "onToggleDiarize"
                activity shouldContain "updateDiarizeButton"
                activity shouldContain "RimiSpeaker.isInstalled()"
                activity shouldContain "CaptionPrefs.diarize = !CaptionPrefs.diarize"
            }
            Then("设置页：声纹开关 + 声纹模型下载/删除") {
                fragment shouldContain "R.string.rimi_caption_diarize"
                fragment shouldContain "CaptionPrefs.diarize = newValue as Boolean"
                fragment shouldContain "R.string.rimi_speaker_model"
                fragment shouldContain "RimiSpeaker.download"
                fragment shouldContain "RimiSpeaker.delete()"
            }
        }

        Given("Silero 神经网络 VAD（P1-4 可选升级，2026-12-26）") {
            Then("统一分段接口 + 能量 VAD 实现该接口（零回归）") {
                captionVad shouldContain "interface CaptionVad"
                captionVad shouldContain "fun feed("
                captionVad shouldContain "fun flush(): ShortArray?"
            }
            Then("会话按开关+模型选择 VAD；Silero 创建/运行失败自动退回能量 VAD") {
                session shouldContain "RimiVad.shouldUseSilero(CaptionPrefs.sileroVad, RimiVad.isInstalled())"
                session shouldContain "RimiVad.createSegmenter()"
                session shouldContain "caption silero vad create failed, fallback to energy"
                session shouldContain "caption silero vad feed failed, fallback to energy"
                session shouldContain "return VadSegmenter()"
                session shouldContain "runCatching { vad?.release() }"
            }
            Then("Silero 模型：同镜像 + sha256 + 字节数校验 + sherpa-onnx Silero Vad") {
                vad shouldContain "silero_vad.onnx"
                vad shouldContain "https://430033.xyz/rimi/models/"
                vad shouldContain "MODEL_SHA256"
                vad shouldContain "MODEL_BYTES"
                vad shouldContain "SileroVadModelConfig"
                vad shouldContain "Vad("
                vad shouldContain "ModelDownloader.fetch"
                vad shouldContain "MIN_SILENCE_SECONDS = 0.55f"
            }
            Then("分段器纯逻辑可 JVM 测（后端抽象，帧缓冲/转换/收尾）") {
                sileroVad shouldContain "interface SileroVadBackend"
                sileroVad shouldContain "class SileroVadSegmenter("
                sileroVad shouldContain "backend.acceptWaveform(toFloat(frame))"
                sileroVad shouldContain "backend.flush()"
            }
            Then("设置页：Silero VAD 开关 + 模型下载/删除") {
                fragment shouldContain "R.string.rimi_caption_silero_vad"
                fragment shouldContain "CaptionPrefs.sileroVad = newValue as Boolean"
                fragment shouldContain "R.string.rimi_silero_vad_model"
                fragment shouldContain "RimiVad.download"
                fragment shouldContain "RimiVad.delete()"
                fragment shouldContain "RimiVad.isInstalled()"
            }
        }

        Given("悬浮字幕（P2-6，2026-12-26）") {
            Then("前台服务：microphone 前台类型 + 通知渠道 + 停止动作") {
                overlayService shouldContain "class CaptionOverlayService : Service()"
                overlayService shouldContain "FOREGROUND_SERVICE_TYPE_MICROPHONE"
                overlayService shouldContain "startForeground(NOTIF_ID, notif"
                overlayService shouldContain "ACTION_STOP"
                overlayService shouldContain "rimi_caption_overlay"
                overlayService shouldContain "stopSelf()"
            }
            Then("悬浮窗：TYPE_APPLICATION_OVERLAY + 不抢焦点 + 三个守卫（模型/悬浮窗权限/录音权限）缺一即退") {
                overlayService shouldContain "TYPE_APPLICATION_OVERLAY"
                overlayService shouldContain "FLAG_NOT_FOCUSABLE"
                overlayService shouldContain "Settings.canDrawOverlays"
                overlayService shouldContain "if (!RimiOfflineAsr.isInstalled())"
                overlayService shouldContain "if (!hasOverlayPermission(this))"
                overlayService shouldContain "if (!hasAudioPermission(this))"
            }
            Then("拖动：clampPosition 夹进屏幕 + 关闭按钮 shutdown") {
                overlayService shouldContain "CaptionOverlayModel.clampPosition("
                overlayService shouldContain "windowManager.updateViewLayout"
                overlayService shouldContain "setOnClickListener { shutdown() }"
            }
            Then("复用 LiveCaptionSession + 行格式/窗口 + 人名振动") {
                overlayService shouldContain "LiveCaptionSession("
                overlayService shouldContain "CaptionOverlayModel.formatLine("
                overlayService shouldContain "CaptionOverlayModel.tailForDisplay("
                overlayService shouldContain "if (alert && CaptionPrefs.vibrateOnName) vibrateAlert()"
                overlayService shouldContain "VibrationEffect.createOneShot(600"
            }
            Then("不透明度常量 ≤0.8（Android 12+ 放行底层触摸）") {
                overlayModel shouldContain "const val OVERLAY_ALPHA = 0.72f"
                overlayModel shouldContain "const val MAX_LINES = 4"
            }
            Then("字幕页「悬浮」按钮：权限/模型守卫 → 停本页录音 → 起服务") {
                activity shouldContain "CaptionOverlayService.hasOverlayPermission(this)"
                activity shouldContain "ACTION_MANAGE_OVERLAY_PERMISSION"
                activity shouldContain "if (running) stopCaptions()"
                activity shouldContain "CaptionOverlayService.start(this)"
                activity shouldContain "pendingOverlayStart"
            }
            Then("设置页「悬浮字幕」入口：模型→悬浮窗→录音权限→服务") {
                fragment shouldContain "R.string.rimi_caption_overlay"
                fragment shouldContain "onStartCaptionOverlay()"
                fragment shouldContain "CaptionOverlayService.hasOverlayPermission(ctx)"
                fragment shouldContain "CaptionOverlayService.start(ctx)"
                fragment shouldContain "REQ_CAPTION_OVERLAY_AUDIO"
            }
        }

        Given("三语文案") {
            Then("简体中文关键文案齐全") {
                zhCn shouldContain ">实时字幕<"
                zhCn shouldContain ">开始字幕<"
                zhCn shouldContain ">叫人名名单<"
                zhCn shouldContain ">离线语音模型未安装<"
                zhCn shouldContain ">声纹分说话人<"
                zhCn shouldContain "说话人%1\$d："
                zhCn shouldContain ">悬浮字幕<"
                zhCn shouldContain ">悬浮<"
                zhCn shouldContain ">实时字幕</string>"
                zhCn shouldContain ">神经网络语音检测（Silero VAD）<"
                zhCn shouldContain ">Silero VAD 模型（约 0.6MB）<"
            }
            Then("繁体中文齐全") {
                zhTw shouldContain ">即時字幕<"
                zhTw shouldContain ">開始字幕<"
                zhTw shouldContain ">聲紋分說話人<"
                zhTw shouldContain ">懸浮字幕<"
                zhTw shouldContain ">神經網路語音偵測（Silero VAD）<"
            }
            Then("英文齐全") {
                en shouldContain ">Live captions<"
                en shouldContain ">Start captions<"
                en shouldContain ">Speaker diarization<"
                en shouldContain ">Floating captions<"
                en shouldContain ">Neural speech detection (Silero VAD)<"
            }
        }
    })
