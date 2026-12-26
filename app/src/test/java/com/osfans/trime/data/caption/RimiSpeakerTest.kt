/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * 声纹分说话人（P2-6，2026-12-26）模型管理纯逻辑回归锁：
 * 常量/镜像一致性、字节数校验（isInstalled 可注入目录）、与离线 ASR 模型同源镜像。
 */
class RimiSpeakerTest :
    BehaviorSpec({
        Given("声纹模型常量与镜像") {
            Then("sha256 是 64 位十六进制，字节数与上游发布件一致（28,281,139）") {
                RimiSpeaker.MODEL_SHA256.length shouldBe 64
                RimiSpeaker.MODEL_SHA256.all { it in "0123456789abcdef" } shouldBe true
                RimiSpeaker.MODEL_BYTES shouldBe 28_281_139L
            }
            Then("下载地址是 https 且与离线语音模型同一镜像目录") {
                RimiSpeaker.MODEL_URL.startsWith("https://") shouldBe true
                RimiSpeaker.MODEL_URL.substringBeforeLast("/") shouldBe
                    "https://430033.xyz/rimi/models"
            }
            Then("模型文件名是 CAM++ 中文 16k 通用模型") {
                RimiSpeaker.MODEL_FILE shouldBe "3dspeaker_campplus_zh_16k.onnx"
                RimiSpeaker.MODEL_URL.endsWith(RimiSpeaker.MODEL_FILE) shouldBe true
            }
        }

        Given("isInstalled(dir) 纯逻辑校验") {
            Then("文件不存在 / 大小不对 都算未安装") {
                val dir = File(System.getProperty("java.io.tmpdir"), "rimi-speaker-test-" + System.nanoTime())
                dir.mkdirs()
                try {
                    RimiSpeaker.isInstalled(dir) shouldBe false
                    val f = File(dir, RimiSpeaker.MODEL_FILE)
                    f.writeBytes(ByteArray(16))
                    RimiSpeaker.isInstalled(dir) shouldBe false
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    })
