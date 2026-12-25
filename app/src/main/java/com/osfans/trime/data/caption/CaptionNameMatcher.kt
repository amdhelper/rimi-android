/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

/**
 * 实时字幕「叫人名振动」：名字名单解析 + 命中匹配（纯 Kotlin，JVM 可测）。
 *
 * 名单用逗号/顿号/分号/换行/空白分隔，去重保序；匹配对拉丁大小写不敏感。
 * 中文名字 1 字（如「爸」）容易误触发，UI 提示用户写 2 字以上——这里不做硬限制。
 */
object CaptionNameMatcher {
    fun parseNames(raw: String): List<String> = raw.split(',', '，', '、', ';', '；', '\n', '\r', ' ', '\t')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    fun match(
        text: String,
        names: List<String>,
    ): List<String> {
        if (text.isBlank() || names.isEmpty()) return emptyList()
        return names.filter { text.contains(it, ignoreCase = true) }
    }
}
