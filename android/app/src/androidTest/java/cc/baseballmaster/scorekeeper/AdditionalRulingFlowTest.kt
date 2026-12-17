package cc.baseballmaster.scorekeeper

import androidx.test.ext.junit.runners.AndroidJUnit4
import cc.baseballmaster.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Each scenario drives the production buttons and verifies the saved Room game. */
@RunWith(AndroidJUnit4::class)
class AdditionalRulingFlowTest : SamePlayFixture() {
    private fun hits(vararg outcomes: Outcome) = outcomes.map { Command("play", outcome = it) }

    @Test fun wildPitchAndCatcherErrorArePartOfTheSameNewPitch() {
        val before = open(runner = true)
        click("record-runner")
        click("runner-event-wildPitch")
        click("add-follow-up")
        click("runner-pitch")
        click("runner-pitch-option-ball")
        val after = confirm(before, "save-runner")
        assertEquals(before.totalPitches + 1, after.totalPitches)
        assertEquals(before.balls + 1, after.balls)
        assertEquals(1, after.pitching.getValue(before.pitcher.id).wildPitches)
        assertEquals(1, after.reportFielding.getValue(before.fieldingPositions.getValue(2)).errors)
        assertEquals(1, after.awayRuns)
    }

    @Test fun doubleStealCaughtThenStealWithExtraBase() {
        val before = open(setup = hits(Outcome.single, Outcome.single))
        click("record-runner")
        click("runner-event-doubleSteal")
        click("runner-card-2")
        click("choice-最终位置-2--1")
        click("runner-steal-receiver")
        click("runner-steal-receiver-option-${before.fieldingPositions.getValue(5)}")
        val caught = confirm(before, "save-runner")
        assertEquals(1, caught.outs)
        assertEquals(0, caught.batting.values.sumOf { it.stolenBases })
        assertEquals(1, caught.batting.values.sumOf { it.caughtStealing })
        assertEquals(before.bases[0], caught.bases[1])
        click("record-runner")
        click("runner-event-stolenBase")
        click("add-follow-up")
        val after = confirm(caught, "save-runner")
        assertEquals(1, after.awayRuns)
        assertEquals(1, after.homeErrors)
        assertEquals(1, after.batting.values.sumOf { it.stolenBases })
    }

    @Test fun singleOnThrowKeepsHitValue() {
        val before = open(runner = true)
        click("record-play")
        click("arrival-2")
        click("cause-hit-follow-up")
        click("action-kind-0")
        click("action-kind-0-option-relay")
        click("action-thrower-0")
        click("action-thrower-0-option-9")
        click("action-target-0")
        click("action-target-0-option-3")
        val after = confirm(before, "save-play")
        assertEquals(1, after.batting.getValue(before.batter.id).totalBases)
        assertEquals(before.batter.id, after.bases[1])
        assertEquals(0, after.homeErrors)
    }

    @Test fun sharedRightFieldErrorMovesTwoRunnersOnce() {
        val before = open(setup = hits(Outcome.single, Outcome.double))
        click("record-play")
        click("arrival-2")
        click("cause-hit-follow-up")
        click("action-error-0")
        click("action-error-0-option-9")
        click("choice-follow-0-2-4")
        shot("shared-error")
        val after = confirm(before, "save-play")
        assertEquals(2, after.awayRuns)
        assertEquals(1, after.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(1, after.homeErrors)
        assertEquals(2, after.journal.last().command.followUps.single().legs.size)
    }

    @Test fun missedDoublePlayCreditsThrowerAndOnlyOneOut() {
        val before = open(setup = hits(Outcome.single))
        click("record-play")
        click("arrival-1")
        click("cause-fieldersChoice")
        click("fielding-6")
        click("fielding-4")
        click("fielding-3")
        click("play-next")
        click("batting-call")
        click("batting-call-option-doublePlayDrop")
        val after = confirm(before, "save-play")
        assertEquals(1, after.outs)
        assertEquals(1, after.homeErrors)
        assertEquals(1, after.reportFielding.getValue(before.fieldingPositions.getValue(4)).assists)
        assertEquals(1, after.reportFielding.getValue(before.fieldingPositions.getValue(3)).errors)
    }

    @Test fun flyScoresRunnerFromSecondAndBatterReachesOnError() {
        val before = open(runner = true)
        click("record-play")
        click("arrival-1")
        click("cause-sacrificeFly")
        click("runner-card-2")
        click("choice-最终位置-2-4")
        click("batting-error")
        click("batting-error-option-9")
        val after = confirm(before, "save-play")
        assertEquals(0, after.outs)
        assertEquals(1, after.awayRuns)
        assertEquals(1, after.batting.getValue(before.batter.id).sacrifices)
        assertEquals(0, after.batting.getValue(before.batter.id).atBats)
        assertEquals(1, after.homeErrors)
    }

    @Test fun throwAwardUsesConfirmedReferenceBases() {
        val before = open(runner = true)
        click("record-play")
        click("arrival-1")
        click("cause-single")
        click("batting-call")
        click("batting-call-option-awardAtThrow")
        click("choice-batting-route-9")
        assertFalse(find("save-play").isEnabled)
        click("throw-base-0")
        click("throw-base-0-option-1")
        click("throw-base-2")
        click("throw-base-2-option-3")
        shot("award-at-throw")
        val after = confirm(before, "save-play")
        assertEquals(1, after.awayRuns)
        assertEquals(before.batter.id, after.bases[2])
        assertEquals(listOf(1, -1, 3, -1), after.journal.last().command.playRuling?.battingAtThrow)
        assertEquals(1, after.homeErrors)
    }

    @Test fun interferenceReplacesFlyOutAndRun() {
        val before = open(setup = hits(Outcome.triple))
        click("record-play")
        click("arrival--1")
        click("cause-flyOut")
        click("fielding-8")
        click("play-next")
        click("runner-card-3")
        click("choice-最终位置-3-4")
        click("batting-call")
        click("batting-call-option-interferenceAward")
        val after = confirm(before, "save-play")
        assertEquals(0, after.outs)
        assertEquals(0, after.awayRuns)
        assertEquals(before.batter.id, after.bases[0])
        assertEquals(before.bases[2], after.bases[2])
        assertEquals(1, after.reportFielding.getValue(before.fieldingPositions.getValue(2)).errors)
    }

    @Test fun walkOffClipsDoubleAndConfirmsBeforeEnding() {
        val before = open(innings = 1, setup = listOf(Command("endHalf")) + hits(Outcome.single, Outcome.double))
        click("record-play")
        click("arrival-2")
        click("cause-double")
        val after = confirm(before, "save-play")
        assertEquals(1, after.homeRuns)
        assertEquals(1, after.batting.getValue(before.batter.id).totalBases)
        assertEquals("walkOff", after.pendingDecision)
        assertFalse(after.isFinal)
    }
}
