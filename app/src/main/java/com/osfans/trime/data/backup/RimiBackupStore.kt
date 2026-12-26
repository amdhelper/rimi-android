/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.backup

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.osfans.trime.BuildConfig
import com.osfans.trime.data.rimi.BlockedCandidates

/**
 * 备份导出/导入的安卓落地层（P2-8）。
 *
 * 备份内容 = 默认 SharedPreferences 里的设置项（凭证/设备专属 key 过滤掉）+
 * 已屏蔽候选词表（与桌面 `blocked_candidates.txt` 同语义）。
 * 恢复时本机已有且不同的设置项列为冲突，由调用方让用户确认「覆盖 / 只补缺 / 取消」。
 */
object RimiBackupStore {
    fun export(context: Context): RimiBackup =
        RimiBackup(
            platform = "android",
            appVersion = BuildConfig.BUILD_VERSION_NAME,
            exportedAt = System.currentTimeMillis(),
            settings = currentSettings(context),
            blockedCandidates = runCatching { BlockedCandidates.list() }.getOrDefault(emptyList()),
        )

    fun currentSettings(context: Context): RimiBackupSettings =
        readSettings(PreferenceManager.getDefaultSharedPreferences(context))

    /**
     * 应用备份。返回实际写入的设置项数量。
     *
     * - [overwrite] = true：备份值覆盖本机同 key 设置；
     * - [overwrite] = false：只补本机没有的 key（冲突项保持本机值）；
     * - 已屏蔽候选始终取并集（不删本机已有屏蔽词）。
     */
    fun apply(
        context: Context,
        backup: RimiBackup,
        overwrite: Boolean,
    ): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val incoming = backup.settings.sanitized()
        val local = readSettings(prefs)
        val mergedMap = backup.mergedWith(local, overwrite).asMap()
        val editor = prefs.edit()
        var applied = 0
        for (key in incoming.asMap().keys) {
            val value = mergedMap[key] ?: continue
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                else -> continue
            }
            applied++
        }
        editor.apply()

        val incomingBlocked =
            backup.blockedCandidates
                .map { BlockedCandidates.normalize(it) }
                .filter { it.isNotEmpty() }
        if (incomingBlocked.isNotEmpty()) {
            val localBlocked = runCatching { BlockedCandidates.list() }.getOrDefault(emptyList())
            val mergedWords = LinkedHashSet<String>().apply {
                addAll(localBlocked)
                addAll(incomingBlocked)
            }.toList()
            if (mergedWords.size != localBlocked.size) {
                runCatching { BlockedCandidates.save(BlockedCandidates.defaultFile(), mergedWords) }
            }
        }
        return applied
    }

    private fun readSettings(prefs: SharedPreferences): RimiBackupSettings {
        val out = LinkedHashMap<String, Any>()
        prefs.all.forEach { (key, value) ->
            if (value == null) return@forEach
            if (value is Boolean || value is Int || value is Long || value is Float || value is String) {
                out[key] = value
            }
        }
        return RimiBackupSettings.fromMap(out).sanitized()
    }
}
