/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import java.util.concurrent.atomic.AtomicReference

/**
 * 剪贴板搜索结果 → IME 的一次性上屏通道。
 *
 * 为什么需要：搜索页是 Activity，IME 是 Service，搜索结果没法直接 InputConnection 上屏。
 * 搜索页选中的文本放这里，回到应用重新弹出键盘时由 InputView.startInput 消费并 commitText
 * （与 PhotoOcrBridge / RimiLoginRequest 同款一次性标志语义）。
 */
object ClipboardSearchBridge {
    private val pending = AtomicReference<String?>(null)

    fun setPending(text: String) {
        pending.set(text)
    }

    fun peek(): String? = pending.get()

    /** 取走待上屏文本；没有则返回 null。 */
    fun consume(): String? = pending.getAndSet(null)
}
