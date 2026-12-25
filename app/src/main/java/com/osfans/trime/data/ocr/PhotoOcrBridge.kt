/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import android.net.Uri
import java.util.concurrent.atomic.AtomicReference

/**
 * 拍照识字：选图/拍照 Activity → IME 的一次性结果通道。
 *
 * 为什么需要：IME 是 Service，不能 startActivityForResult；走
 * [com.osfans.trime.ui.photo.PhotoOcrPickerActivity] 透明中转页拿到 Uri 后
 * 放进这里，回到应用键盘弹出时由 InputView.startInput 消费并落到识字窗。
 * 与 RimiLoginRequest 同款一次性标志语义。
 */
object PhotoOcrBridge {
    private val pending = AtomicReference<Uri?>(null)

    fun setPending(uri: Uri) {
        pending.set(uri)
    }

    fun peek(): Uri? = pending.get()

    /** 取走待处理图片；没有则返回 null。 */
    fun consume(): Uri? = pending.getAndSet(null)
}
