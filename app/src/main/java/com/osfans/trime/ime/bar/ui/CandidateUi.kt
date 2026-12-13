// SPDX-FileCopyrightText: 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.ime.bar.ui

import android.content.Context
import android.view.View
import com.osfans.trime.R
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.scaledCandidateBarHeight
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import kotlin.math.min

class CandidateUi(
    override val ctx: Context,
    private val scope: ThemeScope,
    private val compatView: View,
) : Ui {
    private val theme: Theme get() = scope.theme

    val unrollButton =
        ToolButton(ctx, R.drawable.ic_baseline_expand_more_24, scope).apply {
            visibility = View.INVISIBLE
        }

    /**
     * 展开按钮宽度上限（dp）。
     *
     * 原本按钮是「正方形 = 候选栏整行高度」，在高倍数下 4× 会占到 560px 宽（屏宽的一半），
     * 候选区被压到 666px，长候选只能靠缩字硬塞。这里只放大触控高度，宽度封顶，
     * 把横向空间还给候选词。
     */
    private val unrollButtonWidth
        get() = ctx.dp(min(theme.style.scaledCandidateBarHeight, UNROLL_BUTTON_MAX_WIDTH_DP))

    override val root =
        ctx.constraintLayout {
            add(
                unrollButton,
                lParams(unrollButtonWidth) {
                    centerVertically()
                    endOfParent()
                },
            )
            add(
                compatView,
                lParams {
                    centerVertically()
                    startOfParent(dp(theme.style.candidatePadding / 2))
                    before(unrollButton)
                },
            )
        }

    /** Restyles the candidate bar after a scheme switch. */
    fun refreshColors() {
        unrollButton.refreshColors()
    }

    private companion object {
        /** 展开按钮宽度上限（dp）：高倍数下不让它按整行高度撑成方块吃掉候选区。 */
        const val UNROLL_BUTTON_MAX_WIDTH_DP = 56
    }
}
