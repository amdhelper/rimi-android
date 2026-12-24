/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.voice

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.osfans.trime.data.rimi.DictationRevealSpec
import com.osfans.trime.data.rimi.RimiCloud
import com.osfans.trime.data.rimi.RimiOfflineAsr
import com.osfans.trime.data.rimi.RimiStreamAsr
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.util.AppUtils
import com.osfans.trime.util.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * 日弥语音输入（M4）。
 *
 * 交互：按住键盘底排空格键 → 输入法窗口内浮出录音面板（按住开始录音）→松开自动结束并发送识别到输入框。
 * 识别走 wumi 的 paraformer 通道 `POST /asr/transcribe`（body = 原始音频，JWT 鉴权），
 * 与桌面 rimi_voice / wumi App 同一条链路。结果直接 commitText 到当前输入框。
 * 免费额度：医者/站长不限次，其他登录用户每天 100 次（服务端按用户扣减）。
 *
 * ⚠️ 面板必须挂在输入法窗口内部（[TrimeInputMethodService.showOverlay]），不能用 Dialog：
 * 真机实测（PLR-AL30 / EMUI）APPLICATION_ATTACHED_DIALOG 能显示、能收 BACK，
 * 但触摸被系统手势窗口（GestureSildeOut）吃掉，按钮点不动。
 *
 * 录音格式：16k / 单声道 / PCM16 → WAV（服务端 ffmpeg 探测解码，格式不敏感）。
 *
 * 🔥 2026-12-06 真流式听写：录音分片同时推 /asr/stream（边说边出草稿），面板实时显示
 * 累计草稿；松手后终稿仍由 RimiCloud.transcribe 整段出（权威），离线为空才用草稿兜底。
 * 流式连不上 = 静默回退：录音/WAV/整段转写链路与今天完全一致，零回归。
 */
object VoiceInputController {
    private const val SAMPLE_RATE = 16000
    private const val MAX_RECORD_MS = 120_000L
    private const val MIN_RECORD_BYTES = SAMPLE_RATE / 2 // 约 0.5s，太短不发

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var recorder: Recorder? = null
    private var panel: View? = null
    private var ticker: Job? = null
    private var statusView: TextView? = null
    private var draftView: TextView? = null
    private var boxView: LinearLayout? = null
    private var animRowView: LinearLayout? = null
    private var titleView: TextView? = null
    private var stream: RimiStreamAsr? = null
    private var draftText: String = ""
    private val animators = mutableListOf<ValueAnimator>()

    fun start(service: TrimeInputMethodService) {
        if (recorder != null) return
        if (ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            service.toast("请先授予录音权限：日弥设置 → 日弥云同步 → 录音权限")
            // 直接落到「日弥云同步」页（录音权限开关就在这一页），不让用户自己在设置里找
            AppUtils.launchMainToRimiSync(service)
            return
        }
        if (!RimiCloud.isLoggedIn) {
            showLoginPrompt(service)
            Timber.i("Voice input blocked: not logged in, login prompt shown")
            return
        }
        // 流式草稿：先建连（PCM 在客户端缓冲），与开录并行——握手慢也不丢开头几个字。
        draftText = ""
        val streamClient =
            RimiStreamAsr { text ->
                draftText = text
                scope.launch(Dispatchers.Main) {
                    draftView?.let {
                        it.text = text
                        it.visibility = View.VISIBLE
                    }
                }
            }
        stream = streamClient
        scope.launch { streamClient.start() }
        val rec = Recorder(onPcm = { bytes -> streamClient.addPcm(bytes) })
        if (!rec.start()) {
            streamClient.cancel()
            stream = null
            service.toast("打不开麦克风（可能被其它应用占用）")
            return
        }
        recorder = rec
        showPanel(service, rec)
        Timber.i("Voice input recording started")
    }

    /**
     * 未登录时的语音入口引导弹窗（2026-11-04 爸爸令）：toast 一闪而过用户看不懂，
     * 改成输入法窗口内 overlay 弹窗——问用户要不要登录、写清免费级别、给登录入口。
     * ⚠️ 必须走 showOverlay（同 showPanel 的教训：Dialog 触摸会被系统手势窗吞掉），
     * 且面板贴窗口底部（IME touchable region 只覆盖键盘区）。
     * 免费规则与桌面 rimi_voice 同口径（2026-11-11 爸爸令）：
     * 站长（founder）/医者（elder）不限次，其他级别每天免费 100 次。
     */
    private fun showLoginPrompt(service: TrimeInputMethodService) {
        val ctx = service
        val root =
            FrameLayout(ctx).apply {
                setBackgroundColor(0x99000000.toInt())
                isClickable = true
            }
        val box =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 18), dp(ctx, 18), dp(ctx, 18), dp(ctx, 18))
                background =
                    GradientDrawable().apply {
                        cornerRadius = dp(ctx, 20).toFloat()
                        setColor(0xFF1E1E2E.toInt())
                    }
            }
        val title =
            TextView(ctx).apply {
                text = "🎤 语音输入"
                setTextColor(0xFFCDD6F4.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
            }
        val body =
            TextView(ctx).apply {
                text = "语音转写需要登录 wumi 账户，要登录吗？\n\n" +
                    "免费额度：所有登录用户每天 100 次；站长、医者不限次。\n" +
                    "登录后都可以直接使用云端语音转写。\n\n" +
                    "点「去登录」会直接打开登录界面：贴入 12 个助记词（wumi 备份里那串）或 64 位 seed 即可。"
                setTextColor(0xFFCDD6F4.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(0, dp(ctx, 12), 0, dp(ctx, 16))
            }
        val buttons =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
        val later =
            actionButton(ctx, "先不用", 0xFF45475A.toInt()).apply {
                setOnClickListener { closePanel() }
            }
        val login =
            actionButton(ctx, "去登录", 0xFF89B4FA.toInt()).apply {
                setOnClickListener {
                    closePanel()
                    // 2026-11-04 爸爸反馈：点「去登录」只打开设置首页，还要用户自己找
                    // 「日弥云同步 → 账户」。改成直达登录页并自动弹出登录框。
                    AppUtils.launchMainToRimiSync(service, promptLogin = true)
                }
            }
        buttons.addView(later, rowParams(ctx))
        buttons.addView(login, rowParams(ctx))
        box.addView(title)
        box.addView(body)
        box.addView(buttons)
        val width = minOf(service.resources.displayMetrics.widthPixels - dp(ctx, 24), dp(ctx, 360))
        root.addView(
            box,
            FrameLayout.LayoutParams(
                width,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = dp(ctx, 36) },
        )
        panel = root
        service.showOverlay(root)
    }

    private fun showPanel(service: TrimeInputMethodService, rec: Recorder) {
        val ctx = service

        // 按住说话、松开发送：面板无按钮，只给录音动画反馈。
        // 面板仍贴输入法窗口底部（IME touchable region 只覆盖键盘区，见下）。
        val root =
            FrameLayout(ctx).apply {
                setBackgroundColor(0x99000000.toInt())
                isClickable = true
            }
        val box =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 18), dp(ctx, 18), dp(ctx, 18), dp(ctx, 18))
                background =
                    GradientDrawable().apply {
                        cornerRadius = dp(ctx, 20).toFloat()
                        setColor(0xFF1E1E2E.toInt())
                    }
            }
        val title =
            TextView(ctx).apply {
                text = "🎤 语音输入"
                setTextColor(0xFFCDD6F4.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
            }
        // 录音动画：呼吸红灯（缩放脉冲）+ 均衡器音量柱（高度起伏）。动画随面板一起启停。
        val animRow =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(ctx, 10), 0, dp(ctx, 6))
            }
        val pulse =
            View(ctx).apply {
                background =
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0xFFF38BA8.toInt())
                    }
                val size = dp(ctx, 14)
                layoutParams = LinearLayout.LayoutParams(size, size)
            }
        animRow.addView(pulse)
        animators +=
            ValueAnimator.ofFloat(0.6f, 1.1f).apply {
                duration = 600
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { v ->
                    pulse.scaleX = v.animatedValue as Float
                    pulse.scaleY = v.animatedValue as Float
                }
                start()
            }
        val barsRow =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 10), 0, 0, 0)
            }
        val barColor = 0xFF89B4FA.toInt()
        repeat(5) { i ->
            val bar =
                View(ctx).apply {
                    background =
                        GradientDrawable().apply {
                            cornerRadius = dp(ctx, 3).toFloat()
                            setColor(barColor)
                        }
                }
            val lp =
                LinearLayout.LayoutParams(dp(ctx, 6), dp(ctx, 12)).apply {
                    marginStart = dp(ctx, 3)
                    marginEnd = dp(ctx, 3)
                }
            bar.layoutParams = lp
            barsRow.addView(bar)
            animators +=
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 350L + i * 110L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { v ->
                        val f = v.animatedValue as Float
                        (bar.layoutParams as LinearLayout.LayoutParams).height =
                            dp(ctx, 10) + (f * dp(ctx, 26)).toInt()
                    }
                    start()
                }
        }
        animRow.addView(barsRow)
        val status =
            TextView(ctx).apply {
                text = "按住空格录音，松开发送"
                setTextColor(0xFF89B4FA.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                gravity = Gravity.CENTER
                setPadding(0, dp(ctx, 4), 0, dp(ctx, 2))
            }
        // 实时草稿（真流式）：整段替换渲染（服务端 text 是累计全文，后文会改写前文）
        val draft =
            TextView(ctx).apply {
                text = ""
                setTextColor(0xFFCDD6F4.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.START
                maxLines = 5
                setPadding(dp(ctx, 2), dp(ctx, 6), dp(ctx, 2), 0)
                visibility = View.GONE
            }
        box.addView(title)
        box.addView(animRow)
        box.addView(status)
        box.addView(draft)

        val width = minOf(service.resources.displayMetrics.widthPixels - dp(ctx, 24), dp(ctx, 360))
        root.addView(
            box,
            FrameLayout.LayoutParams(
                width,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = dp(ctx, 36) },
        )
        panel = root
        statusView = status
        draftView = draft
        boxView = box
        animRowView = animRow
        titleView = title
        if (draftText.isNotEmpty()) {
            draft.text = draftText
            draft.visibility = View.VISIBLE
        }
        service.showOverlay(root)

        val startedAt = SystemClock.elapsedRealtime()
        ticker =
            scope.launch {
                while (isActive && recorder === rec) {
                    delay(250)
                    // 键盘被收起（切走 App / 用户隐藏键盘）→ 立刻停录音，别占着麦克风
                    if (panel == null || !TrimeInputMethodService.isInputViewShowing) {
                        rec.stop()
                        recorder = null
                        stream?.cancel()
                        stream = null
                        withContext(Dispatchers.Main) { closePanel() }
                        break
                    }
                    val elapsed = (SystemClock.elapsedRealtime() - startedAt) / 1000
                    withContext(Dispatchers.Main) {
                        if (recorder === rec) {
                            status.text = "正在录音… ${elapsed}s（松开发送）"
                        }
                    }
                    if (SystemClock.elapsedRealtime() - startedAt >= MAX_RECORD_MS) {
                        withContext(Dispatchers.Main) { stopAndSend() }
                        break
                    }
                }
            }
    }

    /**
     * 松开空格自动发送（按住-松开语义）：停止录音并立即识别上屏，不再等待用户点按钮。
     * 由 [KeyView] 在空格键长按释放时调用；也用于 120s 上限兜底。
     */
    fun stopAndSend() {
        val rec = recorder ?: return
        val service = TrimeInputMethodService.instance ?: run {
            rec.stop()
            recorder = null
            stream?.cancel()
            stream = null
            return
        }
        ticker?.cancel()
        ticker = null
        val wav = rec.stop()
        recorder = null
        val streamClient = stream
        stream = null
        if (wav.size <= 44 + MIN_RECORD_BYTES) {
            streamClient?.cancel()
            service.toast("录音太短，请说久一点")
            closePanel()
            return
        }
        statusView?.text = "识别中…"
        Timber.i("Voice input sending %d bytes (%.1fs)", wav.size, (wav.size - 44) / 32000.0)
        transcribeAndCommit(service, wav, streamClient)
    }

    /** 取消录音：停掉麦克风/流式会话并关面板。 */
    fun cancelRecording() {
        ticker?.cancel()
        ticker = null
        recorder?.stop()
        recorder = null
        stream?.cancel()
        stream = null
        closePanel()
    }

    private fun stopAnimators() {
        animators.forEach { it.cancel() }
        animators.clear()
    }

    private fun closePanel() {
        stopAnimators()
        statusView = null
        draftView = null
        boxView = null
        animRowView = null
        titleView = null
        panel = null
        runCatching { TrimeInputMethodService.instance?.hideOverlay() }
    }

    private fun transcribeAndCommit(
        service: TrimeInputMethodService,
        wav: ByteArray,
        streamClient: RimiStreamAsr?,
    ) {
        scope.launch {
            var text: String? = null
            var error: String? = null
            // 流式收尾与整段终稿并行：停录后立刻请服务端出 final（草稿兜底），
            // 同时整段 paraformer-large 出权威终稿；两者都失败才算没听清。
            val draftJob = async { runCatching { streamClient?.stop() }.getOrNull() }
            try {
                text = RimiCloud.transcribe(wav)
            } catch (e: Exception) {
                Timber.w(e, "Voice input transcribe failed")
                error = e.message ?: e.toString()
            }
            val draft = draftJob.await()
            // 🔥 2026-12-25 离线兜底（P1-4）：云端不可用/空结果/额度用尽 → 本机 SenseVoice。
            // 云端 paraformer 仍是主力；只有它失败（或返回空串）且模型已装、开关开着才兜底。
            var offlineUsed = false
            if (RimiOfflineAsr.shouldFallback(
                    text.isNullOrBlank(),
                    RimiOfflineAsr.isInstalled(),
                    RimiOfflineAsr.fallbackEnabled,
                )
            ) {
                val offline = runCatching {
                    withContext(Dispatchers.IO) { RimiOfflineAsr.transcribe(wav) }
                }.getOrElse {
                    Timber.w(it, "Voice input offline fallback failed")
                    null
                }
                if (!offline.isNullOrBlank()) {
                    text = offline
                    offlineUsed = true
                    error = null
                    Timber.i("Voice input: 云端不可用，离线模型兜底成功 (%d chars)", offline.length)
                }
            }
            val cleaned =
                text?.takeIf { it.isNotBlank() }
                    ?: draft?.takeIf { it.isNotBlank() }
            if (cleaned != null && cleaned != text) {
                Timber.i("Voice input: 离线终稿为空，采用流式草稿兜底 (%d chars)", cleaned.length)
            }
            recorder = null
            Timber.i(
                "Voice input result: text=%s error=%s draft=%s offline=%s",
                text,
                error,
                draft,
                offlineUsed,
            )
            withContext(Dispatchers.Main) {
                when {
                    cleaned != null -> revealAndFly(service, cleaned)
                    error != null -> {
                        closePanel()
                        service.toast("语音识别失败：${error.take(80)}")
                    }
                    else -> {
                        closePanel()
                        service.toast("没有听清，再说一次？")
                    }
                }
            }
        }
    }

    /**
     * 🔥 2026-12-11 井同款听写显现+飞入（爸爸令：语音转写要用井的文字飞入动画）。
     *
     * 时序与井 DictationRevealPanel 一致：终稿逐字显现（14ms/字 280–650ms，绿色光标）
     * → 显现结束 commitText（乐观落位）→ 面板两段飞入 560ms（升向应用输入框方向、
     * 缩小、末段淡出）→ 关面板。色值 = design/tokens.json dictation* 族（井同款绿）。
     *
     * 零回归铁律：面板已不在（键盘被收起）→ 直接 commitText；动画任何阶段被取消
     * （closePanel/stopAnimators）→ onAnimationEnd 仍保证文本恰好提交一次。
     */
    private fun revealAndFly(service: TrimeInputMethodService, text: String) {
        val box = boxView
        val draft = draftView
        if (box == null || draft == null || panel == null ||
            !TrimeInputMethodService.isInputViewShowing
        ) {
            closePanel()
            service.commitText(text)
            return
        }
        stopAnimators()
        animRowView?.visibility = View.GONE
        statusView?.visibility = View.GONE
        titleView?.apply {
            this.text = "🎤 语音转文字"
            setTextColor(0xFF4ADE80.toInt()) // tokens.dictationTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        box.background =
            GradientDrawable().apply {
                cornerRadius = dp(service, 18).toFloat()
                setColor(0xF20C2418.toInt()) // tokens.dictationBg @95%
                setStroke(dp(service, 1) + 1, 0x8C4ADE80.toInt()) // dictationBorder @55%
            }
        draft.apply {
            visibility = View.VISIBLE
            setTextColor(0xFFFFFFFF.toInt()) // tokens.dictationText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            maxLines = 6
        }
        val n = text.length
        var committed = false
        fun commitOnce() {
            if (!committed) {
                committed = true
                service.commitText(text)
            }
        }
        val reveal =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = DictationRevealSpec.revealDurationMs(n)
                addUpdateListener { v ->
                    val t = v.animatedValue as Float
                    val shown = DictationRevealSpec.shownChars(n, t)
                    draft.text = draftWithCursor(text.substring(0, shown), t < 1f)
                }
            }
        // IME 窗口内轨迹：面板贴键盘区底部，头顶到窗口顶 = 飞向应用输入框方向。
        val headroom = box.top.toFloat() - dp(service, 8)
        val traj = DictationRevealSpec.imeTrajectory(headroom, dp(service, 110).toFloat())
        val fly =
            if (traj != null) {
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = DictationRevealSpec.FLY_MS
                    addUpdateListener { v ->
                        val s =
                            DictationRevealSpec.flyState(
                                v.animatedValue as Float, traj.first, traj.second,
                            )
                        box.translationY = s.dy
                        box.scaleX = s.scale
                        box.scaleY = s.scale
                        box.alpha = s.alpha
                    }
                }
            } else {
                null
            }
        reveal.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // 显现结束（或被取消）→ 文本必须恰好落屏一次
                    commitOnce()
                    if (fly == null || panel == null ||
                        !TrimeInputMethodService.isInputViewShowing
                    ) {
                        closePanel()
                        return
                    }
                    fly.start()
                }
            },
        )
        fly?.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    closePanel()
                }
            },
        )
        animators += reveal
        if (fly != null) animators += fly
        reveal.start()
    }

    /** 显现文本 + 绿色光标 ▌（井同款；光标色 = tokens.dictationCursor）。 */
    private fun draftWithCursor(shown: String, withCursor: Boolean): CharSequence {
        if (!withCursor) return shown
        val sb = SpannableStringBuilder(shown)
        sb.append("▌")
        sb.setSpan(
            ForegroundColorSpan(0xFF4ADE80.toInt()),
            sb.length - 1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return sb
    }

    private fun actionButton(
        service: TrimeInputMethodService,
        label: String,
        color: Int,
    ): TextView =
        TextView(service).apply {
            text = label
            val light = color == 0xFF89B4FA.toInt()
            setTextColor(if (light) 0xFF1E1E2E.toInt() else 0xFFCDD6F4.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            setPadding(dp(service, 18), dp(service, 10), dp(service, 18), dp(service, 10))
            background =
                GradientDrawable().apply {
                    cornerRadius = dp(service, 12).toFloat()
                    setColor(color)
                }
        }

    private fun rowParams(service: TrimeInputMethodService) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(service, 6)
            marginEnd = dp(service, 6)
        }

    private fun dp(
        service: TrimeInputMethodService,
        value: Int,
    ): Int = (value * service.resources.displayMetrics.density).toInt()

    /** 16k 单声道 PCM16 录音器：后台线程读，onPcm 每片回调（流式），stop() 返回完整 WAV。 */
    private class Recorder(
        private val onPcm: ((ByteArray) -> Unit)? = null,
    ) {
        private var record: AudioRecord? = null
        private var thread: Thread? = null
        private val pcm = ByteArrayOutputStream(SAMPLE_RATE * 2 * 8)

        @Volatile
        private var running = false

        fun start(): Boolean {
            val minBuf =
                AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            if (minBuf <= 0) return false
            val bufSize = max(minBuf * 2, 8192)
            val ar =
                try {
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize,
                    )
                } catch (e: Exception) {
                    Timber.w(e, "AudioRecord create failed")
                    return false
                }
            if (ar.state != AudioRecord.STATE_INITIALIZED) {
                ar.release()
                return false
            }
            return try {
                ar.startRecording()
                record = ar
                running = true
                thread =
                    Thread({
                        val buf = ByteArray(bufSize)
                        while (running) {
                            val n =
                                try {
                                    ar.read(buf, 0, buf.size)
                                } catch (e: Exception) {
                                    -1
                                }
                            if (n > 0) {
                                synchronized(pcm) { pcm.write(buf, 0, n) }
                                // 单麦双轨：同一分片既进 WAV（终稿/回退）又推流式 WS（草稿）
                                onPcm?.let { cb -> runCatching { cb(buf.copyOf(n)) } }
                            } else if (n < 0) {
                                break
                            }
                        }
                    }, "rimi-voice-recorder").apply { start() }
                true
            } catch (e: Exception) {
                Timber.w(e, "AudioRecord start failed")
                runCatching { ar.release() }
                false
            }
        }

        fun stop(): ByteArray {
            running = false
            runCatching { record?.stop() }
            runCatching { thread?.join(800) }
            runCatching { record?.release() }
            record = null
            thread = null
            val data = synchronized(pcm) { pcm.toByteArray() }
            return wav(data)
        }

        private fun wav(pcmData: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(44 + pcmData.size)
            val byteRate = SAMPLE_RATE * 2
            fun le32(v: Int) {
                out.write(v and 0xff)
                out.write((v shr 8) and 0xff)
                out.write((v shr 16) and 0xff)
                out.write((v shr 24) and 0xff)
            }
            fun le16(v: Int) {
                out.write(v and 0xff)
                out.write((v shr 8) and 0xff)
            }
            out.write("RIFF".toByteArray())
            le32(36 + pcmData.size)
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            le32(16)
            le16(1) // PCM
            le16(1) // mono
            le32(SAMPLE_RATE)
            le32(byteRate)
            le16(2) // block align
            le16(16) // bits
            out.write("data".toByteArray())
            le32(pcmData.size)
            out.write(pcmData)
            return out.toByteArray()
        }
    }
}
