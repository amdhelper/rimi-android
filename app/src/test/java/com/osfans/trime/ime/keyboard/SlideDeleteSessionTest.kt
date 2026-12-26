/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import com.osfans.trime.data.theme.ThemeTestSupport
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * 删除键横滑逐字删 / 右滑恢复（P2-7 键盘可调性）纯逻辑测试。
 */
class SlideDeleteSessionTest :
    BehaviorSpec({
        class FakeTarget(
            var text: String,
        ) : SlideDeleteTarget {
            var deletes = 0
            var inserts = 0

            override fun textBeforeCursor(maxChars: Int): String = text.takeLast(maxChars)

            override fun deleteBeforeCursor(charCount: Int) {
                text = text.dropLast(charCount)
                deletes += charCount
            }

            override fun insertAtCursor(text: String) {
                this.text += text
                inserts++
            }
        }

        Given("退格键横滑删除") {
            When("向左滑一步") {
                Then("删掉光标前一个字并记入恢复栈") {
                    val target = FakeTarget("你好吗")
                    val session = SlideDeleteSession()
                    session.step(-1, target) shouldBe 1
                    target.text shouldBe "你好"
                    session.deletedCount shouldBe 1
                }
            }

            When("一步滑过多格（delta=-3）") {
                Then("按步数逐字删干净") {
                    val target = FakeTarget("abc你好")
                    val session = SlideDeleteSession()
                    session.step(-3, target) shouldBe 3
                    target.text shouldBe "ab"
                    session.deletedCount shouldBe 3
                }
            }

            When("删到文本开头") {
                Then("提前停止并返回实际步数") {
                    val target = FakeTarget("ab")
                    val session = SlideDeleteSession()
                    session.step(-5, target) shouldBe 2
                    target.text shouldBe ""
                    session.deletedCount shouldBe 2
                }
            }

            When("已经是空文本") {
                Then("什么都不做") {
                    val target = FakeTarget("")
                    val session = SlideDeleteSession()
                    session.step(-2, target) shouldBe 0
                    session.deletedCount shouldBe 0
                }
            }
        }

        Given("右滑恢复") {
            When("同一手势内先左删再右滑") {
                Then("按原顺序补回刚才删掉的字") {
                    val target = FakeTarget("你好吗")
                    val session = SlideDeleteSession()
                    session.step(-2, target)
                    target.text shouldBe "你"
                    session.step(1, target) shouldBe 1
                    target.text shouldBe "你好"
                    session.step(1, target) shouldBe 1
                    target.text shouldBe "你好吗"
                    session.deletedCount shouldBe 0
                }
            }

            When("恢复栈已空还继续右滑") {
                Then("不插入任何东西") {
                    val target = FakeTarget("abc")
                    val session = SlideDeleteSession()
                    session.step(3, target) shouldBe 0
                    target.text shouldBe "abc"
                    target.inserts shouldBe 0
                }
            }

            When("手指抬起（clear）后再右滑") {
                Then("跨手势不恢复，避免误恢复旧字") {
                    val target = FakeTarget("abcd")
                    val session = SlideDeleteSession()
                    session.step(-2, target)
                    session.clear()
                    session.step(2, target) shouldBe 0
                    target.text shouldBe "ab"
                }
            }
        }

        Given("代理对字符") {
            When("删掉 emoji 再恢复") {
                Then("按 code point 整字处理，不劈成半个字符") {
                    val target = FakeTarget("a😀")
                    val session = SlideDeleteSession()
                    session.step(-1, target) shouldBe 1
                    target.text shouldBe "a"
                    session.step(1, target) shouldBe 1
                    target.text shouldBe "a😀"
                }
            }
        }

        Given("delta 为 0") {
            When("收到空步进") {
                Then("不操作") {
                    val target = FakeTarget("abc")
                    val session = SlideDeleteSession()
                    session.step(0, target) shouldBe 0
                    target.text shouldBe "abc"
                }
            }
        }

        Given("主题配置与接线（静态回归锁）") {
            val presetKeys = ThemeTestSupport.decodeBuiltinTheme("trime.yaml").presetKeys
            val moduleRoot = File(".").absoluteFile
            fun source(rel: String): File = listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }
            val keyViewSrc = source("src/main/java/com/osfans/trime/ime/keyboard/KeyView.kt").readText()
            val keySrc = source("src/main/java/com/osfans/trime/ime/keyboard/Key.kt").readText()

            Then("内置 trime.yaml 给退格键开横滑删除、给空格开横滑移光标") {
                presetKeys["BackSpace"]?.slideDelete shouldBe true
                presetKeys["BackSpace"]?.repeatable shouldBe true
                presetKeys["space"]?.slideCursor shouldBe true
                presetKeys["space1"]?.slideCursor shouldBe true
            }

            Then("KeyView 走 SlideDeleteSession，组合中改走标准 BackSpace") {
                keyViewSrc shouldContain "private val slideDelete = SlideDeleteSession()"
                keyViewSrc shouldContain "slideDelete.step(delta, slideDeleteTarget)"
                keyViewSrc shouldContain "statusCached.isComposing"
                keyViewSrc shouldContain "theme.resolveAction(\"BackSpace\")"
                keyViewSrc shouldContain "slideDelete.clear()"
                keyViewSrc shouldNotContain "deletedTextBuffer"
            }

            Then("无动作方向不吞键：未绑定滑动方向回退到单击动作") {
                keySrc shouldContain "keyActions[behavior]?.takeIf { behavior != KeyBehavior.CLICK } ?: checkKeyAction(sendBindings) ?: click"
            }
        }
    })
