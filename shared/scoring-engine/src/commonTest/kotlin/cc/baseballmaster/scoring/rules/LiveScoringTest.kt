package cc.baseballmaster.scoring.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveScoringTest {
    @Test fun pitchCountsAndTerminalActions() {
        for (balls in 0..3) for (strikes in 0..2) for (pitch in LivePitch.entries) {
            val r = LiveScoring.pitch(pitch, balls, strikes, 5, true, 0, false, false, false)
            val end = when {
                pitch == LivePitch.ball && balls == 3 -> LiveFinish.walk
                pitch == LivePitch.calledStrike && strikes == 2 -> LiveFinish.calledOut
                pitch == LivePitch.swingingStrike && strikes == 2 -> LiveFinish.swingingOut
                else -> LiveFinish.ongoing
            }
            assertEquals(end, r.finish)
            assertEquals(6, r.appearancePitches)
            assertEquals(if (pitch == LivePitch.ball) 0 else 1, r.strikeDelta)
            if (pitch == LivePitch.foul && strikes == 2) assertEquals(2, r.strikes)
        }
    }

    @Test fun coachSlowPitchAndUnthrownPenalty() {
        fun coach(action: LivePitch) = LiveScoring.pitch(action, 0, 2, 5, true, 6, false, false, false)
        assertEquals(LiveFinish.pitchLimit, coach(LivePitch.ball).finish)
        assertEquals(LiveFinish.swingingOut, coach(LivePitch.swingingStrike).finish)
        val foul = LiveScoring.pitch(LivePitch.foul, 2, 2, 3, true, 0, true, true, false)
        assertTrue(foul.extraFoul)
        assertEquals(LiveFinish.foulOut, LiveScoring.pitch(LivePitch.foul, 2, 2, 4, true, 0, true, true, foul.extraFoul).finish)
        val penalty = LiveScoring.pitch(LivePitch.ball, 3, 1, 4, false, 0, true, false, false)
        assertEquals(LiveFinish.walk, penalty.finish)
        assertEquals(0, penalty.pitchDelta)
        assertEquals(4, penalty.appearancePitches)
    }

    @Test fun forcedAndUnforcedBases() {
        for (first in listOf(true, false)) for (second in listOf(true, false)) {
            assertEquals(if (first && second) 4 else 0, LiveScoring.forcedDestination(3, first, second))
            assertEquals(if (first) 3 else 0, LiveScoring.forcedDestination(2, first, second))
        }
        val bases = LiveScoring.resolve(listOf(LiveMove(0, 3, 4, true), LiveMove(1, 2, 4, false),
            LiveMove(2, 1, -1, true), LiveMove(3, 0, 1, true)), Int.MAX_VALUE)
        assertEquals(0, bases.scorers.single().index)
        assertEquals(1, bases.outs)
        assertEquals(3, bases.occupied.single().index)
    }

    @Test fun timingAppealsWalkOffAndLimit() {
        val moves = (0..3).map { LiveMove(it, it, 4, true) }
        fun settle(cancel: Boolean = false, appeal: Int = -1, cap: Int = 4, win: Int = 0, fence: Boolean = false) =
            LiveScoring.adjudicate(moves, cancel, appeal, cap, win, 4, 4, fence)
        assertTrue(settle(cancel = true).effective.isEmpty())
        assertEquals(listOf(2, 3), settle(appeal = 1).effective.map { it.origin })
        assertEquals(1, settle(cap = 1).effective.size)
        assertEquals(2, settle(win = 2).walkOffBases)
        assertEquals(listOf(3, 2), settle(win = 2).effective.map { it.origin })
        assertEquals(4, settle(win = 2, fence = true).effective.size)
        assertEquals(0, settle(win = 2, cap = 1).walkOffBases)
    }

    @Test fun creditsAndInningBoundaries() {
        assertFalse(LiveScoring.credit(LiveContact.error, false, false).allowRBI)
        assertEquals(2, LiveScoring.credit(LiveContact.double, false, false).bases)
        assertEquals(1, LiveScoring.outs(2, 2).recorded)
        assertTrue(LiveScoring.outs(2, 1).endsHalf)
        assertTrue(LiveScoring.needsDecision(6, true, 6, 2, 1))
        assertFalse(LiveScoring.needsDecision(6, true, 6, 1, 2))
        assertFalse(LiveScoring.walkOff(6, false, 6, 3, 2, true))
        assertEquals(0, LiveScoring.nextBatter(8, 9))
    }
}
