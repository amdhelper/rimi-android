/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.rimi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 井同款听写动画规格回归（与桌面 test_reveal_overlay.py 同口径）。 */
class DictationRevealSpecTest {
    @Test
    fun revealClampLow() {
        assertEquals(280L, DictationRevealSpec.revealDurationMs(0))
        assertEquals(280L, DictationRevealSpec.revealDurationMs(1))
        assertEquals(280L, DictationRevealSpec.revealDurationMs(19))
    }

    @Test
    fun revealLinearMid() {
        assertEquals(420L, DictationRevealSpec.revealDurationMs(30))
        assertEquals(560L, DictationRevealSpec.revealDurationMs(40))
    }

    @Test
    fun revealClampHigh() {
        assertEquals(650L, DictationRevealSpec.revealDurationMs(47))
        assertEquals(650L, DictationRevealSpec.revealDurationMs(500))
    }

    @Test
    fun flyStart() {
        val s = DictationRevealSpec.flyState(0f, -300f, -340f)
        assertEquals(0f, s.dy, 1e-4f)
        assertEquals(1f, s.scale, 1e-4f)
        assertEquals(1f, s.alpha, 1e-4f)
    }

    @Test
    fun flySplitPoint() {
        val s = DictationRevealSpec.flyState(DictationRevealSpec.FLY_SPLIT, -300f, -340f)
        assertEquals(-300f, s.dy, 0.5f)
        assertEquals(0.88f, s.scale, 1e-3f)
        assertEquals(1f, s.alpha, 1e-4f)
    }

    @Test
    fun flyEnd() {
        val s = DictationRevealSpec.flyState(1f, -300f, -340f)
        assertEquals(-340f, s.dy, 0.5f)
        assertEquals(0.82f, s.scale, 1e-3f)
        assertEquals(0f, s.alpha, 1e-3f)
    }

    @Test
    fun flyMonotonicUpward() {
        var prev = 0f
        for (i in 1..100) {
            val s = DictationRevealSpec.flyState(i / 100f, -300f, -340f)
            assertTrue("dy must be monotonic up at $i", s.dy <= prev + 1e-3f)
            prev = s.dy
        }
    }

    @Test
    fun fadeOnlyLastSegment() {
        val t = DictationRevealSpec.FLY_SPLIT + (1 - DictationRevealSpec.FLY_SPLIT) * 0.5f
        val s = DictationRevealSpec.flyState(t, -300f, -340f)
        assertEquals(1f, s.alpha, 1e-4f)
    }

    @Test
    fun shownCharsCeil() {
        assertEquals(0, DictationRevealSpec.shownChars(10, 0f))
        assertEquals(1, DictationRevealSpec.shownChars(10, 0.05f))
        assertEquals(10, DictationRevealSpec.shownChars(10, 1f))
        assertEquals(10, DictationRevealSpec.shownChars(10, 2f))
    }

    @Test
    fun imeTrajectoryNormal() {
        val (apex, final) = DictationRevealSpec.imeTrajectory(600f, 330f)!!
        assertEquals(-330f, apex, 1e-3f) // min(330, 360)
        assertEquals(-600f, final, 1e-3f)
        assertTrue(final <= apex)
    }

    @Test
    fun imeTrajectorySmallHeadroom() {
        val (apex, final) = DictationRevealSpec.imeTrajectory(100f, 330f)!!
        assertEquals(-60f, apex, 1e-3f) // 60% headroom
        assertEquals(-100f, final, 1e-3f)
    }

    @Test
    fun imeTrajectoryNoRoom() {
        assertNull(DictationRevealSpec.imeTrajectory(0f, 330f))
        assertNull(DictationRevealSpec.imeTrajectory(-5f, 330f))
    }
}
