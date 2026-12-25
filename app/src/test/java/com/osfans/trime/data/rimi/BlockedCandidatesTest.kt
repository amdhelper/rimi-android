/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * 屏蔽候选词表（P1-5，2026-12-26）回归锁：格式解析/写回/去重/原子写。
 *
 * 词表文件格式与桌面 `rimi-block`、lua `block_candidates_filter.lua` 三端共用：
 * 每行一个词，`#` 注释、空行忽略。这里不碰 Android 运行时，只用显式 File。
 */
class BlockedCandidatesTest : BehaviorSpec({
    fun tmpFile(): File = File(createTempDirectory().toFile(), BlockedCandidates.FILE_NAME)

    Given("parse 解析词表") {
        Then("跳过空行/注释、trim、去重且保序") {
            val parsed =
                BlockedCandidates.parse(
                    """
                    # 这是注释
                      中国  
                    中国

                    的
                    	的	
                    测试
                    """.trimIndent(),
                )
            parsed shouldBe listOf("中国", "的", "测试")
        }

        Then("带 BOM 的首行首词也能识别") {
            BlockedCandidates.parse("\uFEFF中国\n的") shouldBe listOf("中国", "的")
        }

        Then("空内容返回空列表") {
            BlockedCandidates.parse("") shouldBe emptyList()
            BlockedCandidates.parse("# only comment\n\n") shouldBe emptyList()
        }
    }

    Given("读取文件") {
        Then("文件不存在 = 空列表（不抛异常）") {
            val f = tmpFile()
            BlockedCandidates.load(f) shouldBe emptyList()
            BlockedCandidates.blockedSet(f) shouldBe emptySet()
        }
    }

    Given("add / remove / clear") {
        When("add 新词") {
            val f = tmpFile()
            val words = BlockedCandidates.add(f, "中国")
            Then("写入成功且读回一致") {
                words shouldBe listOf("中国")
                BlockedCandidates.load(f) shouldBe listOf("中国")
                f.readText(Charsets.UTF_8).contains(BlockedCandidates.serialize(listOf("中国"))) shouldBe true
            }
        }

        When("重复 add 同一个词") {
            val f = tmpFile()
            BlockedCandidates.add(f, "中国")
            val words = BlockedCandidates.add(f, "中国")
            Then("不重复、不改顺序") {
                words shouldBe listOf("中国")
                BlockedCandidates.load(f) shouldBe listOf("中国")
            }
        }

        When("add 空词/纯空白") {
            val f = tmpFile()
            val words = BlockedCandidates.add(f, "   ")
            Then("被忽略，不写入垃圾行") {
                words shouldBe emptyList()
                BlockedCandidates.load(f) shouldBe emptyList()
            }
        }

        When("add 带换行/制表符的词") {
            val f = tmpFile()
            val words = BlockedCandidates.add(f, "中\t国\n测试")
            Then("规整为单行，不破坏每行一词格式") {
                words shouldBe listOf("中 国 测试")
                BlockedCandidates.load(f) shouldBe listOf("中 国 测试")
            }
        }

        When("remove 一个词") {
            val f = tmpFile()
            BlockedCandidates.add(f, "中国")
            BlockedCandidates.add(f, "的")
            val words = BlockedCandidates.remove(f, "中国")
            Then("只剩另一个词") {
                words shouldBe listOf("的")
                BlockedCandidates.load(f) shouldBe listOf("的")
            }
        }

        When("remove 不存在的词") {
            val f = tmpFile()
            BlockedCandidates.add(f, "中国")
            val words = BlockedCandidates.remove(f, "没有")
            Then("列表不变") {
                words shouldBe listOf("中国")
            }
        }

        When("clear") {
            val f = tmpFile()
            BlockedCandidates.add(f, "中国")
            BlockedCandidates.add(f, "的")
            val words = BlockedCandidates.clear(f)
            Then("清空后文件里只剩注释头") {
                words shouldBe emptyList()
                BlockedCandidates.load(f) shouldBe emptyList()
            }
        }

        When("写入后") {
            val f = tmpFile()
            BlockedCandidates.add(f, "中国")
            Then("不留 .tmp 临时文件，且文件头注释在") {
                File(f.parentFile, f.name + ".tmp").exists() shouldBe false
                f.readText(Charsets.UTF_8).startsWith("# rimi") shouldBe true
            }
        }
    }

    Given("blockedSet") {
        Then("返回集合便于 O(1) 查询") {
            val f = tmpFile()
            BlockedCandidates.add(f, "中国")
            BlockedCandidates.add(f, "的")
            BlockedCandidates.blockedSet(f) shouldBe setOf("中国", "的")
        }
    }
})
