/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import com.osfans.trime.R
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegateFragment
import com.osfans.trime.ui.clipboard.ClipboardSearchActivity
import com.osfans.trime.util.addPreference
import com.osfans.trime.util.startActivity
import com.osfans.trime.util.toast

/**
 * 剪贴板设置（剪贴板深功能，0.1.35）：
 * - 「搜索剪贴板」入口（文字 + 拼音全拼/首字母）
 * - 「短信验证码自动复制」开关：开启前先要 RECEIVE_SMS 权限，授权成功才写入开关
 */
class ClipboardSettingsFragment : PreferenceDelegateFragment(AppPrefs.defaultInstance().clipboard) {
    companion object {
        private const val REQ_RECEIVE_SMS = 7301
    }

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        super.onCreatePreferences(savedInstanceState, rootKey)
        findPreference<Preference>(AppPrefs.Clipboard.CLIPBOARD_SMS_OTP)?.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue as? Boolean ?: return@setOnPreferenceChangeListener false
            if (!enable) return@setOnPreferenceChangeListener true
            if (ContextCompat.checkSelfPermission(
                    requireContext(),
                    Manifest.permission.RECEIVE_SMS,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                return@setOnPreferenceChangeListener true
            }
            // 没权限：先弹系统授权，批准后在 onRequestPermissionsResult 里写开关
            requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS), REQ_RECEIVE_SMS)
            false
        }
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        screen.addPreference(
            R.string.clipboard_search_title,
            R.string.clipboard_search_settings_summary,
            R.drawable.ic_baseline_search_24,
        ) {
            startActivity<ClipboardSearchActivity>()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_RECEIVE_SMS) return
        val ctx = context ?: return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            AppPrefs.defaultInstance().clipboard.clipboardSmsOtp.setValue(true)
            findPreference<Preference>(AppPrefs.Clipboard.CLIPBOARD_SMS_OTP)?.let {
                (it as? androidx.preference.SwitchPreference)?.isChecked = true
            }
        } else {
            ctx.toast(R.string.clipboard_sms_otp_denied)
        }
    }
}
