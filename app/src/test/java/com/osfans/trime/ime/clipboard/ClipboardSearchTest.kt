/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import com.osfans.trime.data.db.DatabaseBean
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * 剪贴板搜索：文字 + 拼音全拼 / 首字母（剪贴板深功能，0.1.35）。纯 JVM 逻辑。
 */
class ClipboardSearchTest :
    BehaviorSpec({
        val pinyinTable =
            mapOf(
                '微' to "wei",
                '信' to "xin",
                '公' to "gong",
                '众' to "zhong",
                '号' to "hao",
                '银' to "yin",
                '行' to "hang",
                '卡' to "ka",
                '验' to "yan",
                '证' to "zheng",
                '码' to "ma",
            )
        val pinyin: (Char) -> String? = { pinyinTable[it] }

        Given("文字匹配") {
            Then("原文包含（忽略大小写）") {
                ClipboardSearch.matches("Hello World", "hello", pinyin) shouldBe true
                ClipboardSearch.matches("Hello World", "WORLD", pinyin) shouldBe true
            }
            Then("忽略空白/标点的字面包含") {
                ClipboardSearch.matches("http://example.com/a b", "examplecom", pinyin) shouldBe true
                ClipboardSearch.matches("银行卡号 6222 0000", "62220000", pinyin) shouldBe true
            }
            Then("不相关查询不命中") {
                ClipboardSearch.matches("Hello World", "xyz", pinyin) shouldBe false
            }
            Then("空查询恒命中") {
                ClipboardSearch.matches("任意内容", "", pinyin) shouldBe true
                ClipboardSearch.matches("任意内容", "   ", pinyin) shouldBe true
            }
        }

        Given("拼音匹配") {
            Then("全拼命中") {
                ClipboardSearch.matches("微信公众号", "weixin", pinyin) shouldBe true
                ClipboardSearch.matches("微信公众号", "weixin gongzhong", pinyin) shouldBe true
            }
            Then("全拼中间片段命中（xin / gzhong）") {
                ClipboardSearch.matches("微信公众号", "xin", pinyin) shouldBe true
                ClipboardSearch.matches("微信公众号", "zhonghao", pinyin) shouldBe true
            }
            Then("首字母命中（wx / gzh）") {
                ClipboardSearch.matches("微信公众号", "wx", pinyin) shouldBe true
                ClipboardSearch.matches("微信公众号", "gzh", pinyin) shouldBe true
            }
            Then("拼音 + 数字/英文混合") {
                ClipboardSearch.matches("招商银行 6225", "zhsy", pinyin) shouldBe false
                ClipboardSearch.matches("银行卡 6225", "ka6225", pinyin) shouldBe true
            }
            Then("拼音不相关不命中") {
                ClipboardSearch.matches("微信公众号", "yinhang", pinyin) shouldBe false
            }
            Then("拼音表没加载时退回文字匹配（不崩）") {
                val noTable: (Char) -> String? = { null }
                ClipboardSearch.matches("微信公众号", "微信", noTable) shouldBe true
                ClipboardSearch.matches("微信公众号", "weixin", noTable) shouldBe false
            }
        }

        Given("过滤列表") {
            val beans =
                listOf(
                    DatabaseBean(id = 1, text = "微信公众号文章", time = 300),
                    DatabaseBean(id = 2, text = "银行卡号 6222 0000", time = 200),
                    DatabaseBean(id = 3, text = "Cooking recipe", time = 100, pinned = true),
                )
            Then("按拼音首字母筛出对应条目且保持原顺序") {
                ClipboardSearch.filter(beans, "wx", pinyin).map { it.id } shouldBe listOf(1)
                ClipboardSearch.filter(beans, "yhk", pinyin).map { it.id } shouldBe listOf(2)
            }
            Then("按文字筛出英文条目，保留 pinned 标记") {
                val result = ClipboardSearch.filter(beans, "cook", pinyin)
                result.map { it.id } shouldBe listOf(3)
                result.first().pinned shouldBe true
            }
            Then("空查询返回原列表（同一对象）") {
                ClipboardSearch.filter(beans, "", pinyin) shouldBe beans
            }
            Then("无命中返回空") {
                ClipboardSearch.filter(beans, "zzz", pinyin) shouldNotBe null
                ClipboardSearch.filter(beans, "zzz", pinyin).size shouldBe 0
            }
        }
    })
