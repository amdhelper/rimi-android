/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import com.osfans.trime.data.db.DatabaseBean

/**
 * 剪贴板搜索（剪贴板深功能：文字 + 拼音）。
 *
 * 匹配规则（对每条剪贴板文本）：
 * 1. 原文字面包含（忽略大小写与空白/标点），如 `weixin`、`123456`、`微信`；
 * 2. 全拼包含，如 `weixin` 命中「微信」、`xin` 命中「微信」；
 * 3. 拼音首字母包含，如 `wx` 命中「微信」、`gzh` 命中「公众号」。
 *
 * 纯逻辑：拼音表由调用方以 `(Char) -> String?` 注入（生产=ChinesePinyinHelper.pinyinOf），
 * JVM 单测直接喂假表。
 */
object ClipboardSearch {
    /** 只保留字母/数字并转小写：查询与原文同一口径（去空格/标点/引号）。 */
    fun normalize(input: String): String =
        buildString(input.length) {
            for (ch in input) {
                if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
            }
        }

    fun matches(
        text: String,
        query: String,
        pinyin: (Char) -> String?,
    ): Boolean {
        val q = normalize(query)
        if (q.isEmpty()) return true
        if (normalize(text).contains(q)) return true
        val full = StringBuilder()
        val initials = StringBuilder()
        for (ch in text) {
            if (ch.code < 128) {
                if (ch.isLetterOrDigit()) {
                    full.append(ch.lowercaseChar())
                    initials.append(ch.lowercaseChar())
                }
                continue
            }
            val clean = pinyin(ch)?.lowercase()?.filter { it in 'a'..'z' }.orEmpty()
            if (clean.isEmpty()) continue
            full.append(clean)
            initials.append(clean.first())
        }
        return full.contains(q) || initials.contains(q)
    }

    fun filter(
        beans: List<DatabaseBean>,
        query: String,
        pinyin: (Char) -> String?,
    ): List<DatabaseBean> {
        if (normalize(query).isEmpty()) return beans
        return beans.filter { matches(it.text.orEmpty(), query, pinyin) }
    }
}
