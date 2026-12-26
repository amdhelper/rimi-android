/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.caption

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.osfans.trime.R
import com.osfans.trime.data.caption.CaptionPrefs
import com.osfans.trime.data.caption.LiveCaptionSession
import com.osfans.trime.data.caption.RimiSpeaker
import com.osfans.trime.data.rimi.RimiOfflineAsr
import com.osfans.trime.util.AppUtils

/**
 * 实时字幕（P2-6，2026-12-26）：大字号、深色高对比的全屏字幕页（视障友好）。
 *
 * 常驻录音 → [LiveCaptionSession]（能量 VAD 分段 + 离线 SenseVoice 转写）→
 * 每句大字追加、自动滚到底；句中出现「名单」里的名字（[CaptionPrefs.names]）时
 * 行首加 🔔 并振动（[CaptionPrefs.vibrateOnName]）。
 * 声纹分说话人（[RimiSpeaker] + [SpeakerClusterer]，需另装 28MB 声纹模型）：每句前加
 * 「说话人N：」；状态行右侧「声纹」按钮开关（[CaptionPrefs.diarize]），没装模型点了去设置页下载。
 *
 * 离线模型（239MB）未安装时显示下载引导（跳设置页「日弥云同步 → 语音」下载）。
 * 悬浮字幕（P2-6，2026-12-26）：状态行右侧「悬浮」→ [CaptionOverlayService] 在任意界面
 * （视频/会议/通话）上层显示可拖动大字幕条；本页先停内嵌录音避免双录音。
 */
class LiveCaptionsActivity : Activity() {
    companion object {
        private const val REQ_AUDIO = 7101
        private const val MAX_LINES = 80
        private val BG = 0xFF0B1220.toInt()
        private val PANEL = 0xFF111827.toInt()
        private val TEXT = 0xFFF8FAFC.toInt()
        private val MUTED = 0xFF94A3B8.toInt()
        private val ACCENT = 0xFF22C55E.toInt()
        private val DANGER = 0xFFF87171.toInt()
        private val STOP_BG = 0xFF7F1D1D.toInt()
        private val ACCENT_INK = 0xFF06210F.toInt()
    }

    private lateinit var statusView: TextView
    private lateinit var captionView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var toggleButton: TextView
    private lateinit var diarizeButton: TextView
    private lateinit var overlayButton: TextView
    private lateinit var modelPanel: LinearLayout

    private var session: LiveCaptionSession? = null
    private var running = false
    private var pendingOverlayStart = false
    private val lines = ArrayList<String>()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(
        bg: Int,
        radiusDp: Int,
        stroke: Int? = null,
    ): GradientDrawable =
        GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun makeButton(
        labelRes: Int,
        bg: Int,
        fg: Int,
    ): TextView =
        TextView(this).apply {
            setText(labelRes)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(fg)
            background = rounded(bg, 12)
            isClickable = true
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildRoot())
        lines.clear()
        captionView.setTextColor(MUTED)
        captionView.setText(R.string.captions_hint)
        if (!RimiOfflineAsr.isInstalled()) {
            statusView.setText(R.string.captions_model_missing)
            statusView.setTextColor(DANGER)
            modelPanel.visibility = View.VISIBLE
        } else {
            statusView.setText(R.string.captions_status_idle)
            statusView.setTextColor(MUTED)
        }
        updateToggle()
        updateDiarizeButton()
    }

    /** 「声纹」按钮：没装声纹模型先去下载；装了就直接开关分说话人。 */
    private fun onToggleDiarize() {
        if (!RimiSpeaker.isInstalled()) {
            Toast.makeText(this, R.string.captions_diarize_need_model, Toast.LENGTH_LONG).show()
            AppUtils.launchMainToRimiSync(this)
            return
        }
        CaptionPrefs.diarize = !CaptionPrefs.diarize
        updateDiarizeButton()
    }

    private fun updateDiarizeButton() {
        val installed = RimiSpeaker.isInstalled()
        val on = installed && CaptionPrefs.diarize
        diarizeButton.setText(if (on) R.string.captions_diarize_on else R.string.captions_diarize_off)
        diarizeButton.setTextColor(if (on) ACCENT_INK else TEXT)
        diarizeButton.background = rounded(if (on) ACCENT else PANEL, 10)
    }

    private fun buildRoot(): View {
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BG)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
        // targetSdk 35+ 强制 edge-to-edge：自己按 system bars 让出状态栏/手势条
        //（否则标题栏压在状态栏下面，2026-12-26 模拟器实测）。
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(dp(16) + bars.left, dp(12) + bars.top, dp(16) + bars.right, dp(12) + bars.bottom)
            insets
        }

        val header =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        val backBtn =
            makeButton(R.string.captions_back, PANEL, TEXT).apply {
                setOnClickListener { finish() }
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(44))
            }
        val title =
            TextView(this).apply {
                setText(R.string.captions_title)
                setTextColor(TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        val namesBtn =
            makeButton(R.string.captions_names, PANEL, TEXT).apply {
                setOnClickListener { promptNames() }
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(44))
            }
        header.addView(backBtn)
        header.addView(title)
        header.addView(namesBtn)
        root.addView(header)

        statusView =
            TextView(this).apply {
                setTextColor(MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(6), 0, dp(8))
            }
        val statusRow =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        statusRow.addView(
            statusView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        diarizeButton =
            makeButton(R.string.captions_diarize_on, PANEL, TEXT).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener { onToggleDiarize() }
            }
        statusRow.addView(
            diarizeButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        overlayButton =
            makeButton(R.string.captions_overlay_btn, PANEL, TEXT).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener { onOpenOverlay() }
            }
        statusRow.addView(
            overlayButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) },
        )
        root.addView(statusRow)

        scroll =
            ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                isFillViewport = true
            }
        captionView =
            TextView(this).apply {
                setTextColor(TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                setLineSpacing(dp(8).toFloat(), 1f)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
        scroll.addView(
            captionView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(scroll)

        modelPanel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                background = rounded(PANEL, 12, MUTED)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(10) }
            }
        val modelText =
            TextView(this).apply {
                setText(R.string.captions_model_missing_detail)
                setTextColor(TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
        val downloadBtn =
            makeButton(R.string.captions_go_download, ACCENT, ACCENT_INK).apply {
                setOnClickListener { AppUtils.launchMainToRimiSync(this@LiveCaptionsActivity) }
                layoutParams =
                    LinearLayout.LayoutParams(dp(160), dp(44)).apply { topMargin = dp(10) }
            }
        modelPanel.addView(modelText)
        modelPanel.addView(downloadBtn)
        root.addView(modelPanel)

        val bottom =
            LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        toggleButton =
            makeButton(R.string.captions_start, ACCENT, ACCENT_INK).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setOnClickListener { onToggle() }
                layoutParams = LinearLayout.LayoutParams(0, dp(60), 1f)
            }
        val clearBtn =
            makeButton(R.string.captions_clear, PANEL, TEXT).apply {
                setOnClickListener { clearLines() }
                layoutParams =
                    LinearLayout.LayoutParams(dp(96), dp(60)).apply { marginStart = dp(10) }
            }
        bottom.addView(toggleButton)
        bottom.addView(clearBtn)
        root.addView(bottom)
        return root
    }

    override fun onStop() {
        super.onStop()
        if (running) stopCaptions()
    }

    override fun onResume() {
        super.onResume()
        if (::diarizeButton.isInitialized) updateDiarizeButton()
    }

    private fun onToggle() {
        if (running) stopCaptions() else startWithPermission()
    }

    private fun startWithPermission() {
        if (!RimiOfflineAsr.isInstalled()) {
            modelPanel.visibility = View.VISIBLE
            statusView.setText(R.string.captions_model_missing)
            statusView.setTextColor(DANGER)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val granted =
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
                return
            }
        }
        startCaptions()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_AUDIO) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (pendingOverlayStart) {
                pendingOverlayStart = false
                launchOverlay()
            } else {
                startCaptions()
            }
        } else {
            pendingOverlayStart = false
            statusView.setText(R.string.captions_permission_denied)
            statusView.setTextColor(DANGER)
        }
    }

    /** 「悬浮」按钮：把字幕搬到任意界面顶层的悬浮条（先确保模型/悬浮窗权限/录音权限）。 */
    private fun onOpenOverlay() {
        if (!RimiOfflineAsr.isInstalled()) {
            modelPanel.visibility = View.VISIBLE
            statusView.setText(R.string.captions_model_missing)
            statusView.setTextColor(DANGER)
            return
        }
        if (!CaptionOverlayService.hasOverlayPermission(this)) {
            Toast.makeText(this, R.string.captions_overlay_need_permission, Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ),
                )
            }
            return
        }
        if (!CaptionOverlayService.hasAudioPermission(this)) {
            pendingOverlayStart = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        launchOverlay()
    }

    private fun launchOverlay() {
        if (running) stopCaptions()
        CaptionOverlayService.start(this)
        Toast.makeText(this, R.string.captions_overlay_started, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun startCaptions() {
        if (running) return
        val s =
            LiveCaptionSession(
                onStatus = { st -> handleStatus(st) },
                onCaption = { line -> appendCaption(line) },
            )
        session = s
        if (s.start()) {
            running = true
            updateToggle()
        } else {
            running = false
            updateToggle()
        }
    }

    private fun stopCaptions() {
        val s = session
        session = null
        running = false
        s?.stop()
        updateToggle()
        statusView.setText(R.string.captions_status_stopped)
        statusView.setTextColor(MUTED)
    }

    private fun handleStatus(status: LiveCaptionSession.Status) {
        when (status) {
            LiveCaptionSession.Status.STARTING -> {
                statusView.setText(R.string.captions_status_starting)
                statusView.setTextColor(ACCENT)
            }

            LiveCaptionSession.Status.LISTENING -> {
                statusView.setText(R.string.captions_status_listening)
                statusView.setTextColor(ACCENT)
            }

            LiveCaptionSession.Status.RECOGNIZING -> {
                statusView.setText(R.string.captions_status_recognizing)
                statusView.setTextColor(MUTED)
            }

            LiveCaptionSession.Status.ERROR -> {
                statusView.setText(
                    if (RimiOfflineAsr.isInstalled()) {
                        R.string.captions_status_error
                    } else {
                        R.string.captions_model_missing
                    },
                )
                statusView.setTextColor(DANGER)
            }

            LiveCaptionSession.Status.STOPPED -> {
                statusView.setText(R.string.captions_status_stopped)
                statusView.setTextColor(MUTED)
            }
        }
        updateToggle()
    }

    private fun appendCaption(line: LiveCaptionSession.CaptionLine) {
        val alert = line.matchedNames.isNotEmpty()
        val prefix =
            if (line.speaker >= 0) {
                getString(R.string.captions_speaker_label, line.speaker + 1)
            } else {
                ""
            }
        lines.add(if (alert) "🔔 $prefix${line.text}" else "$prefix${line.text}")
        while (lines.size > MAX_LINES) lines.removeAt(0)
        captionView.setTextColor(TEXT)
        captionView.text = lines.joinToString("\n")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        if (alert && CaptionPrefs.vibrateOnName) vibrateAlert()
    }

    private fun clearLines() {
        lines.clear()
        captionView.setTextColor(MUTED)
        captionView.setText(R.string.captions_hint)
    }

    private fun updateToggle() {
        toggleButton.setText(if (running) R.string.captions_stop else R.string.captions_start)
        toggleButton.setTextColor(if (running) TEXT else ACCENT_INK)
        toggleButton.background = rounded(if (running) STOP_BG else ACCENT, 14)
        toggleButton.isEnabled = running || RimiOfflineAsr.isInstalled()
    }

    private fun promptNames() {
        val input =
            EditText(this).apply {
                setText(CaptionPrefs.namesRaw())
                hint = getString(R.string.captions_names_hint)
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(false)
                minLines = 2
            }
        val container =
            FrameLayout(this).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(
                    input,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        AlertDialog.Builder(this)
            .setTitle(R.string.captions_names_title)
            .setMessage(R.string.captions_names_hint)
            .setView(container)
            .setPositiveButton(R.string.captions_names_save) { _, _ ->
                CaptionPrefs.setNamesRaw(input.text.toString())
                Toast.makeText(this, R.string.captions_names_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun vibrateAlert() {
        try {
            val vibrator =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(600)
            }
        } catch (_: Throwable) {
        }
    }
}
