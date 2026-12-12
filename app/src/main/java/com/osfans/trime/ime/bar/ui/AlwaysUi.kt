/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.bar.ui

import android.content.Context
import android.widget.ViewAnimator
import androidx.annotation.DrawableRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import com.osfans.trime.R
import com.osfans.trime.data.prefs.CandidateScale
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.ToolBar
import com.osfans.trime.data.theme.model.scaledCandidateTextSize
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent
import timber.log.Timber
import java.io.File

class AlwaysUi(
    override val ctx: Context,
    private val scope: ThemeScope,
    private val onButtonClick: ((String) -> Unit)? = null,
    private val onCandidateScaleStep: ((Int) -> Unit)? = null,
    private val onAsciiToggle: (() -> Unit)? = null,
) : Ui {
    private val theme: Theme get() = scope.theme

    enum class State {
        Toolbar,
        Clipboard,
        InlineSuggestion,
    }

    var currentState = State.Toolbar
        private set

    private fun toolButton(
        buttonConfig: ToolBar.Button?,
        @DrawableRes icon: Int = 0,
    ): ToolButton = if (buttonConfig != null) {
        ToolButton(ctx, buttonConfig, scope).apply {
            setOnClickListener { onButtonClick?.invoke(buttonConfig.action) }
            val longPressAction = buttonConfig.longPressAction
            if (longPressAction.isNotEmpty()) {
                setOnLongClickListener {
                    onButtonClick?.invoke(longPressAction)
                    true
                }
            }
        }
    } else {
        ToolButton(ctx, icon, scope).apply {
            setOnClickListener { onButtonClick?.invoke("") }
        }
    }

    val buttonsUi = ButtonsBarUi(ctx, scope, onButtonClick)

    val clipboardUi = ClipboardSuggestionUi(ctx, scope)

    val inlineSuggestionsUi = InlineSuggestionsUi(ctx)

    val hideKeyboardButton = ToolButton(ctx, R.drawable.ic_baseline_arrow_drop_down_24, scope)
    private val rightMostButton =
        ViewAnimator(ctx).apply {
            add(hideKeyboardButton, lParams(matchParent, matchParent))
            buttonsUi.firstButton?.let { add(it, lParams(matchParent, matchParent)) }
        }

    private val leftMostButton = toolButton(
        theme.toolBar.primaryButton,
        R.drawable.ic_baseline_more_horiz_24,
    )

    /**
     * 候选词倍数调节按钮：紧跟在左上角三点按钮右侧。
     * 单击 +0.5×、长按 -0.5×（1× ~ 4× 循环），默认 2×。
     */
    private val candidateScaleButton =
        ToolButton(
            ctx,
            ToolBar.Button(
                foreground = ToolBar.Button.Foreground(
                    fontSize = theme.style.scaledCandidateTextSize * 0.75f,
                ),
            ),
            scope,
        ).apply {
            setTextLabel(CandidateScale.label())
            contentDescription = "候选词 ${CandidateScale.label()}"
            setOnClickListener {
                scaleLog("scaleButton CLICK")
                post { onCandidateScaleStep?.invoke(1) }
            }
            setOnLongClickListener {
                scaleLog("scaleButton LONGCLICK")
                post { onCandidateScaleStep?.invoke(-1) }
                true
            }
        }

    /**
     * 中英文直接切换按钮：位置在左上角三点按钮与候选词倍数按钮之间（爸爸令 2026-12-13）。
     * 单击切换 rime 的 ascii_mode：中文态显示「中」（点它进英文）、英文态显示「英」。
     * 标签由 InputBarDelegate 依据 Rime option 回写（[updateAsciiMode]），按钮自身不碰引擎。
     */
    private val asciiModeButton =
        ToolButton(
            ctx,
            ToolBar.Button(
                foreground = ToolBar.Button.Foreground(
                    fontSize = theme.style.scaledCandidateTextSize * 0.75f,
                ),
            ),
            scope,
        ).apply {
            setTextLabel(ASCII_LABEL_CN)
            contentDescription = "切换中英文输入（当前中文）"
            setOnClickListener {
                post { onAsciiToggle?.invoke() }
            }
        }

    private val animator =
        ViewAnimator(ctx).apply {
            add(buttonsUi.root, lParams(matchParent, matchParent))
            add(clipboardUi.root, lParams(matchParent, matchParent))
            add(inlineSuggestionsUi.root, lParams(matchParent, matchParent))
        }

    override val root: ConstraintLayout = constraintLayout {
        val (leftWidth, leftHeight) = buttonsUi.getButtonSize(theme.toolBar.primaryButton)
        val (rightWidth, rightHeight) = buttonsUi.getButtonSize(theme.toolBar.buttons.firstOrNull())
        val (scaleWidth, scaleHeight) = buttonsUi.getButtonSize(null)

        // 宽度一律 wrapContent：固定方形宽(=scaledCandidateBarHeight)在 3.5×/4× 时
        // 三按钮总宽超屏宽，endOfParent 的收键盘按钮会叠在倍数标签中心上吞掉点击
        // （2026-12-10 真机 scale_debug.log 实锤：点标签中心=hideKeyboardButton clicked）。
        // 高度保留方形倍数保证竖向触摸区；图标/文字视觉大小不变（CENTER_INSIDE/label 自撑）。
        add(
            leftMostButton,
            lParams(wrapContent, leftHeight) {
                startOfParent()
                centerVertically()
            },
        )
        add(
            asciiModeButton,
            lParams(wrapContent, scaleHeight) {
                after(leftMostButton)
                centerVertically()
            },
        )
        add(
            candidateScaleButton,
            lParams(wrapContent, scaleHeight) {
                after(asciiModeButton)
                centerVertically()
            },
        )
        add(
            rightMostButton,
            lParams(wrapContent, rightHeight) {
                endOfParent()
                centerVertically()
            },
        )
        add(
            animator,
            lParams(matchConstraints, matchParent) {
                after(candidateScaleButton)
                before(rightMostButton)
                endOfParent()
                centerVertically()
            },
        )
    }.apply {
        updateRightMostButton(State.Toolbar)
    }

    private fun scaleLog(msg: String) {
        runCatching {
            File(ctx.getExternalFilesDir(null), "scale_debug.log")
                .appendText("${System.currentTimeMillis()} $msg\n")
        }
    }

    fun updateButtonsStyle(option: String, enabled: Boolean) {
        leftMostButton.updateStyle(option, enabled)
        buttonsUi.firstButton?.updateStyle(option, enabled)
        buttonsUi.updateStyle(option, enabled)
    }

    fun toggleOptions(): Set<String> = buildSet {
        leftMostButton.option?.let { add(it) }
        buttonsUi.firstButton?.option?.let { add(it) }
        buttonsUi.root.children.forEach { (it as ToolButton).option?.let { add(it) } }
    }

    fun updateState(state: State) {
        Timber.d("Switch always ui to $state")
        animator.displayedChild = state.ordinal
        currentState = state
        updateRightMostButton(state)
        updateLeftMostButton(state)
    }

    /** 同步中英文按钮标签：英文态（ascii_mode=true）显示「英」，中文态显示「中」。 */
    fun updateAsciiMode(enabled: Boolean) {
        asciiModeButton.setTextLabel(if (enabled) ASCII_LABEL_EN else ASCII_LABEL_CN)
        asciiModeButton.contentDescription =
            if (enabled) "切换中英文输入（当前英文）" else "切换中英文输入（当前中文）"
    }

    /** Restyles the toolbar area after a scheme switch. */
    fun refreshColors() {
        leftMostButton.refreshColors()
        asciiModeButton.refreshColors()
        candidateScaleButton.refreshColors()
        hideKeyboardButton.refreshColors()
        buttonsUi.refreshColors()
        clipboardUi.refreshColors()
    }

    private fun updateRightMostButton(state: State) {
        val hasFirstButton = buttonsUi.firstButton != null
        val showFirst = hasFirstButton && (theme.toolBar.buttons.isNotEmpty() || state != State.Toolbar)
        rightMostButton.displayedChild = if (showFirst) 1 else 0
    }

    private fun updateLeftMostButton(state: State) {
        val buttonConfig =
            if (state == State.Toolbar) {
                theme.toolBar.primaryButton
            } else {
                theme.toolBar.buttons.firstOrNull()
            }

        val (_, buttonHeight) = buttonsUi.getButtonSize(buttonConfig)
        leftMostButton.layoutParams = leftMostButton.layoutParams.apply {
            width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            height = buttonHeight
        }
    }

    companion object {
        /** 中英文切换按钮的两种标签：中文态=「中」，英文态（ascii_mode=true）=「英」。 */
        const val ASCII_LABEL_CN = "中"
        const val ASCII_LABEL_EN = "英"
    }
}
