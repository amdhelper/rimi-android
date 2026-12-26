/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.Keep
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import com.osfans.trime.R
import com.osfans.trime.data.backup.BackupDiff
import com.osfans.trime.data.backup.RimiBackup
import com.osfans.trime.data.backup.RimiBackupStore
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.data.prefs.PreferenceDelegateFragment
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.addPreference
import com.osfans.trime.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AdvancedSettingsFragment : PreferenceDelegateFragment(AppPrefs.defaultInstance().advanced) {

    private val trackedDialogs = mutableListOf<AlertDialog>()

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) doExport(uri)
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) doImport(uri)
        }

    private val uiMode = AppPrefs.defaultInstance().advanced.uiMode

    private val showAppIcon = AppPrefs.defaultInstance().advanced.showAppIcon

    @Keep
    private val onUiModeChange = PreferenceDelegate.OnChangeListener<AppPrefs.Advanced.UiMode> { _, v ->
        val mode = when (v) {
            AppPrefs.Advanced.UiMode.AUTO -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            AppPrefs.Advanced.UiMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppPrefs.Advanced.UiMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    @Keep
    private val onShowAppIconChange = PreferenceDelegate.OnChangeListener<Boolean> { _, v ->
        showAppIcon(requireContext(), v)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uiMode.registerOnChangeListener(onUiModeChange)
        showAppIcon.registerOnChangeListener(onShowAppIconChange)
    }

    override fun onDestroy() {
        uiMode.unregisterOnChangeListener(onUiModeChange)
        showAppIcon.unregisterOnChangeListener(onShowAppIconChange)
        super.onDestroy()
    }

    override fun onDestroyView() {
        trackedDialogs.toList().forEach { runCatching { it.dismiss() } }
        trackedDialogs.clear()
        super.onDestroyView()
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        // P2-8 备份与恢复（JSON schema 见 RimiBackup）
        screen.addCategory(R.string.backup_title) {
            isIconSpaceReserved = false
            addPreference(
                title = R.string.backup_export_title,
                summary = getString(R.string.backup_export_summary),
                onClick = { exportLauncher.launch(defaultBackupFileName()) },
            )
            addPreference(
                title = R.string.backup_import_title,
                summary = getString(R.string.backup_import_summary),
                onClick = {
                    importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                },
            )
        }
    }

    private fun AlertDialog.showTracked(): AlertDialog {
        trackedDialogs += this
        setOnDismissListener { trackedDialogs.remove(this) }
        show()
        return this
    }

    private fun defaultBackupFileName(): String =
        "rimi-backup-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".json"

    private fun doExport(uri: Uri) {
        val ctx = context ?: return
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val backup = RimiBackupStore.export(ctx.applicationContext)
                    val bytes = backup.encode().toByteArray(Charsets.UTF_8)
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                        ?: error("无法打开目标文件")
                    backup
                }
            }.onSuccess { backup ->
                ctx.toast(
                    ctx.getString(R.string.backup_export_done, backup.settings.total, backup.blockedCandidates.size),
                )
            }.onFailure {
                ctx.toast(ctx.getString(R.string.backup_export_failed, it.message ?: it.toString()))
            }
        }
    }

    private fun doImport(uri: Uri) {
        val ctx = context ?: return
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val text =
                        ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            ?: error("无法打开备份文件")
                    val backup = RimiBackup.decode(text)
                    val diff = backup.diffAgainst(RimiBackupStore.currentSettings(ctx))
                    backup to diff
                }
            }.onSuccess { (backup, diff) ->
                showImportConfirm(backup, diff)
            }.onFailure {
                ctx.toast(ctx.getString(R.string.backup_import_failed, it.message ?: it.toString()))
            }
        }
    }

    private fun showImportConfirm(
        backup: RimiBackup,
        diff: BackupDiff,
    ) {
        val ctx = context ?: return
        val date =
            if (backup.exportedAt > 0) {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(backup.exportedAt))
            } else {
                "-"
            }
        val message =
            buildString {
                append(
                    ctx.getString(
                        R.string.backup_import_confirm_message,
                        backup.platform,
                        backup.appVersion,
                        date,
                        backup.settings.sanitized().total,
                        diff.conflicts.size,
                        diff.additions,
                        diff.unchanged,
                        backup.blockedCandidates.size,
                    ),
                )
                diff.conflicts.take(5).forEach { c ->
                    append(ctx.getString(R.string.backup_import_conflict_sample, c.key, c.local, c.incoming))
                }
                if (diff.conflicts.size > 5) {
                    append(ctx.getString(R.string.backup_import_more_conflicts, diff.conflicts.size - 5))
                }
            }
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.backup_import_confirm_title)
            .setMessage(message)
            .setPositiveButton(R.string.backup_import_overwrite) { _, _ -> applyBackup(backup, overwrite = true) }
            .setNeutralButton(R.string.backup_import_add_only) { _, _ -> applyBackup(backup, overwrite = false) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .showTracked()
    }

    private fun applyBackup(
        backup: RimiBackup,
        overwrite: Boolean,
    ) {
        val ctx = context ?: return
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    RimiBackupStore.apply(ctx.applicationContext, backup, overwrite)
                }
            }.onSuccess { applied ->
                ctx.toast(ctx.getString(R.string.backup_import_done, applied))
                // 设置项值已变：重建当前页，界面立刻显示恢复后的值
                runCatching { onCreatePreferences(null, null) }
            }.onFailure {
                ctx.toast(ctx.getString(R.string.backup_import_failed, it.message ?: it.toString()))
            }
        }
    }

    companion object {
        private const val SETTINGS_ACTIVITY_NAME = "com.osfans.trime.MainLauncherAlias"

        fun showAppIcon(context: Context, enable: Boolean) {
            val state = if (enable) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, SETTINGS_ACTIVITY_NAME),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
