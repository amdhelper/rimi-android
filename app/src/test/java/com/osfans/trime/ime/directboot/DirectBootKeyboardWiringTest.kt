/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.directboot

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * 直启简化密码键盘接线回归锁（P1-5 收尾）。
 *
 * 同 AsciiKeyboardSwitchTest / HandwritingWiringTest：纯 JVM 静态断言守住结构性约束——
 * ① 直启不创建 Rime 会话（RIME 词库在凭据加密存储里读不到，创建会把部署跑进设备加密分区）；
 * ② 所有 RIME 异步入口在 rime == null 时短路；
 * ③ onCreateInputView 直启返回简化键盘、setInputView 不把它拉满输入区；
 * ④ 输入回调 / 计算 insets / 硬件按键都有直启分支；
 * ⑤ 文本与删除直接走 InputConnection（不依赖 RIME）。
 */
class DirectBootKeyboardWiringTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File = listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        val serviceSrc = source("src/main/java/com/osfans/trime/ime/core/TrimeInputMethodService.kt").readText()
        val viewSrc = source("src/main/java/com/osfans/trime/ime/directboot/DirectBootKeyboardView.kt").readText()

        Given("直启模式判定与 RIME 隔离") {
            Then("directBootMode 取 TrimeApplication.isDirectBootMode") {
                serviceSrc shouldContain "get() = TrimeApplication.getInstance().isDirectBootMode"
            }

            Then("rime 可空，直启不创建 Rime 会话") {
                serviceSrc shouldContain "private var rime: RimeSession? = null"
                serviceSrc shouldContain "if (!directBootMode) {"
                serviceSrc shouldContain "rime = RimeDaemon.createSession(javaClass.name)"
            }

            Then("postRimeJob 在 rime 缺失时直接返回") {
                serviceSrc shouldContain "val session = rime ?: return"
            }
        }

        Given("直启键盘接线") {
            Then("onCreateInputView 直启返回简化键盘") {
                serviceSrc shouldContain "Direct boot mode: using simplified password keyboard"
                serviceSrc shouldContain "DirectBootKeyboardView(this).apply {"
                serviceSrc shouldContain "override fun onText(text: String) = commitDirectBootText(text)"
                serviceSrc shouldContain "override fun onBackspace() = deleteDirectBootChar()"
                serviceSrc shouldContain "override fun onEnter() = handleReturnKey()"
            }

            Then("setInputView 不把简化键盘拉满输入区") {
                serviceSrc shouldContain "if (view is DirectBootKeyboardView) {"
            }

            Then("onStartInput / onStartInputView / onFinishInputView 都有直启分支") {
                serviceSrc shouldContain "if (directBootMode) return"
                serviceSrc shouldContain "directBootKeyboard?.startInput()"
            }

            Then("onComputeInsets 直启用简化键盘顶边当 contentTop") {
                serviceSrc shouldContain "directBootKeyboard?.let {"
                serviceSrc shouldContain "it.getLocationInWindow(inputViewLocation)"
            }

            Then("硬件按键直启不进 RIME") {
                serviceSrc shouldContain "if (directBootMode) return super.onKeyDown(keyCode, event)"
                serviceSrc shouldContain "if (directBootMode) {"
            }

            Then("文本与删除直接走输入连接") {
                serviceSrc shouldContain "ic.commitText(text, 1)"
                serviceSrc shouldContain "ic.deleteSurroundingText(1, 0)"
                serviceSrc shouldContain "sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)"
            }
        }

        Given("简化键盘视图") {
            Then("暴露三类回调给输入法服务") {
                viewSrc shouldContain "interface Listener {"
                viewSrc shouldContain "fun onText(text: String)"
                viewSrc shouldContain "fun onBackspace()"
                viewSrc shouldContain "fun onEnter()"
            }

            Then("退格支持长按连删并清理定时器") {
                viewSrc shouldContain "setOnLongClickListener"
                viewSrc shouldContain "handler.removeCallbacks(repeatBackspace)"
                viewSrc shouldContain "override fun onDetachedFromWindow()"
            }

            Then("不读主题 / 偏好 / 外部存储（只按内容定高）") {
                viewSrc.contains("ThemeManager") shouldBe false
                viewSrc.contains("AppPrefs") shouldBe false
                viewSrc.contains("DataManager") shouldBe false
            }
        }
    })
