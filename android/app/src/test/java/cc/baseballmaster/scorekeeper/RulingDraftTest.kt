package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import org.junit.Assert.*
import org.junit.Test

/** Exercise the same draft builders used by Compose, including edits before the one commit. */
class RulingDraftTest {
    private fun seed(vararg hits: Outcome): Game {
        fun team(side: String) = Team(side, side, (1..9).map { Player("$side$it", "$side$it", "$it", position = it) })
        val game = MatchFactory.create("test", team("主"), team("客"), Rules())
        return hits.fold(game) { current, hit -> MatchEngine.apply(current, Command("play", outcome = hit)) }
    }

    private fun Game.play(hit: Outcome, route: List<Int> = emptyList()) = Command("play", outcome = hit,
        decisions = MatchEngine.suggested(this, hit), fielding = route.takeIf { it.isNotEmpty() }?.let { Fielding(it) })

    @Test fun walkStoresOnlyExtraBasesAndCanReturnToPlainWalk() {
        val loaded = seed(Outcome.single, Outcome.single, Outcome.single)
        val before = (1..3).fold(loaded) { current, _ -> MatchEngine.apply(current, Command("pitch", pitch = PitchAction.ball)) }
        val forced = MatchEngine.forced(before)
        val moves = forced.map { if (it.origin == 2) it.copy(destination = 4) else it }
        val command = fourthBallCommand(Command("pitch"), forced, moves, "fourthBallPB")
        val after = MatchEngine.apply(before, command)
        assertEquals(listOf(2, 4), command.playRuling?.pitchAdvances)
        assertNull(command.decisions)
        assertEquals(2, after.awayRuns)
        assertEquals(1, after.batting.getValue(before.batter.id).runsBattedIn)
        val cancelled = fourthBallCommand(command, forced, forced, "fourthBallPB")
        assertNull(cancelled.playRuling)
        assertEquals(1, MatchEngine.apply(before, cancelled).awayRuns)
    }

    @Test fun thirdStrikeEligibilityAndRouteFollowTheChangedDecision() {
        val blocked = seed(Outcome.single)
        val automatic = blocked.thirdStrikeCommand(null, "thirdStrikeAutomatic")
        assertEquals(-1, automatic.decisions.orEmpty().single { it.origin == 0 }.destination)
        assertEquals(1, MatchEngine.apply(blocked, automatic).outs)
        val live = seed(Outcome.double)
        val out = live.thirdStrikeCommand(null, "thirdStrikeOut")
        val caught = live.thirdStrikeCommand(out, "thirdStrikeCatchError")
        val thrown = live.thirdStrikeCommand(caught, "thirdStrikeThrowError")
        assertEquals(3, caught.playRuling?.pitchErrorPosition)
        assertEquals(2, thrown.playRuling?.pitchErrorPosition)
        val ordinary = live.thirdStrikeCommand(thrown, "thirdStrikeWP")
        assertNull(ordinary.playRuling?.pitchRoute)
        assertNull(ordinary.playRuling?.pitchErrorPosition)
        assertEquals(1, MatchEngine.apply(live, ordinary).pitching.getValue(live.pitcher.id).wildPitches)
    }

    @Test fun rundownAndIndifferenceDoNotInventPitchesStealsOrErrors() {
        val before = seed(Outcome.single)
        val runner = requireNotNull(before.bases[0])
        val idle = before.runnerCall("defensiveIndifference")
        assertFalse(idle.canRecordRunnerPitch)
        val after = MatchEngine.apply(before, idle)
        assertEquals(runner, after.bases[1])
        assertEquals(0, after.batting.getValue(runner).stolenBases)
        for (call in listOf("rundownBack", "rundownForward", "rundownEscape", "rundownError", "looseBallOut")) {
            val draft = before.runnerCall(call)
            val route = if (call == "looseBallOut") listOf(2, 6) else listOf(1, 3, 6, 3)
            val command = draft.copy(playRuling = requireNotNull(draft.playRuling).copy(pitchRoute = route,
                pitchErrorPosition = 3.takeIf { call == "rundownError" }))
            assertEquals(call == "looseBallOut", command.canRecordRunnerPitch)
            val result = MatchEngine.apply(before, command)
            assertEquals(before.totalPitches, result.totalPitches)
            assertEquals(if (call == "rundownForward") 1 else 0, result.batting.getValue(runner).caughtStealing)
            assertEquals(if (call == "rundownError") 1 else 0, result.homeErrors)
        }
    }

    @Test fun fieldersChoiceResolvesOneActualOutAndErrorOnlyOnDrop() {
        val before = seed(Outcome.single, Outcome.single)
        val observed = before.play(Outcome.fieldersChoice, listOf(6, 4, 3))
        val drop = observed.withBattingCall("doublePlayDrop")
        val wide = drop.withBattingCall("doublePlayWide")
        val after = MatchEngine.apply(before, drop)
        assertEquals(1, after.outs)
        assertEquals(1, after.homeErrors)
        assertEquals(3, drop.playRuling?.battingError)
        assertNull(wide.playRuling?.battingError)
        assertEquals(0, MatchEngine.apply(before, wide).homeErrors)
    }

    @Test fun sacrificeAndDeadBallUseIndependentRuling() {
        val before = seed(Outcome.double)
        assertNull(productOutcomeUnavailable(before, Outcome.sacrificeFly))
        val fly = before.play(Outcome.sacrificeFly, listOf(9))
        val safe = fly.withBattingCall("sacrificeError")
        val confirmed = safe.copy(playRuling = requireNotNull(safe.playRuling).copy(battingError = 9),
            decisions = safe.decisions.orEmpty().map { if (it.origin == 2) it.copy(destination = 4) else it })
        val after = MatchEngine.apply(before, confirmed)
        assertEquals(1, after.batting.getValue(before.batter.id).sacrifices)
        assertEquals(0, after.outs)
        assertEquals(1, after.awayRuns)
        assertEquals(-1, confirmed.withBattingCall(null).decisions.orEmpty().single { it.origin == 0 }.destination)
        val observed = before.play(Outcome.single, listOf(6))
        val pending = observed.withBattingCall("awardAtThrow")
        assertEquals(observed.decisions, pending.decisions)
        assertThrows(IllegalArgumentException::class.java) { MatchEngine.apply(before, pending) }
        val award = pending.copy(playRuling = requireNotNull(pending.playRuling).copy(battingAtThrow = listOf(1, -1, 3, -1)))
        assertEquals(before.batter.id, MatchEngine.apply(before, award).bases[2])
        val first = award.withBattingCall("awardAtPitch")
        assertNull(first.playRuling?.battingAtThrow)
        assertEquals(before.batter.id, MatchEngine.apply(before, first).bases[1])
        val penalty = fly.withBattingCall("interferenceAward")
        val result = MatchEngine.apply(before, penalty)
        assertEquals(before.batter.id, result.bases[0])
        assertEquals(before.bases[1], result.bases[1])
        assertEquals(0, result.outs)
    }

    @Test fun removeOneErrorWithoutDeletingTheLaterIndependentAction() {
        val game = seed()
        val error = PlayAction(ActionKind.fieldingError, listOf(AdvanceLeg(0, 1, 2)), errorPosition = 9)
        val throwError = PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(0, 2, 3)), listOf(9), 2, 9)
        val first = game.play(Outcome.single).copy(followUps = listOf(error, throwError))
        val revised = first.removingAction(game, 0)
        assertEquals(AdvanceLeg(0, 1, 3), revised.followUps.single().legs.single())
        assertEquals(1, MatchEngine.apply(game, revised).homeErrors)
        assertEquals(2, MatchEngine.apply(game, first).homeErrors)
    }

    @Test fun timingUsesOriginalBasesEvenIfCardsArePresentedInReverseOrder() {
        val before = seed(Outcome.groundOut, Outcome.groundOut, Outcome.single, Outcome.double)
        val initial = before.play(Outcome.single)
        val moves = initial.decisions.orEmpty().sortedBy { it.origin }.map { if (it.origin > 0) it.copy(destination = 4) else it }
        val tagged = initial.copy(decisions = moves, playRuling = PlayRuling(thirdOut = "tag"),
            followUps = listOf(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 4), 2)))
        val timed = tagged.withTimingCount(1)
        val result = MatchEngine.apply(before, timed)
        assertEquals(1, result.awayRuns)
        assertEquals(1, result.batting.getValue(requireNotNull(before.bases[2])).runs)
        assertEquals(0, result.batting.getValue(requireNotNull(before.bases[1])).runs)
        val changed = timed.copy(followUps = emptyList()).afterDestinationEdit(timed)
        assertNull(changed.playRuling)
        assertNull(changed.timingRunCounts)
        assertTrue(changed.decisions.orEmpty().all { it.scoredBeforeThirdOut == null })
        assertEquals(2, MatchEngine.apply(before, changed).awayRuns)
    }
}
