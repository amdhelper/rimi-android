/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

/**
 * 钉住流式听写端点推导口径（与桌面 rimi_voice._stream_candidates 一致）。
 *
 * 推导错 = 流式永远连不上（用户看到的是「没有边说边出字」），所以主站映射、
 * BWG 兜底、自定义服务器三类都要锁死。
 */
class RimiStreamEndpointsTest :
    BehaviorSpec({
        Given("默认服务器 https://1230611.xyz") {
            Then("主站 wss + BWG 443/8443 三级兜底") {
                RimiStreamEndpoints.derive("https://1230611.xyz") shouldBe
                    listOf(
                        "wss://1230611.xyz/asr/stream",
                        "wss://bwg.1230611.xyz/asr/stream",
                        "wss://bwg.1230611.xyz:8443/asr/stream",
                    )
            }
            Then("结尾斜杠不影响") {
                RimiStreamEndpoints.derive("https://1230611.xyz/") shouldBe
                    listOf(
                        "wss://1230611.xyz/asr/stream",
                        "wss://bwg.1230611.xyz/asr/stream",
                        "wss://bwg.1230611.xyz:8443/asr/stream",
                    )
            }
        }
        Given("自定义服务器") {
            Then("http → ws，且不追加 BWG 兜底") {
                RimiStreamEndpoints.derive("http://192.168.1.10:8888") shouldBe
                    listOf("ws://192.168.1.10:8888/asr/stream")
            }
            Then("https 带端口") {
                RimiStreamEndpoints.derive("https://example.com:8443") shouldBe
                    listOf("wss://example.com:8443/asr/stream")
            }
        }
        Given("空服务器") {
            Then("返回空表（调用方回退整段离线）") {
                RimiStreamEndpoints.derive("") shouldBe emptyList()
            }
        }
    })
