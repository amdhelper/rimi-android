/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.data.rimi.BlockedCandidates
import com.osfans.trime.ui.common.PaddingPreferenceFragment
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.addPreference
import com.osfans.trime.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 已屏蔽候选（CyIME 对标 P1-5，2026-12-26 爸爸令）。
 *
 * 候选栏长按 →「屏蔽该词」写进 `blocked_candidates.txt`（lua 滤镜把该词从候选流里整条丢掉）；
 * 本页逐条恢复 / 一键恢复全部。恢复后重发一次引擎响应，候选栏立即恢复该词。
 */
class BlockedCandidatesFragment : PaddingPreferenceFragment() {
    private val trackedDialogs = mutableListOf<AlertDialog>()

    private fun AlertDialog.showTracked(): AlertDialog {
        trackedDialogs += this
        setOnDismissListener { trackedDialogs.remove(this) }
        show()
        return this
    }

    override fun onDestroyView() {
        trackedDialogs.toList().forEach { runCatching { it.dismiss() } }
        trackedDialogs.clear()
        super.onDestroyView()
    }

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        render()
    }

    private fun render() {
        val screen = preferenceScreen ?: return
        val words = BlockedCandidates.list()
        screen.removeAll()

        screen.addCategory(R.string.blocked_candidates_title) {
            isIconSpaceReserved = false
            addPreference(
                title = getString(R.string.blocked_candidates_hint),
                summary = getString(R.string.blocked_candidates_hint_summary, words.size),
            )
            if (words.isEmpty()) {
                addPreference(
                    title = getString(R.string.blocked_candidates_empty),
                    summary = getString(R.string.blocked_candidates_empty_summary),
                )
            } else {
                words.forEach { word ->
                    addPreference(
                        title = word,
                        summary = getString(R.string.blocked_candidates_restore_one),
                        onClick = { restore(word) },
                    )
                }
                addPreference(
                    title = getString(R.string.blocked_candidates_restore_all),
                    summary = getString(R.string.blocked_candidates_restore_all_summary),
                    onClick = { confirmRestoreAll() },
                )
            }
        }
        // 每次重绘把列表滚回顶部，恢复一条后位置不跳
        runCatching { listView?.scrollToPosition(0) }
    }

    private fun restore(word: String) {
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { BlockedCandidates.restore(word) }
                refreshCandidates()
            }.onSuccess {
                context?.toast(getString(R.string.blocked_candidates_restored, word))
            }.onFailure {
                context?.toast(
                    getString(
                        R.string.blocked_candidates_failed,
                        it.message ?: it.toString(),
                    ),
                )
            }
            render()
        }
    }

    private fun confirmRestoreAll() {
        val ctx = context ?: return
        AlertDialog
            .Builder(ctx)
            .setTitle(R.string.blocked_candidates_restore_all)
            .setMessage(R.string.blocked_candidates_restore_all_confirm)
            .setPositiveButton(R.string.blocked_candidates_restore_all) { _, _ -> restoreAll() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .showTracked()
    }

    private fun restoreAll() {
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { BlockedCandidates.clearAll() }
                refreshCandidates()
            }.onSuccess {
                context?.toast(getString(R.string.blocked_candidates_restored_all))
            }.onFailure {
                context?.toast(
                    getString(
                        R.string.blocked_candidates_failed,
                        it.message ?: it.toString(),
                    ),
                )
            }
            render()
        }
    }

    /** 词表已改：重发一次引擎响应，让正在输入的候选栏立刻去掉/恢复该词。 */
    private suspend fun refreshCandidates() {
        runCatching {
            val session = RimeDaemon.createSession(javaClass.name)
            try {
                session.runOnReady { refreshResponse() }
            } finally {
                RimeDaemon.destroySession(javaClass.name)
            }
        }
    }
}
