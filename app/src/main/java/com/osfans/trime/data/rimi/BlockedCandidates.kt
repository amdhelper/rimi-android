/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import com.osfans.trime.core.data.DataManager
import java.io.File

/**
 * 屏蔽候选词表（CyIME 对标 P1-5，2026-12-26 爸爸令）。
 *
 * 候选栏长按 →「屏蔽该词」把候选文本写进 RIME 用户目录 `blocked_candidates.txt`；
 * lua 滤镜 `block_candidates_filter.lua` 在引擎候选流里整条丢掉命中词（下标/翻页/展开窗
 * 仍与引擎菜单对齐），每次出候选都重读文件，所以写入后只要刷新候选就立即生效。
 *
 * 格式与桌面端 `rimi-block` 命令一致：每行一个词，`#` 开头为注释，空行忽略。
 * 「设置 → 已屏蔽候选」页可逐条恢复或清空。
 */
object BlockedCandidates {
    const val FILE_NAME = "blocked_candidates.txt"
    private const val HEADER =
        "# rimi 屏蔽候选词表（每行一个词；rimi-block / 安卓「已屏蔽候选」页管理）\n"

    /** Android 端的清单文件（RIME 用户目录，lua 滤镜也从这里读）。 */
    fun defaultFile(): File = File(DataManager.userDataDir, FILE_NAME)

    /** 解析词表：trim、去 BOM、跳过空行/注释、保序去重。 */
    fun parse(text: String): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in text.split('\n')) {
            val w = raw.trim().removePrefix("\uFEFF").trim()
            if (w.isEmpty() || w.startsWith("#")) continue
            if (!seen.add(w)) continue
            out.add(w)
        }
        return out
    }

    fun serialize(words: List<String>): String = buildString {
        append(HEADER)
        for (w in words) append(w).append('\n')
    }

    /** 规整一个候选词：禁止换行/制表符（破坏行格式），去首尾空白。 */
    fun normalize(word: String): String =
        word.trim().replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()

    fun load(file: File): List<String> = if (file.isFile) parse(file.readText(Charsets.UTF_8)) else emptyList()

    fun blockedSet(file: File): Set<String> = load(file).toHashSet()

    fun add(
        file: File,
        word: String,
    ): List<String> {
        val w = normalize(word)
        val words = load(file).toMutableList()
        if (w.isNotEmpty() && !words.contains(w)) words.add(w)
        save(file, words)
        return words
    }

    fun remove(
        file: File,
        word: String,
    ): List<String> {
        val w = normalize(word)
        val words = load(file).toMutableList()
        words.removeAll { it == w }
        save(file, words)
        return words
    }

    fun clear(file: File): List<String> {
        save(file, emptyList())
        return emptyList()
    }

    /** 原子写：先写 .tmp 再 rename，避免 lua 滤镜读到写一半的文件。 */
    fun save(
        file: File,
        words: List<String>,
    ) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(serialize(words), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            // 少数文件系统 rename 覆盖失败：退回直接写
            file.writeText(serialize(words), Charsets.UTF_8)
            tmp.delete()
        }
    }

    // ---- App 便捷入口（操作默认文件） ----

    fun list(): List<String> = load(defaultFile())

    fun count(): Int = list().size

    fun block(word: String): List<String> = add(defaultFile(), word)

    fun restore(word: String): List<String> = remove(defaultFile(), word)

    fun clearAll(): List<String> = clear(defaultFile())
}
