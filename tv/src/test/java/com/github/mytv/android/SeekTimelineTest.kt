package com.github.mytv.android

import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class SeekTimelineTest {
    @Test fun tapsSlideAndReverseFromTheVisiblePosition() {
        val m = SeekMotion(0.5f)
        m.slide(0.2f, false, 100)
        assertEquals(0.5f, m.position(100), 0f)
        val mid = m.position(165)
        assertTrue(mid > 0.2f && mid < 0.5f)
        m.slide(0.6f, false, 165)
        assertEquals(mid, m.position(165), 0f)
        assertTrue(m.position(181) > mid)
        assertEquals(0.6f, m.position(325), 0f)
        assertFalse(m.running(325))
    }

    @Test fun sustainedHoldMovesEveryFrameAcrossRepeatBoundaries() {
        val m = SeekMotion(1f)
        var last = 1f
        for (i in 0..6) {
            val time = i * 448L
            val old = m.position(time)
            m.slide(1f - (i + 1) * 0.1f, true, time)
            assertEquals(old, m.position(time), 0f)
            for (frame in 1..28) {
                val x = m.position(time + frame * 16L)
                assertTrue(x < last && last - x < 0.005f)
                last = x
            }
        }
    }

    @Test fun releaseFinishesBeforeCommitWithoutOvershoot() {
        val m = SeekMotion(0.25f)
        m.slide(1f, true, 10)
        val before = m.position(95)
        m.release(95)
        assertEquals(before, m.position(95), 0f)
        assertTrue(m.position(145) in before..1f)
        assertEquals(1f, m.position(215), 0f)
        assertFalse(m.running(215))
        m.slide(1f, true, 300)
        assertFalse(m.running(300))
    }

    private fun live() = SeekTimeline(0, 172800000, 172800000, SeekTimeline.LIVE)

    @Test fun singleAndRepeatedTaps() {
        val s = live()
        s.signal(false, false, 0)
        assertEquals(15000L, s.origin - s.target)
        s.signal(false, false, 130)
        s.signal(false, false, 260)
        assertEquals(45000L, s.origin - s.target)
        assertEquals(760L, s.dueAt)
        s.signal(true, false, 400)
        assertEquals(30000L, s.origin - s.target)
        assertEquals(900L, s.dueAt)
    }

    @Test fun throttledEventsStillResetTimer() {
        val s = live()
        s.signal(false, false, 0)
        for (t in 50L..1950L step 50) s.signal(false, true, t)
        assertEquals(135000L, s.origin - s.target)
        assertEquals(2450L, s.dueAt)
        assertEquals("−02:15", s.offset())
    }

    @Test fun heldKeysRampByTimeAndStopAtSixtySecondsInBothDirections() {
        for (forward in listOf(false, true)) {
            val s = SeekTimeline(0, 1800000, 900000, SeekTimeline.REPLAY)
            val sign = if (forward) 1 else -1
            for (i in 0..12) {
                val previous = s.target
                s.signal(forward, i > 0, 100000L + i * 400L)
                assertEquals(sign * minOf(60000L, 15000L + i * 6000L), s.target - previous)
            }
        }
    }

    @Test fun irregularRepeatsUseElapsedMilliseconds() {
        val s = live()
        s.signal(false, false, 500)
        s.signal(false, true, 799)
        s.signal(false, true, 935)
        assertEquals(15000L + 21525L, s.origin - s.target)
    }

    @Test fun newPressOrReversalResetsSpeedWithinOnePendingSeek() {
        val s = live()
        s.signal(false, false, 0)
        for (i in 1..9) s.signal(false, true, i * 400L)
        val atSpeed = s.target
        s.signal(false, false, 3700)
        assertEquals(atSpeed - 15000L, s.target)
        s.signal(false, true, 4100)
        assertEquals(atSpeed - 36000L, s.target)
        s.signal(true, true, 4150)
        assertEquals(atSpeed - 21000L, s.target)
        assertEquals(4650L, s.dueAt)
    }

    @Test fun maximumStepStaysInsideTheProgrammeAndTheLivePoint() {
        for (forward in listOf(false, true)) {
            val s = SeekTimeline(1000, 1201000, 311000, SeekTimeline.LIVE, 621000)
            for (i in 0..8) s.signal(forward, i > 0, i * 400L)
            assertEquals(if (forward) 621000L else 1000L, s.target)
        }
    }

    @Test fun returningToOriginCancelsReload() {
        val s = live()
        s.signal(false, false, 1)
        s.signal(true, false, 101)
        assertFalse(s.changed)
        assertTrue(s.atLiveEdge)
    }

    @Test fun liveEdgeAndBounds() {
        val s = SeekTimeline(1000, 71000, 57000, SeekTimeline.LIVE)
        s.signal(true, false, 0)
        assertTrue(s.atLiveEdge)
        repeat(9) { s.signal(false, false, it * 40L) }
        assertEquals(1000L, s.target)
        assertEquals(0f, s.fraction(s.target), 0.001f)
    }

    @Test fun replayTailIsProtected() {
        val s = SeekTimeline(1000, 161000, 96000, SeekTimeline.REPLAY)
        s.signal(true, false, 50)
        assertEquals(101000L, s.target)
        val last = SeekTimeline(1000, 161000, 154000, SeekTimeline.REPLAY)
        last.signal(true, false, 100)
        assertFalse(last.changed)
    }

    @Test fun programmeAcrossMidnight() {
        val now = Calendar.getInstance().apply { clear(); set(2027, 0, 1, 0, 0, 10) }.timeInMillis
        val s = SeekTimeline(now - 1800000, now + 1800000, now, SeekTimeline.LIVE, now)
        s.signal(false, false, 1500)
        assertEquals("12/31 23:59:55", s.label(s.target))
        assertEquals("01/01 00:00:10", s.label(s.origin))
        assertEquals(3600000L, s.right - s.left)
        assertEquals(0.5f, s.fraction(s.origin), 0.001f)
    }

    @Test fun liveCannotLeaveCurrentProgrammeOrEnterFuture() {
        val s = SeekTimeline(1000, 601000, 32000, SeekTimeline.LIVE, 61000)
        repeat(7) { s.signal(false, false, it * 100L) }
        assertEquals(1000L, s.target)
        repeat(7) { s.signal(true, false, 900 + it * 100L) }
        assertEquals(61000L, s.target)
        assertEquals(0.1f, s.fraction(s.target), 0.001f)
        assertTrue(s.atLiveEdge)
        assertEquals(601000L, s.right)
    }

    @Test fun relativeMediaAndUnknownDuration() {
        val s = SeekTimeline(0, Long.MAX_VALUE, 120000, SeekTimeline.MEDIA)
        s.signal(true, false, 0)
        assertEquals("00:02:15", s.label(s.target))
        assertTrue(s.fraction(s.target) in 0.1f..0.99f)
    }
}
