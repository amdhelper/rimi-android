/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.candidates.compact

import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.view.ContextThemeWrapper
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager
import com.osfans.trime.R
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Candidates
import com.osfans.trime.daemon.RimeSession
import com.osfans.trime.daemon.launchOnReady
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.CandidateScale
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.scaledCandidateTextSize
import com.osfans.trime.data.theme.model.scaledCommentTextSize
import com.osfans.trime.ime.bar.InputBarDelegate
import com.osfans.trime.ime.bar.UnrollButtonStateMachine
import com.osfans.trime.ime.broadcast.InputBroadcastReceiver
import com.osfans.trime.ime.candidates.CandidateBarFit
import com.osfans.trime.ime.candidates.unrolled.decoration.FlexboxVerticalDecoration
import com.osfans.trime.ime.core.InputView
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.keyboard.t9.ChinesePinyinHelper
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.recyclerview.recyclerView
import kotlin.math.max

class CompactCandidateDelegate(override val di: DI) :
    DIAware,
    InputBroadcastReceiver {
    private val context: ContextThemeWrapper by instance()
    private val rime: RimeSession by instance()
    private val scope: ThemeScope by instance()
    private val inputView: InputView by instance()
    private val bar: InputBarDelegate by instance()
    private val service: TrimeInputMethodService by instance()

    private var lastData: Candidates.Bulk? = null
    var activeFilterPinyin: String? = null
        private set

    /**
     * 当前显示顺序 → Rime 原始候选下标。
     *
     * 九宫格拼音组合过滤会重排候选数组，但 Rime 引擎内部顺序不变；
     * 点击/长按必须按这个映射换算回原始下标，否则会选中同位置的另一个词。
     */
    private var displayToOriginalIndices: IntArray = IntArray(0)

    init {
        service.lifecycleScope.launch {
            ChinesePinyinHelper.init(context)
        }
    }

    fun filterByPinyin(pinyin: String?) {
        activeFilterPinyin = pinyin
        val data = lastData ?: return
        applyCandidateList(data)
    }

    fun clearPinyinFilter() {
        if (activeFilterPinyin != null) {
            activeFilterPinyin = null
            lastData?.let { applyCandidateList(it) }
        }
    }

    private val theme: Theme
        get() = scope.theme

    private val fillStyle by AppPrefs.defaultInstance().keyboard.horizontalCandidateMode

    private val maxSpanCountPref by lazy {
        AppPrefs.defaultInstance().keyboard.run {
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                maxSpanCount
            } else {
                maxSpanCountLandscape
            }
        }
    }

    private var layoutMinWidth = 0
    private var layoutFlexGrow = 0f

    /**
     * (for [CompactCandidateMode.AUTO_FILL] only)
     * Second layout pass is needed when:
     * [^1] total candidates count < maxSpanCount && [^2] RecyclerView cannot display all of them
     * In that case, displayed candidates should be stretched evenly (by setting flexGrow to 1.0f).
     */
    private var secondLayoutPassNeeded = false
    private var secondLayoutPassDone = false

    private val _unrolledCandidateOffset =
        MutableSharedFlow<Int>(
            replay = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val unrolledCandidateOffset = _unrolledCandidateOffset.asSharedFlow()

    fun refreshUnrolled(childCount: Int) {
        _unrolledCandidateOffset.tryEmit(childCount)
        bar.unrollButtonStateMachine.push(
            UnrollButtonStateMachine.TransitionEvent.UnrolledCandidatesUpdated,
            UnrollButtonStateMachine.BooleanKey.UnrolledCandidatesEmpty to
                (adapter.total == childCount),
        )
    }

    /** Restyles the compact list after a scheme switch; visible rows re-bind. */
    fun refreshColors() {
        separatorDrawable.paint.color = scope.colors.candidateSeparatorColor
        adapter.notifyDataSetChanged()
    }

    val adapter by lazy {
        CompactCandidateViewAdapter(scope).apply {
            setOnItemClickListener { _, _, position ->
                // 拼音组合过滤只是展示层重排，必须用原始下标去选词，
                // 否则会选中 Rime 原始顺序里同位置的词（选「社区」上屏「切入」）。
                val candidateIndex = displayToOriginalIndices.getOrNull(position) ?: position
                rime.launchOnReady { it.selectCandidate(candidateIndex, global = true) }
            }
            setOnItemLongClickListener { _, view, position ->
                val candidateIndex = displayToOriginalIndices.getOrNull(position) ?: position
                inputView.showCandidateActionMenu(candidateIndex, items[position].text, view, global = true)
                true
            }
        }
    }

    fun updateLayoutParams(minWidth: Int, flexGrow: Float) {
        layoutMinWidth = minWidth
        layoutFlexGrow = flexGrow
    }

    private val measureTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measureCommentPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * 按候选栏可用宽度算候选项的字号档位。
     *
     * 候选栏是单行 flexbox，默认 `flexShrink = 1`：候选总宽超屏时每条会被等比例压窄，
     * [com.osfans.trime.ime.candidates.CandidateItemUi] 的 AutoScaleTextView 再把文字
     * 整体缩放——英文/密码这种长串一打长，整排候选就一起塌成又小又暗的一行。
     * 这里改成先整档退字号（每档 5%），放得下就保持倍数原字号，最低只退到
     * [CandidateBarFit.minStep]（当前倍数的 50%，且不低于 1× 基础字号）。
     */
    private fun computeTextSizeStep(candidates: Array<CandidateProto>): Float {
        val available = availableWidth()
        if (available <= 0f || candidates.isEmpty()) return 1f
        val limit = available * CandidateBarFit.SAFETY
        return CandidateBarFit.fitStep(CandidateScale.current()) { step ->
            requiredWidth(candidates, step) <= limit
        }
    }

    /** 候选栏可用宽度（px）；未布局时为 0。 */
    private fun availableWidth(): Float {
        val w = view.width
        return if (w > 0) w.toFloat() else 0f
    }

    private fun prepareMeasurePaints(step: Float) {
        val style = theme.style
        measureTextPaint.typeface = theme.fonts.candidate
        measureTextPaint.textSize = style.scaledCandidateTextSize * step
        measureCommentPaint.typeface = theme.fonts.comment
        measureCommentPaint.textSize = style.scaledCommentTextSize * step
    }

    private fun itemWidthOf(candidate: CandidateProto): Float {
        var width = itemPadding + measureTextPaint.measureText(candidate.text)
        if (candidate.comment.isNotEmpty()) {
            width += commentGap + measureCommentPaint.measureText(candidate.comment)
        }
        return max(width, minItemWidth)
    }

    private fun requiredWidth(
        candidates: Array<CandidateProto>,
        step: Float,
    ): Float {
        prepareMeasurePaints(step)
        var total = 0f
        candidates.forEachIndexed { index, candidate ->
            total += itemWidthOf(candidate)
            if (index > 0) total += itemSpacing
        }
        return total
    }

    /**
     * 退到最低档还是放不下时，只显示放得下的前几条（至少 1 条），
     * 剩下的交给候选栏右侧「展开」按钮的整屏候选窗，绝不把字压到看不清。
     */
    private fun visibleCountAt(
        candidates: Array<CandidateProto>,
        step: Float,
        limit: Float,
    ): Int {
        prepareMeasurePaints(step)
        var total = 0f
        var count = 0
        for (candidate in candidates) {
            val width = itemWidthOf(candidate) + if (count > 0) itemSpacing else 0f
            if (count > 0 && total + width > limit) break
            total += width
            count++
        }
        return max(count, 1).coerceAtMost(candidates.size)
    }

    private val itemPadding: Float get() = context.dp(theme.style.candidatePadding).toFloat() * 2
    private val commentGap: Float get() = context.dp(1).toFloat()
    private val minItemWidth: Float get() = context.dp(CandidateBarFit.MIN_ITEM_WIDTH_DP).toFloat()
    private val itemSpacing: Float get() = separatorDrawable.intrinsicWidth.toFloat()

    val layoutManager by lazy {
        object : FlexboxLayoutManager(context) {
            override fun canScrollHorizontally(): Boolean = false

            override fun canScrollVertically(): Boolean = false

            override fun onLayoutCompleted(state: RecyclerView.State?) {
                super.onLayoutCompleted(state)
                val cnt = this.childCount
                if (secondLayoutPassNeeded) {
                    if (cnt < adapter.itemCount) {
                        // [^2] RecyclerView can't display all candidates
                        // update LayoutParams in onLayoutCompleted would trigger another
                        // onLayoutCompleted, skip the second one to avoid infinite loop
                        if (secondLayoutPassDone) return
                        secondLayoutPassDone = true
                        for (i in 0 until cnt) {
                            getChildAt(i)!!.updateLayoutParams<LayoutParams> {
                                flexGrow = 1f
                            }
                        }
                    } else {
                        secondLayoutPassNeeded = false
                    }
                }
                refreshUnrolled(cnt)
            }
        }
    }

    private val separatorDrawable by lazy {
        ShapeDrawable(RectShape()).apply {
            val spacing = theme.style.candidateSpacing
            val intrinsicSize = max(spacing, context.dp(spacing)).toInt()
            intrinsicWidth = intrinsicSize
            intrinsicHeight = intrinsicSize
            paint.color = scope.colors.candidateSeparatorColor
        }
    }

    val view by lazy {
        object : RecyclerView(context) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                if (fillStyle == CompactCandidateMode.AUTO_FILL) {
                    val maxSpanCount = maxSpanCountPref.getValue()
                    layoutMinWidth = w / maxSpanCount - separatorDrawable.intrinsicWidth
                }
                // 候选栏宽度变了（横竖屏切换），字号档位要按新宽度重算
                if (w != oldw) {
                    post { lastData?.let { applyCandidateList(it) } }
                }
            }
        }
        context.recyclerView(R.id.candidate_view) {
            itemAnimator = null
            isFocusable = false
            isFocusableInTouchMode = false
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                defaultFocusHighlightEnabled = false
            }
            adapter = this@CompactCandidateDelegate.adapter
            layoutManager = this@CompactCandidateDelegate.layoutManager
            addItemDecoration(FlexboxVerticalDecoration(separatorDrawable))
        }
    }

    override fun onCandidateListUpdate(data: Candidates.Bulk) {
        lastData = data
        if (data.candidates.isEmpty()) {
            activeFilterPinyin = null
        }
        applyCandidateList(data)
    }

    private fun applyCandidateList(data: Candidates.Bulk) {
        val total = data.total
        val filter = activeFilterPinyin
        val filtered =
            ChinesePinyinHelper.filterAndSortCandidatesWithIndices(data.candidates, filter.orEmpty())
        val allCandidates = filtered.candidates
        // 高亮下标也是 Rime 原始下标，重排后要换算成显示位置，否则高亮会落在错词上。
        val highlighted = filtered.displayIndex(data.highlighted)

        // 先按宽度退字号档位；退到最低档仍放不下时只显示放得下的前几条，
        // 让 flexbox 没有机会把整排候选等比压成密密麻麻的小字。
        val step = computeTextSizeStep(allCandidates)
        val available = availableWidth()
        val limit = available * CandidateBarFit.SAFETY
        val shownCount =
            if (available > 0f && requiredWidth(allCandidates, step) > limit) {
                visibleCountAt(allCandidates, step, limit)
            } else {
                allCandidates.size
            }
        val candidates = if (shownCount < allCandidates.size) allCandidates.take(shownCount).toTypedArray() else allCandidates
        displayToOriginalIndices =
            if (shownCount < filtered.originalIndices.size) {
                filtered.originalIndices.copyOf(shownCount)
            } else {
                filtered.originalIndices
            }
        val shownHighlighted = if (highlighted in candidates.indices) highlighted else -1

        val maxSpanCount = maxSpanCountPref.getValue()

        when (fillStyle) {
            CompactCandidateMode.NEVER_FILL -> {
                layoutMinWidth = 0
                layoutFlexGrow = 0f
                secondLayoutPassNeeded = false
            }

            CompactCandidateMode.AUTO_FILL -> {
                layoutMinWidth = view.width / maxSpanCount - separatorDrawable.intrinsicWidth
                layoutFlexGrow = if (candidates.size < maxSpanCount) 0f else 1f
                // [^1] total candidates count < maxSpanCount
                secondLayoutPassNeeded = candidates.size < maxSpanCount
                secondLayoutPassDone = false
            }

            CompactCandidateMode.ALWAYS_FILL -> {
                layoutMinWidth = 0
                layoutFlexGrow = 1f
                secondLayoutPassNeeded = false
            }
        }

        adapter.updateLayoutParams(layoutMinWidth, layoutFlexGrow)
        adapter.updateTextSizeStep(step)
        adapter.updateCandidates(candidates, total, shownHighlighted)

        // not sure why empty candidates won't trigger `FlexboxLayoutManager#onLayoutCompleted()`
        if (candidates.isEmpty()) {
            refreshUnrolled(0)
        }
    }
}
