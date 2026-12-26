/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.caption

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.osfans.trime.R
import com.osfans.trime.data.caption.CaptionOverlayModel
import com.osfans.trime.data.caption.CaptionPrefs
import com.osfans.trime.data.caption.LiveCaptionSession
import com.osfans.trime.data.rimi.RimiOfflineAsr
import timber.log.Timber
import kotlin.math.abs

/**
 * 悬浮字幕前台服务（P2-6 通话/任意界面悬浮字幕，2026-12-26）。
 *
 * 在其它应用（视频/会议/通话）上层显示一条可拖动的深色半透明大字幕条：
 * [LiveCaptionSession] 常驻录音 → VAD 分段 → 离线 SenseVoice → 最近 4 行字幕；
 * 人名命中同样 🔊 行首 🔔 + 振动（可关）。关闭按钮/通知「停止」即退前台并停录音。
 *
 * 铁律：
 * - 前台服务类型 `microphone`（Android 14+ 需 FOREGROUND_SERVICE_MICROPHONE 权限 + 录音权限）；
 * - 窗口背景不透明度 [CaptionOverlayModel.OVERLAY_ALPHA]（0.72 ≤ 0.8，Android 12+ 才不拦底层触摸）；
 * - 悬浮窗权限（SYSTEM_ALERT_WINDOW）、录音权限、离线模型三者缺一即退出并提示，绝不空跑；
 * - 录音源 VOICE_RECOGNITION 与通话/其它录音应用可能冲突（系统可能只让一方拿到麦克风），
 *   属平台限制，服务失败会退回停止并提示。
 */
class CaptionOverlayService : Service() {
    companion object {
        const val ACTION_START = "com.rimi.ime.action.CAPTION_OVERLAY_START"
        const val ACTION_STOP = "com.rimi.ime.action.CAPTION_OVERLAY_STOP"
        const val CHANNEL_ID = "rimi_caption_overlay"
        const val NOTIF_ID = 7411
        const val OVERLAY_WINDOW_TITLE = "RimiCaptionOverlay"

        /** 服务是否在跑（进程内判据，模拟器/真机验收用）。 */
        @Volatile
        var isRunning: Boolean = false
            private set

        fun hasOverlayPermission(ctx: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)

        fun hasAudioPermission(ctx: Context): Boolean =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

        fun start(ctx: Context) {
            val intent =
                Intent(ctx, CaptionOverlayService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, CaptionOverlayService::class.java)) }
        }
    }

    private lateinit var windowManager: WindowManager
    private var root: LinearLayout? = null
    private var statusView: TextView? = null
    private var captionView: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var session: LiveCaptionSession? = null
    private val storedLines = ArrayList<String>()

    // 拖动状态
    private var dragging = false
    private var startRawX = 0f
    private var startRawY = 0f
    private var startX = 0
    private var startY = 0
    private var touchSlop = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        // startForegroundService 要求 5s 内必须进前台：先无条件进前台，检查失败再退出。
        enterForeground()
        if (!RimiOfflineAsr.isInstalled()) {
            Toast.makeText(this, R.string.captions_model_missing, Toast.LENGTH_LONG).show()
            shutdown()
            return START_NOT_STICKY
        }
        if (!hasOverlayPermission(this)) {
            Toast.makeText(this, R.string.captions_overlay_need_permission, Toast.LENGTH_LONG).show()
            shutdown()
            return START_NOT_STICKY
        }
        if (!hasAudioPermission(this)) {
            Toast.makeText(this, R.string.captions_permission_denied, Toast.LENGTH_LONG).show()
            shutdown()
            return START_NOT_STICKY
        }
        if (session != null) return START_NOT_STICKY // 已在运行
        if (!addOverlay()) {
            Toast.makeText(this, R.string.captions_overlay_add_failed, Toast.LENGTH_LONG).show()
            shutdown()
            return START_NOT_STICKY
        }
        startSession()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSession()
        removeOverlay()
        isRunning = false
        super.onDestroy()
    }

    // ── 前台通知 ──────────────────────────────────────────────

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.captions_overlay_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = getString(R.string.captions_overlay_channel) }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        ensureChannel()
        val contentIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, LiveCaptionsActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val stopIntent =
            PendingIntent.getService(
                this,
                1,
                Intent(this, CaptionOverlayService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.captions_title))
            .setContentText(getString(R.string.captions_overlay_notif_text))
            .setSmallIcon(R.drawable.ic_baseline_refresh_reversed_24)
            .setOngoing(true)
            .setAutoCancel(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.captions_stop), stopIntent)
            .build()
    }

    private fun enterForeground() {
        val notif = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (t: Throwable) {
            Timber.w(t, "caption overlay startForeground failed")
            runCatching { startForeground(NOTIF_ID, notif) }
        }
    }

    // ── 悬浮窗 ────────────────────────────────────────────────

    private fun rounded(
        bg: Int,
        radiusDp: Int,
        stroke: Int,
    ): GradientDrawable =
        GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    private fun addOverlay(): Boolean {
        val metrics = resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val view =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(8))
                // 背景色自带 alpha = OVERLAY_ALPHA（≤0.8，Android 12+ 才放行底层触摸）
                setBackgroundDrawable(
                    rounded(
                        withAlpha(0xFF0B1220.toInt(), CaptionOverlayModel.OVERLAY_ALPHA),
                        14,
                        0xFF334155.toInt(),
                    ),
                )
            }

        val header =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        val status =
            TextView(this).apply {
                setTextColor(0xFF94A3B8.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                text = getString(R.string.captions_status_idle)
                layoutParams =
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        val close =
            TextView(this).apply {
                setText("✕")
                contentDescription = getString(R.string.captions_overlay_close)
                gravity = Gravity.CENTER
                setTextColor(0xFFF8FAFC.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                background = rounded(0x33111827, 8, 0xFF334155.toInt())
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(30))
                setOnClickListener { shutdown() }
            }
        header.addView(status)
        header.addView(close)

        val caption =
            TextView(this).apply {
                setTextColor(0xFFF8FAFC.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setLineSpacing(dp(4).toFloat(), 1f)
                setPadding(0, dp(2), 0, 0)
                text = getString(R.string.captions_hint)
            }
        view.addView(header)
        view.addView(caption)

        val lp =
            WindowManager.LayoutParams(
                (screenW - dp(16)).coerceAtLeast(dp(120)),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(8)
                y = (screenH * 0.62f).toInt()
                // 窗口标题：WindowManager 里认这个（设备级验收 / dumpsys 取证）
                title = OVERLAY_WINDOW_TITLE
            }
        view.setOnTouchListener(
            object : View.OnTouchListener {
                override fun onTouch(
                    v: View,
                    e: MotionEvent,
                ): Boolean {
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            dragging = false
                            startRawX = e.rawX
                            startRawY = e.rawY
                            startX = lp.x
                            startY = lp.y
                            return true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            val dx = (e.rawX - startRawX).toInt()
                            val dy = (e.rawY - startRawY).toInt()
                            if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                                dragging = true
                            }
                            if (dragging) {
                                val pos =
                                    CaptionOverlayModel.clampPosition(
                                        startX + dx,
                                        startY + dy,
                                        v.width.coerceAtLeast(1),
                                        v.height.coerceAtLeast(1),
                                        screenW,
                                        screenH,
                                    )
                                lp.x = pos[0]
                                lp.y = pos[1]
                                runCatching { windowManager.updateViewLayout(v, lp) }
                            }
                            return true
                        }

                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
                    }
                    return false
                }
            },
        )
        return try {
            windowManager.addView(view, lp)
            root = view
            params = lp
            statusView = status
            captionView = caption
            true
        } catch (t: Throwable) {
            Timber.w(t, "caption overlay addView failed")
            false
        }
    }

    private fun removeOverlay() {
        root?.let { v -> runCatching { windowManager.removeView(v) } }
        root = null
        statusView = null
        captionView = null
        params = null
    }

    private fun withAlpha(
        color: Int,
        alpha: Float,
    ): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    // ── 字幕会话 ──────────────────────────────────────────────

    private fun startSession() {
        val s =
            LiveCaptionSession(
                onStatus = { st -> handleStatus(st) },
                onCaption = { line -> appendCaption(line) },
            )
        if (!s.start()) {
            statusView?.text = getString(R.string.captions_status_error)
            stopSession()
            shutdown()
            return
        }
        session = s
        isRunning = true
        storedLines.clear()
    }

    private fun stopSession() {
        val s = session
        session = null
        isRunning = false
        runCatching { s?.stop() }
    }

    private fun shutdown() {
        stopSession()
        removeOverlay()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { stopForeground(true) }
        }
        stopSelf()
    }

    private fun handleStatus(status: LiveCaptionSession.Status) {
        val res =
            when (status) {
                LiveCaptionSession.Status.STARTING -> R.string.captions_status_starting
                LiveCaptionSession.Status.LISTENING -> R.string.captions_status_listening
                LiveCaptionSession.Status.RECOGNIZING -> R.string.captions_status_recognizing
                LiveCaptionSession.Status.ERROR -> R.string.captions_status_error
                LiveCaptionSession.Status.STOPPED -> R.string.captions_status_stopped
            }
        statusView?.text = getString(res)
    }

    private fun appendCaption(line: LiveCaptionSession.CaptionLine) {
        val speakerLabel =
            if (line.speaker >= 0) getString(R.string.captions_speaker_label, line.speaker + 1) else ""
        val alert = line.matchedNames.isNotEmpty()
        val formatted = CaptionOverlayModel.formatLine(line.text, speakerLabel, alert)
        CaptionOverlayModel.appendLine(storedLines, formatted)
        captionView?.text =
            CaptionOverlayModel.tailForDisplay(storedLines).joinToString("\n")
        if (alert && CaptionPrefs.vibrateOnName) vibrateAlert()
    }

    private fun vibrateAlert() {
        try {
            val vibrator =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
                } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(android.os.VibrationEffect.createOneShot(600, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(600)
            }
        } catch (_: Throwable) {
        }
    }
}
