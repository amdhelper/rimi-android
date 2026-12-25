/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.photo

import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.data.ocr.PhotoOcrRecognizer
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.window.BoardWindow
import com.osfans.trime.ime.window.BoardWindowManager
import com.osfans.trime.ui.photo.PhotoOcrPickerActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.wrapContent

/**
 * 拍照识字窗口（三点菜单 → 拍照识字，P2-6）。
 *
 * 流程：拍照/选图（[PhotoOcrPickerActivity] 透明中转）→ 回到键盘时
 * InputView.startInput 消费 [com.osfans.trime.data.ocr.PhotoOcrBridge] 待处理 Uri
 * 并打开本窗 → 离线版面分析 + PP-OCRv5 单行识别 → 逐行列出结果，
 * 点任意一行上屏（全部上屏=换行拼接）。
 *
 * 完全离线，无新增权限；x86 模拟器无预编译 so 时显示「识别引擎不可用」。
 */
class PhotoOcrWindow(
    di: DI,
    private val pendingUri: Uri? = null,
) : BoardWindow.BarBoardWindow(di) {
    private val service: TrimeInputMethodService by instance()
    private val scope: ThemeScope by instance()
    private val windowManager: BoardWindowManager by instance()
    private val theme: Theme get() = scope.theme

    override val title: String get() = context.getString(R.string.photo_ocr_title)

    // 标题不随候选倍数放大（UI chrome，防挤占结果区；与手写窗同约定）。
    override val scaleTitle: Boolean = false

    private var viewCreated = false
    private var recognizeJob: Job? = null
    private var resultLines: List<String> = emptyList()

    private val statusView by lazy {
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
        }
    }

    private val resultRow by lazy {
        LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    }

    private val resultScroll by lazy {
        ScrollView(context).apply {
            isFillViewport = true
            addView(
                resultRow,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private val actionButtons = mutableListOf<TextView>()

    private fun makeActionButton(
        labelRes: Int,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        setText(labelRes)
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setOnClickListener { onClick() }
        actionButtons.add(this)
    }

    private val actionRow by lazy {
        context.horizontalLayout {
            val gap = context.dp(4)
            fun params() = lParams(0, context.dp(48), weight = 1f).apply {
                marginStart = gap
                marginEnd = gap
            }
            add(
                makeActionButton(R.string.photo_ocr_camera) {
                    PhotoOcrPickerActivity.start(service, PhotoOcrPickerActivity.MODE_CAMERA)
                },
                params(),
            )
            add(
                makeActionButton(R.string.photo_ocr_gallery) {
                    PhotoOcrPickerActivity.start(service, PhotoOcrPickerActivity.MODE_GALLERY)
                },
                params(),
            )
            add(makeActionButton(R.string.photo_ocr_commit_all) { commitAll() }, params())
        }
    }

    private val root by lazy {
        context.verticalLayout {
            add(
                actionRow,
                lParams(matchParent, wrapContent).apply {
                    topMargin = context.dp(4)
                    bottomMargin = context.dp(4)
                },
            )
            add(statusView, lParams(matchParent, wrapContent))
            add(resultScroll, lParams(matchParent, 0, weight = 1f))
        }
    }

    private fun styleButton(button: TextView) {
        button.setTextColor(scope.colors.keyTextColor)
        button.background =
            GradientDrawable().apply {
                setColor(scope.colors.keyBackColor)
                cornerRadius = context.dp(8).toFloat()
                // 与手写控制键同款描边：键面与面板同色时靠描边分出按钮区
                setStroke(context.dp(2), scope.colors.labelColor)
            }
    }

    private fun styleResultItem(item: TextView) {
        item.setTextColor(scope.colors.candidateTextColor)
        item.background =
            GradientDrawable().apply {
                setColor(scope.colors.keyBackColor)
                cornerRadius = context.dp(6).toFloat()
                setStroke(context.dp(1), scope.colors.candidateSeparatorColor)
            }
    }

    private fun styleAll() {
        statusView.setTextColor(scope.colors.commentTextColor)
        actionButtons.forEach { styleButton(it) }
        resultRow.childViews.forEach { (it as? TextView)?.let(::styleResultItem) }
    }

    private val ViewGroup.childViews: List<View>
        get() = (0 until childCount).map { getChildAt(it) }

    private fun showStatus(res: Int) {
        statusView.setText(res)
    }

    private fun showStatus(text: String) {
        statusView.text = text
    }

    private fun showResult(result: PhotoOcrRecognizer.Result) {
        resultLines = result.lines
        resultRow.removeAllViews()
        when {
            result.error == PhotoOcrRecognizer.ERROR_DECODE -> showStatus(R.string.photo_ocr_read_failed)
            result.error == PhotoOcrRecognizer.ERROR_ENGINE -> showStatus(R.string.photo_ocr_engine_unavailable)
            result.lines.isEmpty() -> showStatus(R.string.photo_ocr_no_text)
            else -> showStatus(context.getString(R.string.photo_ocr_found_lines, result.lines.size))
        }
        result.lines.forEach { line ->
            val item =
                TextView(context).apply {
                    text = line
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.style.candidateTextSize)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                    setOnClickListener { service.commitText(line) }
                }
            styleResultItem(item)
            resultRow.addView(
                item,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        resultScroll.scrollTo(0, 0)
    }

    private fun commitAll() {
        if (resultLines.isEmpty()) return
        service.commitText(resultLines.joinToString("\n"))
    }

    private fun recognize(uri: Uri) {
        recognizeJob?.cancel()
        showStatus(R.string.photo_ocr_recognizing)
        recognizeJob =
            service.lifecycleScope.launch {
                val result = PhotoOcrRecognizer.recognizeUri(service, uri)
                // 窗口可能已切走/销毁：只在仍是当前窗时回写 UI
                if (!windowManager.isAttached(this@PhotoOcrWindow)) return@launch
                showResult(result)
            }
    }

    override fun onCreateView(): View {
        viewCreated = true
        return root
    }

    override fun onAttached() {
        styleAll()
        resultRow.removeAllViews()
        resultLines = emptyList()
        val uri = pendingUri
        if (uri != null) {
            recognize(uri)
        } else {
            showStatus(R.string.photo_ocr_hint_pick)
        }
    }

    override fun onDetached() {
        recognizeJob?.cancel()
        recognizeJob = null
        resultRow.removeAllViews()
        resultLines = emptyList()
    }

    override fun refreshColors() {
        if (!viewCreated) return
        styleAll()
    }
}
