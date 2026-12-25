/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.caption

import android.content.Context
import com.osfans.trime.util.appContext

/**
 * 实时字幕偏好：叫人名名单 + 命中是否振动（SharedPreferences，默认开）。
 *
 * 名单原始串保存（用户输入原样保留），读取时 [CaptionPrefs.names] 解析成列表。
 */
object CaptionPrefs {
    private const val PREFS = "rimi_live_captions"
    private const val KEY_NAMES = "names"
    private const val KEY_VIBRATE = "vibrate_on_name"

    private val prefs by lazy { appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    fun namesRaw(): String = prefs.getString(KEY_NAMES, "") ?: ""

    fun setNamesRaw(raw: String) {
        prefs.edit().putString(KEY_NAMES, raw).apply()
    }

    fun names(): List<String> = CaptionNameMatcher.parseNames(namesRaw())

    var vibrateOnName: Boolean
        get() = prefs.getBoolean(KEY_VIBRATE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_VIBRATE, value).apply()
        }
}
