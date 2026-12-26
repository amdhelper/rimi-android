/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.bar

import android.os.Build
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.Toast
import android.widget.ViewAnimator
import android.widget.inline.InlineContentView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.core.Candidates
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.daemon.RimeSession
import com.osfans.trime.daemon.launchOnReady
import com.osfans.trime.data.db.ClipboardHelper
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.CandidateScale
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.scaledCandidateBarHeight
import com.osfans.trime.ime.bar.ui.AlwaysUi
import com.osfans.trime.ime.bar.ui.CandidateUi
import com.osfans.trime.ime.bar.ui.TabUi
import com.osfans.trime.ime.broadcast.InputBroadcastReceiver
import com.osfans.trime.ime.candidates.compact.CompactCandidateDelegate
import com.osfans.trime.ime.candidates.unrolled.window.FlexboxUnrolledCandidateWindow
import com.osfans.trime.ime.clipboard.ClipboardOtp
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.keyboard.CommonKeyboardActionListener
import com.osfans.trime.ime.keyboard.KeyBehavior
import com.osfans.trime.ime.keyboard.KeyboardWindow
import com.osfans.trime.ime.switches.SwitchOptionWindow
import com.osfans.trime.ime.window.BoardWindow
import com.osfans.trime.ime.window.BoardWindowManager
import com.osfans.trime.ui.main.ClipEditActivity
import com.osfans.trime.util.AppUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.resume

class InputBarDelegate(override val di: DI) :
    DIAware,
    InputBroadcastReceiver {
    private val context: ContextThemeWrapper by instance()
    private val service: TrimeInputMethodService by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme get() = scope.theme
    private val windowManager: BoardWindowManager by instance()
    private val commonKeyboardActionListener: CommonKeyboardActionListener by instance()
    private val candidate: CompactCandidateDelegate by instance()
    private val rime: RimeSession by instance()

    val themedHeight = theme.style.scaledCandidateBarHeight

    private val prefs = AppPrefs.defaultInstance()

    /** 语言切换用的轻量偏好（记住上次的中文方案，切回中文时还原 t9 / 26 键）。 */
    private val langPrefs by lazy {
        context.getSharedPreferences("rimi_language", android.content.Context.MODE_PRIVATE)
    }

    private val hideQuickBar by prefs.keyboard.hideInputBar

    private val clipboardSuggestion by prefs.clipboard.clipboardSuggestion

    private val clipboardSuggestionTimeout by prefs.clipboard.clipboardSuggestionTimeout

    private val clipboardOtpSuggestion by prefs.clipboard.clipboardOtpSuggestion

    private var clipboardTimeoutJob: Job? = null

    private var isClipboardFresh: Boolean = false
    private var isInlineSuggestionPresent: Boolean = false

    /** 当前候选栏剪贴板提示里识别出的验证码数字：点击时只填入数字，不填整条短信。 */
    private var clipboardOtpCode: String? = null

    @Keep
    private val onClipboardUpdateListener = ClipboardHelper.OnClipboardUpdateListener {
        if (!clipboardSuggestion) return@OnClipboardUpdateListener
        service.lifecycleScope.launch {
            if (it.text.isNullOrEmpty()) {
                clipboardOtpCode = null
                isClipboardFresh = false
            } else {
                val otp = if (clipboardOtpSuggestion) ClipboardOtp.extract(it.text) else null
                clipboardOtpCode = otp
                alwaysUi.clipboardUi.text.text =
                    if (otp != null) {
                        context.getString(R.string.clipboard_otp_chip, otp)
                    } else {
                        it.text.take(42)
                    }
                isClipboardFresh = true
                launchClipboardTimeoutJob()
            }
            evalAlwaysUiState()
        }
    }

    private fun launchClipboardTimeoutJob() {
        clipboardTimeoutJob?.cancel()
        val timeout = clipboardSuggestionTimeout * 1000L
        if (timeout < 0L) return
        clipboardTimeoutJob = service.lifecycleScope.launch {
            delay(timeout)
            isClipboardFresh = false
            clipboardTimeoutJob = null
            evalAlwaysUiState()
        }
    }

    private fun evalAlwaysUiState() {
        val newState =
            when {
                isClipboardFresh -> AlwaysUi.State.Clipboard
                isInlineSuggestionPresent -> AlwaysUi.State.InlineSuggestion
                else -> AlwaysUi.State.Toolbar
            }
        if (newState == alwaysUi.currentState) return
        alwaysUi.updateState(newState)
    }

    private val swipeDownHideKeyboardCallback: ((KeyBehavior) -> Unit) = { d ->
        if (d == KeyBehavior.SWIPE_DOWN) {
            scaleLog("swipeDown hide keyboard")
            service.requestHideSelf(0)
        }
    }

    private val alwaysUi: AlwaysUi by lazy {
        AlwaysUi(
            context,
            scope,
            onButtonClick = { action ->
                // A touch that started on the toolbar can finish after candidates replace it.
                // ViewAnimator keeps that touch target even when its child becomes GONE.
                if (barStateMachine.currentState != QuickBarStateMachine.State.Always) return@AlwaysUi
                if (action.isNotEmpty()) {
                    commonKeyboardActionListener.listener.onAction(theme.resolveAction(action))
                } else {
                    windowManager.attachWindow(SwitchOptionWindow(di))
                }
            },
            onCandidateScaleStep = { step -> stepCandidateScale(step) },
            onAsciiToggle = { toggleAsciiMode() },
        ).apply {
            hideKeyboardButton.apply {
                setOnClickListener {
                    scaleLog("hideKeyboardButton clicked")
                    service.requestHideSelf(0)
                }
                onSwipe = swipeDownHideKeyboardCallback
            }
            clipboardUi.suggestionView.apply {
                setOnClickListener {
                    // 验证码：只填数字（整条短信不上屏）
                    val content = clipboardOtpCode ?: ClipboardHelper.lastBean?.text
                    content?.let { service.commitText(it) }
                    dismissClipboardSuggestion()
                }
                setOnLongClickListener {
                    ClipboardHelper.lastBean?.let {
                        AppUtils.launchClipEdit(context, it.id, ClipEditActivity.FROM_CLIPBOARD)
                    }
                    true
                }
            }
            clipboardUi.dismiss.setOnClickListener {
                dismissClipboardSuggestion()
            }
        }
    }

    private fun dismissClipboardSuggestion() {
        clipboardTimeoutJob?.cancel()
        clipboardTimeoutJob = null
        clipboardOtpCode = null
        isClipboardFresh = false
        evalAlwaysUiState()
    }

    /**
     * 候选词倍数调节：单击 +0.5×、长按 -0.5×（两端循环）。
     *
     * 写偏好会经 [com.osfans.trime.ime.core.TrimeInputMethodService] 的
     * recreateInputViewPrefs 触发输入视图重建，候选栏按新倍数重新排版。
     */
    /** 华为屏蔽非 debuggable 包 logcat：取证走外部 files 目录文件日志（adb 可读）。 */
    private fun scaleLog(msg: String) {
        runCatching {
            File(service.getExternalFilesDir(null), "scale_debug.log")
                .appendText("${System.currentTimeMillis()} $msg\n")
        }
    }

    private fun stepCandidateScale(step: Int) {
        val current = CandidateScale.current()
        scaleLog("step enter step=$step current=$current")
        val target = if (step >= 0) CandidateScale.next(current) else CandidateScale.previous(current)
        CandidateScale.set(target)
        val readback = CandidateScale.current()
        scaleLog("step readback=$readback target=$target")
        Timber.i("CandidateScale step=$step current=$current target=$target readback=$readback")
        Toast.makeText(service, "候选词 ${CandidateScale.label(target)}", Toast.LENGTH_SHORT).show()
        // 确定性立即重建：真机 release 包出现过「值写进偏好但视图不动」(2026-12-10)，
        // 不再依赖 SharedPreferences 通知链；读回不一致时不重建，留日志取证。
        if (readback == target) {
            scaleLog("calling recreateInputViewsForScaleStep")
            service.recreateInputViewsForScaleStep()
        }
    }

    /**
     * 中英文切换（工具栏「中/英」按钮）。
     *
     * 🔥 2026-12-13 爸爸实测：只翻 ascii_mode 时英文是「直出」——librime 的
     * ascii_composer 命中字母就直接上屏，**没有任何候选词**（九宫格还会只剩数字键）。
     * 所以这里改成切方案：
     *   中文方案 → rimi_en（真英文方案，词库 rimi.en，打字出英文候选）
     *   rimi_en  → 上次用的中文方案（t9 九宫格 / rimi 26 键），默认 t9
     * 上次中文方案记在 SharedPreferences（RIME 的 previously_selected_schema 会被
     * 英文方案覆盖，不能当来源）。切完 attachWindow(KeyboardWindow) 让
     * onRimeSchemaUpdated 按新方案换键盘（rimi_en / t9 各有一台 preset keyboard）。
     */
    private fun toggleAsciiMode() {
        rime.launchOnReady { api ->
            service.lifecycleScope.launch {
                val current = api.statusCached.schemaId
                if (current == EN_SCHEMA_ID) {
                    val back =
                        langPrefs.getString(KEY_LAST_CHINESE_SCHEMA, DEFAULT_CHINESE_SCHEMA)
                            ?: DEFAULT_CHINESE_SCHEMA
                    api.selectSchema(back)
                    // ascii_mode 是全局开关：不关掉的话九宫格/英文方案都会变成「直出不进候选」
                    api.setRuntimeOption("ascii_mode", false)
                    Timber.i("语言切换: rimi_en → $back")
                } else {
                    langPrefs.edit().putString(KEY_LAST_CHINESE_SCHEMA, current).apply()
                    api.selectSchema(EN_SCHEMA_ID)
                    api.setRuntimeOption("ascii_mode", false)
                    Timber.i("语言切换: $current → rimi_en")
                }
                windowManager.attachWindow(KeyboardWindow)
            }
        }
    }

    /** 用当前方案回填「中/英」按钮标签（中文方案显示「中」，rimi_en 显示「英」）。 */
    private fun syncAsciiModeButton() {
        rime.launchOnReady { api ->
            val english = api.statusCached.schemaId == EN_SCHEMA_ID
            ContextCompat.getMainExecutor(context).execute {
                alwaysUi.updateAsciiMode(english)
            }
        }
    }

    private val candidateUi by lazy {
        CandidateUi(context, scope, candidate.view).apply {
            unrollButton.apply {
                onSwipe = swipeDownHideKeyboardCallback
            }
        }
    }

    private val tabUi by lazy {
        TabUi(context, scope)
    }

    private val barStateMachine =
        QuickBarStateMachine.new {
            switchUiByState(it)
        }

    val unrollButtonStateMachine =
        UnrollButtonStateMachine.new {
            when (it) {
                UnrollButtonStateMachine.State.ClickToAttachWindow -> {
                    setUnrollButtonToAttach()
                    setUnrollButtonEnabled(true)
                }

                UnrollButtonStateMachine.State.ClickToDetachWindow -> {
                    setUnrollButtonToDetach()
                    setUnrollButtonEnabled(true)
                }

                UnrollButtonStateMachine.State.Hidden -> {
                    setUnrollButtonEnabled(false)
                }
            }
        }

    private fun setUnrollButtonToAttach() {
        candidateUi.unrollButton.setOnClickListener {
            windowManager.attachWindow(FlexboxUnrolledCandidateWindow(di))
        }
        candidateUi.unrollButton.setIcon(R.drawable.ic_baseline_expand_more_24)
    }

    private fun setUnrollButtonToDetach() {
        candidateUi.unrollButton.setOnClickListener {
            windowManager.attachWindow(KeyboardWindow)
        }
        candidateUi.unrollButton.setIcon(R.drawable.ic_baseline_expand_less_24)
    }

    private fun setUnrollButtonEnabled(enabled: Boolean) {
        candidateUi.unrollButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
    }

    override fun onCandidateListUpdate(data: Candidates.Bulk) {
        barStateMachine.push(
            QuickBarStateMachine.TransitionEvent.CandidatesUpdated,
            QuickBarStateMachine.BooleanKey.CandidateEmpty to data.candidates.isEmpty(),
        )
    }

    private fun switchUiByState(state: QuickBarStateMachine.State) {
        val index = state.ordinal
        if (view.displayedChild == index) return
        val new = view.getChildAt(index)
        if (new != tabUi.root) {
            tabUi.setBackButtonOnClickListener { }
            tabUi.setTitle("")
            tabUi.removeExternal()
        }
        view.displayedChild = index
    }

    val view by lazy {
        ViewAnimator(context).apply {
            visibility =
                if (hideQuickBar) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
            background =
                scope.decorDrawable(
                    "candidate_background",
                    "candidate_border_color",
                    dp(theme.style.candidateBorder),
                    dp(theme.style.candidateBorderRound),
                )
            add(alwaysUi.root, lParams(matchParent, matchParent))
            add(candidateUi.root, lParams(matchParent, matchParent))
            add(tabUi.root, lParams(matchParent, matchParent))

            evalAlwaysUiState()
            ClipboardHelper.addOnUpdateListener(onClipboardUpdateListener)
            syncToolbarOptionStates()
            syncAsciiModeButton()
        }
    }

    /** Restyles the bar after a scheme switch without rebuilding its views. */
    fun refreshColors() {
        view.background =
            scope.decorDrawable(
                "candidate_background",
                "candidate_border_color",
                context.dp(theme.style.candidateBorder),
                context.dp(theme.style.candidateBorderRound),
            )
        alwaysUi.refreshColors()
        syncAsciiModeButton()
        candidateUi.refreshColors()
        // the compact candidate rows live inside candidateUi and re-bind via the delegate
        candidate.refreshColors()
        tabUi.refreshColors()
    }

    override fun onStartInput(info: EditorInfo) {
        evalAlwaysUiState()
        syncAsciiModeButton()
    }

    override fun onWindowAttached(window: BoardWindow) {
        if (window is BoardWindow.BarBoardWindow) {
            tabUi.setTitle(window.title, window.scaleTitle)
            window.onCreateBarView()?.let { tabUi.addExternal(it, window.showTitle) }
            tabUi.setBackButtonOnClickListener {
                windowManager.attachWindow(KeyboardWindow)
            }
            barStateMachine.push(QuickBarStateMachine.TransitionEvent.BarBoardWindowAttached)
        }
    }

    override fun onWindowDetached(window: BoardWindow) {
        barStateMachine.push(QuickBarStateMachine.TransitionEvent.WindowDetached)
    }

    private val suggestionSize by lazy {
        Size(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(themedHeight))
    }

    private val directExecutor by lazy {
        Executor { it.run() }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            isInlineSuggestionPresent = false
            return true
        }
        var pinned: InlineSuggestion? = null
        val scrollable = mutableListOf<InlineSuggestion>()
        var extraPinnedCount = 0
        suggestions.forEach {
            if (it.info.isPinned) {
                if (pinned == null) {
                    pinned = it
                } else {
                    scrollable.add(extraPinnedCount++, it)
                }
            } else {
                scrollable.add(it)
            }
        }
        service.lifecycleScope.launch {
            alwaysUi.inlineSuggestionsUi.setPinnedView(
                pinned?.let { inflateInlineContentView(it) },
            )
        }
        service.lifecycleScope.launch {
            val views = scrollable.map { s ->
                service.lifecycleScope.async {
                    inflateInlineContentView(s)
                }
            }.awaitAll()
            alwaysUi.inlineSuggestionsUi.setScrollableViews(views)
        }
        isInlineSuggestionPresent = true
        evalAlwaysUiState()
        return true
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun inflateInlineContentView(suggestion: InlineSuggestion): InlineContentView? = suspendCancellableCoroutine { c ->
        // callback view might be null
        suggestion.inflate(context, suggestionSize, directExecutor) { v ->
            c.resume(v)
        }
    }

    /**
     * Seed the toolbar toggle buttons with the current value of their rime
     * options. Rime access stays here in the delegate: the buttons themselves
     * are pure views and only react to [updateButtonsStyle].
     */
    private fun syncToolbarOptionStates() {
        val options = alwaysUi.toggleOptions()
        if (options.isEmpty()) return
        rime.launchOnReady { api ->
            val states = options.associateWith { api.getRuntimeOption(it) }
            ContextCompat.getMainExecutor(context).execute {
                states.forEach { (option, enabled) ->
                    alwaysUi.updateButtonsStyle(option, enabled)
                }
            }
        }
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        alwaysUi.updateButtonsStyle(value.option, value.value)
        // 「中/英」标签跟方案走（rimi_en = 英文），不再跟随 ascii_mode：
        // ascii_mode 是「直出不进候选」，与语言无关（Shift 也会翻它）。
    }

    /** 切方案（含「中/英」按钮）后刷新标签；键盘切换由 KeyboardWindow 自己跟方案走。 */
    override fun onRimeSchemaUpdated(schema: SchemaItem) {
        // 用回调带的 schema.id，别读 statusCached（切换瞬间可能还是旧值）
        val english = schema.id == EN_SCHEMA_ID
        ContextCompat.getMainExecutor(context).execute {
            alwaysUi.updateAsciiMode(english)
        }
    }

    private companion object {
        /** 英文方案 schema_id（见 assets/shared/rimi_en.schema.yaml） */
        const val EN_SCHEMA_ID = "rimi_en"
        const val KEY_LAST_CHINESE_SCHEMA = "last_chinese_schema"
        const val DEFAULT_CHINESE_SCHEMA = "t9"
    }
}
