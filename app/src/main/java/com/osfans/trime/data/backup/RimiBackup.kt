/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 跨端备份 JSON schema（P2-8 备份与安全姿态）。
 *
 * 顶层结构固定为 `format` / `version` / `platform` / `app_version` / `exported_at` /
 * `settings` / `blocked_candidates`；其它端可只读取自己认识的字段：
 * `blocked_candidates` 与桌面端 `blocked_candidates.txt` 同一词表语义，
 * `settings` 按平台键值对存放（当前仅安卓端写入）。
 *
 * 备份**不含任何凭证**：令牌/密钥/种子一类 key 在导出与导入两侧都会被过滤。
 */
@Serializable
data class RimiBackupSettings(
    val booleans: Map<String, Boolean> = emptyMap(),
    val ints: Map<String, Int> = emptyMap(),
    val longs: Map<String, Long> = emptyMap(),
    val floats: Map<String, Float> = emptyMap(),
    val strings: Map<String, String> = emptyMap(),
) {
    val total: Int
        get() = booleans.size + ints.size + longs.size + floats.size + strings.size

    fun asMap(): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        booleans.forEach { (k, v) -> out[k] = v }
        ints.forEach { (k, v) -> out[k] = v }
        longs.forEach { (k, v) -> out[k] = v }
        floats.forEach { (k, v) -> out[k] = v }
        strings.forEach { (k, v) -> out[k] = v }
        return out
    }

    /** 过滤凭证类与设备专属 key，返回净化后的副本。 */
    fun sanitized(): RimiBackupSettings = fromMap(asMap().filterKeys { !RimiBackup.isSensitiveKey(it) })

    companion object {
        fun fromMap(map: Map<String, Any>): RimiBackupSettings {
            val booleans = LinkedHashMap<String, Boolean>()
            val ints = LinkedHashMap<String, Int>()
            val longs = LinkedHashMap<String, Long>()
            val floats = LinkedHashMap<String, Float>()
            val strings = LinkedHashMap<String, String>()
            map.forEach { (k, v) ->
                when (v) {
                    is Boolean -> booleans[k] = v
                    is Int -> ints[k] = v
                    is Long -> longs[k] = v
                    is Float -> floats[k] = v
                    is String -> strings[k] = v
                }
            }
            return RimiBackupSettings(booleans, ints, longs, floats, strings)
        }
    }
}

data class BackupConflict(
    val key: String,
    val local: String,
    val incoming: String,
)

data class BackupDiff(
    /** 本机没有、备份里有的设置项数量。 */
    val additions: Int,
    /** 本机已有且与备份不同的设置项。 */
    val conflicts: List<BackupConflict>,
    /** 本机已有且与备份相同的设置项数量。 */
    val unchanged: Int,
) {
    val hasChanges: Boolean
        get() = additions > 0 || conflicts.isNotEmpty()
}

@Serializable
data class RimiBackup(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val platform: String = "android",
    val appVersion: String = "",
    val exportedAt: Long = 0L,
    val settings: RimiBackupSettings = RimiBackupSettings(),
    val blockedCandidates: List<String> = emptyList(),
) {
    fun diffAgainst(local: RimiBackupSettings): BackupDiff = diff(local, settings.sanitized())

    /**
     * 合并设置：`overwrite=true` 时备份值覆盖本机冲突项；`false` 时只补本机缺失项。
     */
    fun mergedWith(
        local: RimiBackupSettings,
        overwrite: Boolean,
    ): RimiBackupSettings {
        val incoming = settings.sanitized().asMap()
        val merged = local.asMap().toMutableMap()
        incoming.forEach { (k, v) ->
            if (overwrite || !merged.containsKey(k)) merged[k] = v
        }
        return RimiBackupSettings.fromMap(merged)
    }

    fun encode(): String = json.encodeToString(this)

    companion object {
        const val FORMAT = "rimi-backup"
        const val VERSION = 1

        /**
         * 不随备份迁移的 key：凭证类（绝不进备份）与设备专属（跨机无效）。
         */
        private val SENSITIVE_PARTS =
            listOf("token", "secret", "passwd", "password", "credential", "cookie", "seed", "private", "apikey", "api_key", "jwt")
        private val DEVICE_ONLY_KEYS = setOf("profile_external_rime_tree_uri")

        fun isSensitiveKey(key: String): Boolean {
            val lower = key.lowercase()
            if (lower in DEVICE_ONLY_KEYS) return true
            return SENSITIVE_PARTS.any { lower.contains(it) }
        }

        fun diff(
            local: RimiBackupSettings,
            incoming: RimiBackupSettings,
        ): BackupDiff {
            val localMap = local.asMap()
            var additions = 0
            var unchanged = 0
            val conflicts = ArrayList<BackupConflict>()
            incoming.sanitized().asMap().forEach { (k, v) ->
                val localValue = localMap[k]
                when {
                    localValue == null -> additions++
                    localValue == v -> unchanged++
                    else -> conflicts += BackupConflict(k, localValue.toString(), v.toString())
                }
            }
            return BackupDiff(additions, conflicts, unchanged)
        }

        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                prettyPrint = true
            }

        /** 解析并校验备份；格式/版本不对或内容损坏直接抛异常（调用方提示用户）。 */
        fun decode(text: String): RimiBackup {
            val backup = json.decodeFromString<RimiBackup>(text)
            require(backup.format == FORMAT) { "不是 rimi 备份文件（format=${backup.format}）" }
            require(backup.version in 1..VERSION) { "不支持的备份版本（version=${backup.version}）" }
            return backup
        }
    }
}
