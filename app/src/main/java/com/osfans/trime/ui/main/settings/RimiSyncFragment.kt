/*
 * SPDX-FileCopyrightText: 2026 Zoom IME contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import com.osfans.trime.R
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.data.caption.CaptionPrefs
import com.osfans.trime.data.caption.RimiSpeaker
import com.osfans.trime.data.caption.RimiVad
import com.osfans.trime.data.rimi.RimiCloud
import com.osfans.trime.data.rimi.RimiDictSync
import com.osfans.trime.data.rimi.RimiLoginRequest
import com.osfans.trime.data.rimi.RimiOfflineAsr
import com.osfans.trime.ui.caption.CaptionOverlayService
import com.osfans.trime.ui.caption.LiveCaptionsActivity
import com.osfans.trime.ui.common.PaddingPreferenceFragment
import com.osfans.trime.ui.common.withLoadingDialog
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.addPreference
import com.osfans.trime.util.customFormatTimeInDefault
import com.osfans.trime.util.toast
import com.osfans.trime.worker.RimiCloudSyncWork
import kotlinx.coroutines.launch

/**
 * 非全盲视障优化输入法云同步设置页：wumi 账户登录 + 词库双向同步（M3）。
 */
class RimiSyncFragment : PaddingPreferenceFragment() {
    companion object {
        private const val REQ_CAPTION_OVERLAY_AUDIO = 7102
    }

    private lateinit var accountPreference: Preference
    private lateinit var logoutPreference: Preference
    private lateinit var syncNowPreference: Preference
    private lateinit var autoSyncPreference: SwitchPreferenceCompat
    private lateinit var screenOffOnlyPreference: SwitchPreferenceCompat
    private lateinit var intervalPreference: EditTextIntPreference
    private lateinit var statusPreference: Preference
    private lateinit var serverPreference: Preference
    private lateinit var voicePermissionPreference: Preference
    private lateinit var offlineAsrFallbackPreference: SwitchPreferenceCompat
    private lateinit var offlineModelPreference: Preference
    private lateinit var offlineModelDeletePreference: Preference
    private var offlineModelDownloading = false
    private lateinit var speakerDiarizePreference: SwitchPreferenceCompat
    private lateinit var speakerModelPreference: Preference
    private lateinit var speakerModelDeletePreference: Preference
    private var speakerModelDownloading = false
    private lateinit var sileroVadPreference: SwitchPreferenceCompat
    private lateinit var sileroModelPreference: Preference
    private lateinit var sileroModelDeletePreference: Preference
    private var sileroModelDownloading = false

    /**
     * 手动创建的对话框挂在 Activity 窗口上，不会随 Fragment 销毁。
     * Fragment 被导航替换后，旧对话框仍留在屏幕上，点按钮会回到已 detach 的
     * 旧实例执行 `requireContext` → IllegalStateException 崩进程
     * （真机实测：`Fragment RimiSyncFragment ... not attached to a context`）。
     * 所以这里统一登记，onDestroyView 时全部收掉。
     */
    private val trackedDialogs = mutableListOf<AlertDialog>()
    private var loginDialog: AlertDialog? = null

    private fun AlertDialog.showTracked(): AlertDialog {
        trackedDialogs += this
        setOnDismissListener { trackedDialogs.remove(this) }
        show()
        return this
    }

    override fun onDestroyView() {
        trackedDialogs.toList().forEach { runCatching { it.dismiss() } }
        trackedDialogs.clear()
        loginDialog = null
        super.onDestroyView()
    }

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        val ctx = requireContext()
        preferenceScreen =
            preferenceManager.createPreferenceScreen(ctx).apply {
                addCategory(R.string.rimi_cloud_account) {
                    isIconSpaceReserved = false
                    addPreference(
                        Preference(ctx).apply {
                            accountPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_account_title)
                            setOnPreferenceClickListener {
                                if (RimiCloud.isLoggedIn) {
                                    context.toast(R.string.rimi_cloud_already_logged_in)
                                } else {
                                    promptLogin()
                                }
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            logoutPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_logout)
                            setOnPreferenceClickListener {
                                confirmLogout()
                                true
                            }
                        },
                    )
                }
                addCategory(R.string.rimi_cloud_sync_category) {
                    isIconSpaceReserved = false
                    addPreference(
                        Preference(ctx).apply {
                            syncNowPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_sync_now)
                            setSummary(R.string.rimi_cloud_sync_now_summary)
                            setOnPreferenceClickListener {
                                syncNow()
                                true
                            }
                        },
                    )
                    addPreference(
                        SwitchPreferenceCompat(ctx).apply {
                            autoSyncPreference = this
                            key = "rimi_cloud_auto_sync"
                            isPersistent = false
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_auto_sync)
                            setSummary(R.string.rimi_cloud_auto_sync_summary)
                            setOnPreferenceChangeListener { _, newValue ->
                                RimiCloud.autoSync = newValue as Boolean
                                RimiCloudSyncWork.restart(context)
                                true
                            }
                        },
                    )
                    addPreference(
                        SwitchPreferenceCompat(ctx).apply {
                            screenOffOnlyPreference = this
                            key = "rimi_cloud_screen_off_only"
                            isPersistent = false
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_screen_off_only)
                            setSummary(R.string.rimi_cloud_screen_off_only_summary)
                            setOnPreferenceChangeListener { _, newValue ->
                                RimiCloud.syncOnlyWhenScreenOff = newValue as Boolean
                                RimiCloudSyncWork.restart(context)
                                true
                            }
                        },
                    )
                    addPreference(
                        EditTextIntPreference(ctx).apply {
                            intervalPreference = this
                            key = "rimi_cloud_sync_interval_pref"
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_sync_interval)
                            min = RimiCloud.MIN_SYNC_INTERVAL_MINUTES
                            unit = getString(R.string.rimi_cloud_minutes)
                            setDefaultValue(RimiCloud.syncIntervalMinutes)
                            summaryProvider = EditTextIntPreference.SimpleSummaryProvider
                            setOnPreferenceChangeListener { _, newValue ->
                                val minutes = newValue as? Int ?: return@setOnPreferenceChangeListener false
                                RimiCloud.syncIntervalMinutes = minutes
                                RimiCloudSyncWork.restart(context)
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            statusPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_status)
                        },
                    )
                }
                addCategory(R.string.rimi_cloud_server_category) {
                    isIconSpaceReserved = false
                    addPreference(
                        Preference(ctx).apply {
                            serverPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_cloud_server)
                            setOnPreferenceClickListener {
                                promptServer()
                                true
                            }
                        },
                    )
                }
                addCategory(R.string.rimi_voice_category) {
                    isIconSpaceReserved = false
                    addPreference(
                        Preference(ctx).apply {
                            voicePermissionPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_voice_permission)
                            setOnPreferenceClickListener {
                                if (ContextCompat.checkSelfPermission(
                                        ctx,
                                        Manifest.permission.RECORD_AUDIO,
                                    ) == PackageManager.PERMISSION_GRANTED
                                ) {
                                    ctx.toast(R.string.rimi_voice_permission_granted)
                                } else {
                                    activity?.let { act ->
                                        XXPermissions
                                            .with(act)
                                            .permission(Permission.RECORD_AUDIO)
                                            .request(null)
                                    }
                                }
                                true
                            }
                        },
                    )
                    // 🔥 2026-12-25 离线语音兜底（P1-4）：云端不可用/额度用尽 → 本机 SenseVoice
                    addPreference(
                        SwitchPreferenceCompat(ctx).apply {
                            offlineAsrFallbackPreference = this
                            key = "rimi_offline_asr_fallback"
                            isPersistent = false
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_offline_asr_fallback)
                            setSummary(R.string.rimi_offline_asr_fallback_summary)
                            setOnPreferenceChangeListener { _, newValue ->
                                RimiOfflineAsr.fallbackEnabled = newValue as Boolean
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            offlineModelPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_offline_model)
                            setOnPreferenceClickListener {
                                promptDownloadOfflineModel()
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            offlineModelDeletePreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_offline_model_delete)
                            setOnPreferenceClickListener {
                                confirmDeleteOfflineModel()
                                true
                            }
                        },
                    )
                    // P2-6 悬浮字幕（2026-12-26）：任意界面（视频/会议/通话）上层可拖动大字幕条
                    addPreference(
                        Preference(ctx).apply {
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_caption_overlay)
                            setSummary(R.string.rimi_caption_overlay_summary)
                            setOnPreferenceClickListener {
                                onStartCaptionOverlay()
                                true
                            }
                        },
                    )
                    // P2-6 实时字幕：离线 VAD + SenseVoice 大字幕 + 叫人名振动
                    addPreference(
                        Preference(ctx).apply {
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_live_captions)
                            setSummary(R.string.rimi_live_captions_summary)
                            setOnPreferenceClickListener {
                                startActivity(Intent(ctx, LiveCaptionsActivity::class.java))
                                true
                            }
                        },
                    )
                    // P2-6 声纹分说话人（CAM++）：开关 + 模型下载/删除（2026-12-26）
                    addPreference(
                        SwitchPreferenceCompat(ctx).apply {
                            speakerDiarizePreference = this
                            key = "rimi_caption_diarize"
                            isPersistent = false
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_caption_diarize)
                            setSummary(R.string.rimi_caption_diarize_summary)
                            setOnPreferenceChangeListener { _, newValue ->
                                CaptionPrefs.diarize = newValue as Boolean
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            speakerModelPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_speaker_model)
                            setOnPreferenceClickListener {
                                promptDownloadSpeakerModel()
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            speakerModelDeletePreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_speaker_model_delete)
                            setOnPreferenceClickListener {
                                confirmDeleteSpeakerModel()
                                true
                            }
                        },
                    )
                    // P1-4 可选升级：Silero 神经网络 VAD（模型装好即自动启用，可关）
                    addPreference(
                        SwitchPreferenceCompat(ctx).apply {
                            sileroVadPreference = this
                            key = "rimi_caption_silero_vad"
                            isPersistent = false
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_caption_silero_vad)
                            setSummary(R.string.rimi_caption_silero_vad_summary)
                            setOnPreferenceChangeListener { _, newValue ->
                                CaptionPrefs.sileroVad = newValue as Boolean
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            sileroModelPreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_silero_vad_model)
                            setOnPreferenceClickListener {
                                promptDownloadSileroModel()
                                true
                            }
                        },
                    )
                    addPreference(
                        Preference(ctx).apply {
                            sileroModelDeletePreference = this
                            isIconSpaceReserved = false
                            setTitle(R.string.rimi_silero_vad_model_delete)
                            setOnPreferenceClickListener {
                                confirmDeleteSileroModel()
                                true
                            }
                        },
                    )
                }
            }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
        // 键盘语音入口点「去登录」→ 直接落到本页并立刻弹登录框（2026-11-04 爸爸反馈）
        if (RimiLoginRequest.consume() && !RimiCloud.isLoggedIn) {
            promptLogin()
        }
    }

    /** 「悬浮字幕」入口：模型 → 悬浮窗权限 → 录音权限 → 前台服务（缺哪步就引导哪步）。 */
    private fun onStartCaptionOverlay() {
        val ctx = context ?: return
        if (!RimiOfflineAsr.isInstalled()) {
            ctx.toast(R.string.captions_model_missing)
            return
        }
        if (!CaptionOverlayService.hasOverlayPermission(ctx)) {
            ctx.toast(R.string.captions_overlay_need_permission)
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${ctx.packageName}"),
                    ),
                )
            }
            return
        }
        if (!CaptionOverlayService.hasAudioPermission(ctx)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_CAPTION_OVERLAY_AUDIO)
            return
        }
        launchCaptionOverlay()
    }

    private fun launchCaptionOverlay() {
        val ctx = context ?: return
        CaptionOverlayService.start(ctx)
        ctx.toast(R.string.captions_overlay_started)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAPTION_OVERLAY_AUDIO) return
        val ctx = context ?: return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            launchCaptionOverlay()
        } else {
            ctx.toast(R.string.captions_permission_denied)
        }
    }

    private fun refreshUi() {
        if (!isAdded) return
        val ctx = context ?: return
        val loggedIn = RimiCloud.isLoggedIn
        accountPreference.summary =
            if (loggedIn) {
                val key = RimiCloud.publicKey.orEmpty()
                val short = if (key.length > 12) key.take(12) + "…" else key
                val level = RimiCloud.membershipLevel.ifEmpty { "—" }
                getString(R.string.rimi_cloud_account_logged_in, short, level)
            } else {
                getString(R.string.rimi_cloud_account_not_logged_in)
            }
        logoutPreference.isVisible = loggedIn
        syncNowPreference.isEnabled = loggedIn
        autoSyncPreference.isChecked = RimiCloud.autoSync
        autoSyncPreference.isEnabled = loggedIn
        screenOffOnlyPreference.isChecked = RimiCloud.syncOnlyWhenScreenOff
        screenOffOnlyPreference.isEnabled = loggedIn && RimiCloud.autoSync
        intervalPreference.isEnabled = loggedIn && RimiCloud.autoSync
        serverPreference.summary = RimiCloud.server
        voicePermissionPreference.summary =
            if (ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                getString(R.string.rimi_voice_permission_granted)
            } else {
                getString(R.string.rimi_voice_permission_denied)
            }
        offlineAsrFallbackPreference.isChecked = RimiOfflineAsr.fallbackEnabled
        val offlineInstalled = RimiOfflineAsr.isInstalled()
        offlineModelPreference.isEnabled = !offlineModelDownloading
        if (!offlineModelDownloading) {
            offlineModelPreference.summary =
                if (offlineInstalled) {
                    getString(R.string.rimi_offline_model_installed)
                } else {
                    getString(R.string.rimi_offline_model_not_installed)
                }
        }
        offlineModelDeletePreference.isVisible = offlineInstalled && !offlineModelDownloading
        offlineModelDeletePreference.isEnabled = !offlineModelDownloading
        val speakerInstalled = RimiSpeaker.isInstalled()
        speakerDiarizePreference.isChecked = CaptionPrefs.diarize
        speakerDiarizePreference.isEnabled = speakerInstalled
        speakerModelPreference.isEnabled = !speakerModelDownloading
        if (!speakerModelDownloading) {
            speakerModelPreference.summary =
                if (speakerInstalled) {
                    getString(R.string.rimi_speaker_model_installed)
                } else {
                    getString(R.string.rimi_speaker_model_not_installed)
                }
        }
        speakerModelDeletePreference.isVisible = speakerInstalled && !speakerModelDownloading
        speakerModelDeletePreference.isEnabled = !speakerModelDownloading
        val sileroInstalled = RimiVad.isInstalled()
        sileroVadPreference.isChecked = CaptionPrefs.sileroVad
        sileroVadPreference.isEnabled = sileroInstalled
        sileroModelPreference.isEnabled = !sileroModelDownloading
        if (!sileroModelDownloading) {
            sileroModelPreference.summary =
                if (sileroInstalled) {
                    getString(R.string.rimi_silero_vad_model_installed)
                } else {
                    getString(R.string.rimi_silero_vad_model_not_installed)
                }
        }
        sileroModelDeletePreference.isVisible = sileroInstalled && !sileroModelDownloading
        sileroModelDeletePreference.isEnabled = !sileroModelDownloading
        statusPreference.summary =
            when {
                !loggedIn -> getString(R.string.rimi_cloud_account_not_logged_in)

                RimiCloud.lastError.isNotEmpty() ->
                    getString(
                        R.string.rimi_cloud_last_error,
                        RimiCloud.lastError.take(160),
                    )

                RimiCloud.lastSyncAt > 0L -> {
                    val time = customFormatTimeInDefault("yyyy-MM-dd HH:mm", RimiCloud.lastSyncAt)
                    getString(R.string.rimi_cloud_last_sync, time) +
                        "\n" + RimiCloud.lastSyncDetail
                }

                else -> getString(R.string.rimi_cloud_never_synced)
            }
    }

    private fun promptLogin() {
        val ctx = context ?: return
        // 已经弹出登录框时不要再叠一层（onResume 的自动弹框与手动点击会撞车）
        if (loginDialog?.isShowing == true) return
        val input =
            EditText(ctx).apply {
                hint = getString(R.string.rimi_cloud_login_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                maxLines = 6
                gravity = Gravity.TOP or Gravity.START
            }
        val container =
            FrameLayout(ctx).apply {
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }
        val dialog =
            AlertDialog
                .Builder(ctx)
                .setTitle(R.string.rimi_cloud_login)
                .setMessage(R.string.rimi_cloud_login_message)
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    login(input.text.toString())
                }.create()
        dialog.setOnShowListener {
            // 直达登录页时用户下一步就是贴助记词：自动聚焦并拉起软键盘，少点一次
            input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        loginDialog = dialog
        dialog.showTracked()
    }

    private fun login(secret: String) {
        val ctx = context ?: return
        lifecycleScope.launch {
            var error: String? = null
            withLoadingDialog(ctx) {
                runCatching { RimiCloud.login(secret) }.onFailure { error = it.message ?: it.toString() }
            }
            if (error != null) {
                ctx.toast(getString(R.string.rimi_cloud_login_failed, error))
            } else {
                ctx.toast(R.string.rimi_cloud_login_success)
                RimiCloudSyncWork.restart(ctx)
                refreshUi()
                // 登录后立即拉一次云端词库，用户不用再找「立即同步」
                syncNow()
                return@launch
            }
            refreshUi()
        }
    }

    private fun confirmLogout() {
        val ctx = context ?: return
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_cloud_logout)
            .setMessage(R.string.rimi_cloud_logout_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                RimiCloud.logout()
                RimiCloudSyncWork.start(ctx)
                refreshUi()
            }.create()
            .showTracked()
    }

    private fun syncNow() {
        if (!RimiCloud.isLoggedIn) return
        val ctx = context ?: return
        lifecycleScope.launch {
            var report: RimiDictSync.Report? = null
            var error: String? = null
            withLoadingDialog(ctx) {
                val session = RimeDaemon.createSession(javaClass.name)
                try {
                    report = session.runOnReady { RimiDictSync.sync(this) }
                } catch (e: Exception) {
                    error = e.message ?: e.toString()
                } finally {
                    RimeDaemon.destroySession(javaClass.name)
                }
            }
            val result = report
            if (result != null) {
                ctx.toast(
                    getString(
                        R.string.rimi_cloud_sync_success,
                        result.pushed,
                        result.pulled,
                        result.applied,
                    ),
                )
            } else {
                error?.let { RimiCloud.recordError(it) }
                ctx.toast(getString(R.string.rimi_cloud_sync_failed, error ?: ""))
            }
            refreshUi()
        }
    }

    // ---------------- 离线语音模型（SenseVoice，2026-12-25 P1-4） ----------------

    private fun promptDownloadOfflineModel() {
        val ctx = context ?: return
        if (offlineModelDownloading) {
            ctx.toast(R.string.rimi_offline_model_downloading_busy)
            return
        }
        if (RimiOfflineAsr.isInstalled()) {
            ctx.toast(R.string.rimi_offline_model_installed)
            return
        }
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_offline_model)
            .setMessage(R.string.rimi_offline_model_download_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> downloadOfflineModel() }
            .create()
            .showTracked()
    }

    private fun downloadOfflineModel() {
        val ctx = context ?: return
        if (offlineModelDownloading) return
        offlineModelDownloading = true
        offlineModelPreference.isEnabled = false
        offlineModelPreference.summary = getString(R.string.rimi_offline_model_downloading, 0)
        lifecycleScope.launch {
            var error: String? = null
            try {
                RimiOfflineAsr.download { done, total ->
                    val pct = if (total > 0) ((done * 100) / total).toInt() else 0
                    activity?.runOnUiThread {
                        if (isAdded) {
                            offlineModelPreference.summary =
                                getString(R.string.rimi_offline_model_downloading, pct)
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
            offlineModelDownloading = false
            if (error != null) {
                ctx.toast(getString(R.string.rimi_offline_model_download_failed, error))
            } else {
                ctx.toast(R.string.rimi_offline_model_download_done)
            }
            refreshUi()
        }
    }

    private fun confirmDeleteOfflineModel() {
        val ctx = context ?: return
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_offline_model_delete)
            .setMessage(R.string.rimi_offline_model_delete_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                runCatching { RimiOfflineAsr.delete() }
                refreshUi()
            }.create()
            .showTracked()
    }

    // ---------------- 声纹模型（CAM++，2026-12-26 P2-6 声纹分说话人） ----------------

    private fun promptDownloadSpeakerModel() {
        val ctx = context ?: return
        if (speakerModelDownloading) {
            ctx.toast(R.string.rimi_offline_model_downloading_busy)
            return
        }
        if (RimiSpeaker.isInstalled()) {
            ctx.toast(R.string.rimi_speaker_model_installed)
            return
        }
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_speaker_model)
            .setMessage(R.string.rimi_speaker_model_download_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> downloadSpeakerModel() }
            .create()
            .showTracked()
    }

    private fun downloadSpeakerModel() {
        val ctx = context ?: return
        if (speakerModelDownloading) return
        speakerModelDownloading = true
        speakerModelPreference.isEnabled = false
        speakerModelPreference.summary = getString(R.string.rimi_offline_model_downloading, 0)
        lifecycleScope.launch {
            var error: String? = null
            try {
                RimiSpeaker.download { done, total ->
                    val pct = if (total > 0) ((done * 100) / total).toInt() else 0
                    activity?.runOnUiThread {
                        if (isAdded) {
                            speakerModelPreference.summary =
                                getString(R.string.rimi_offline_model_downloading, pct)
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
            speakerModelDownloading = false
            if (error != null) {
                ctx.toast(getString(R.string.rimi_speaker_model_download_failed, error))
            } else {
                ctx.toast(R.string.rimi_speaker_model_download_done)
            }
            refreshUi()
        }
    }

    private fun confirmDeleteSpeakerModel() {
        val ctx = context ?: return
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_speaker_model_delete)
            .setMessage(R.string.rimi_speaker_model_delete_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                runCatching { RimiSpeaker.delete() }
                refreshUi()
            }.create()
            .showTracked()
    }

    // ---------------- Silero 神经网络 VAD（P1-4 可选升级，2026-12-26） ----------------

    private fun promptDownloadSileroModel() {
        val ctx = context ?: return
        if (sileroModelDownloading) {
            ctx.toast(R.string.rimi_offline_model_downloading_busy)
            return
        }
        if (RimiVad.isInstalled()) {
            ctx.toast(R.string.rimi_silero_vad_model_installed)
            return
        }
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_silero_vad_model)
            .setMessage(R.string.rimi_silero_vad_model_download_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> downloadSileroModel() }
            .create()
            .showTracked()
    }

    private fun downloadSileroModel() {
        val ctx = context ?: return
        if (sileroModelDownloading) return
        sileroModelDownloading = true
        sileroModelPreference.isEnabled = false
        sileroModelPreference.summary = getString(R.string.rimi_offline_model_downloading, 0)
        lifecycleScope.launch {
            var error: String? = null
            try {
                RimiVad.download { done, total ->
                    val pct = if (total > 0) ((done * 100) / total).toInt() else 0
                    activity?.runOnUiThread {
                        if (isAdded) {
                            sileroModelPreference.summary =
                                getString(R.string.rimi_offline_model_downloading, pct)
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
            sileroModelDownloading = false
            if (error != null) {
                ctx.toast(getString(R.string.rimi_silero_vad_model_download_failed, error))
            } else {
                ctx.toast(R.string.rimi_silero_vad_model_download_done)
            }
            refreshUi()
        }
    }

    private fun confirmDeleteSileroModel() {
        val ctx = context ?: return
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_silero_vad_model_delete)
            .setMessage(R.string.rimi_silero_vad_model_delete_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                runCatching { RimiVad.delete() }
                refreshUi()
            }.create()
            .showTracked()
    }

    private fun promptServer() {
        val ctx = context ?: return
        val input =
            EditText(ctx).apply {
                setText(RimiCloud.server)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setSelection(text.length)
            }
        val container =
            FrameLayout(ctx).apply {
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.rimi_cloud_server)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                RimiCloud.server = input.text.toString()
                refreshUi()
            }.create()
            .showTracked()
    }
}
