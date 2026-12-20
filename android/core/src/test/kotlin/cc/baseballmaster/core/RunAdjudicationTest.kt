package cc.baseballmaster.core

import cc.baseballmaster.scoring.live.RunAdjudication
import org.junit.Assert.*
import org.junit.Test

class RunAdjudicationTest {
    private fun start(rules: Rules = Rules()): Game {
        fun team(id: String) = Team(id, id, (1..12).map { Player("$id-$it", "球员$it", "$it") })
        return MatchFactory.create("runs", team("home"), team("away"), rules)
    }

    private fun Game.submit(c: Command) = MatchEngine.apply(this, c)
    private fun Game.hit(vararg outcomes: Outcome) = outcomes.fold(this) { g, o -> g.submit(Command("play", outcome = o)) }
    private fun Game.reopen() = GameJson.decodeFromString<Game>(GameJson.encodeToString(this))

    private fun checkReplay(g: Game) {
        val replay = MatchEngine.redo(MatchEngine.undo(g.reopen()).reopen())
        assertEquals(g.situation(), replay.situation())
        assertEquals(g.batting, replay.batting)
        assertEquals(g.pitching, replay.pitching)
        assertEquals(g.fielding, replay.fielding)
        assertEquals(g.entries, replay.entries)
        assertEquals(g.pendingDecision, replay.pendingDecision)
    }

    private fun Game.tag(scored: Int) = Command(
        "play", outcome = Outcome.single, decisions = listOf(
            Decision(bases[2]!!, 3, 4, scoredBeforeThirdOut = scored >= 1),
            Decision(bases[1]!!, 2, 4, scoredBeforeThirdOut = scored == 2),
            Decision(batter.id, 0, 1),
        ),
        followUps = listOf(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 6), 2)),
        playRuling = PlayRuling(thirdOut = "tag"), timingRunCounts = scored > 0,
    )

    @Test fun c13EachTouchHasItsOwnTimeAndTheNextHalfSurvivesCorrection() {
        for (method in listOf("traditional", "situation")) {
            val before = start(Rules(recordingMethod = method))
                .hit(Outcome.groundOut, Outcome.groundOut, Outcome.single, Outcome.double)
            for (n in 0..2) {
                val game = before.submit(before.tag(n))
                assertFalse(game.isTop)
                assertEquals(n, game.awayRuns)
                assertEquals(n, game.pitching.getValue(before.pitcher.id).earnedRuns)
                assertEquals(n, game.batting.getValue(before.batter.id).runsBattedIn)
                assertEquals(if (n >= 1) 1 else 0, game.batting.getValue(before.bases[2]!!).runs)
                assertEquals(if (n == 2) 1 else 0, game.batting.getValue(before.bases[1]!!).runs)
                assertEquals(3, game.pitching.getValue(before.pitcher.id).outsRecorded)
                assertEquals(1, game.batting.getValue(before.batter.id).totalBases)
                checkReplay(game)
            }
            val next = before.submit(before.tag(1)).submit(Command("pitch", pitch = PitchAction.ball))
            val saved = MatchEngine.correct(next, before.cursor, before.tag(2), "第二位跑者也先触本垒").reopen()
            assertEquals(2, saved.awayRuns)
            assertEquals(1, saved.balls)
            assertEquals(2, saved.pitching.getValue(before.pitcher.id).earnedRuns)
            val reverted = History.commit(saved, History.revertingDraft(saved))
            assertEquals(next.situation(), reverted.situation())
            assertEquals(next.pitching, reverted.pitching)
        }
    }

    @Test fun c13AppealReplacesTheThirdOutAndCancelsTheAppealedRunnerAndFollowingRunners() {
        val g = start().hit(Outcome.flyOut, Outcome.groundOut, Outcome.single, Outcome.double)
        val hit = g.tag(2)
        for ((ruling, runs) in listOf(
            PlayRuling(thirdOut = "appealMiss", appealOrigin = 2, appealBase = 3) to 1,
            PlayRuling(thirdOut = "appealEarly", appealOrigin = 3, appealBase = 3) to 0,
            PlayRuling(thirdOut = "appealForce", appealOrigin = 0, appealBase = 1) to 0,
            PlayRuling(thirdOut = "appealMiss", appealOrigin = 0, appealBase = 1) to 0,
        )) {
            val game = g.submit(hit.copy(playRuling = ruling))
            assertEquals(runs, game.awayRuns)
            assertEquals(runs, game.batting.getValue(g.batter.id).runsBattedIn)
            assertEquals(3, game.pitching.getValue(g.pitcher.id).outsRecorded)
            assertEquals(1, game.fielding.values.sumOf { it.putouts })
            checkReplay(game)
        }
        for (invalid in listOf(
            PlayRuling(thirdOut = "appealForce", appealOrigin = 2, appealBase = 3),
            PlayRuling(thirdOut = "appealMiss", appealOrigin = 3, appealBase = 2),
            PlayRuling(thirdOut = "appealEarly", appealOrigin = 2, appealBase = 3),
            PlayRuling(thirdOut = "beforeFirst"),
            PlayRuling(thirdOut = "force"),
            PlayRuling(thirdOut = "tag", appealOrigin = 0, appealBase = 1),
        )) assertThrows(IllegalArgumentException::class.java) { g.submit(hit.copy(playRuling = invalid)) }
    }

    @Test fun c13ForceAndBeforeFirstCancelEverythingButAnActualTagAfterTheForceIsRemovedDoesNot() {
        val g = start().hit(Outcome.flyOut, Outcome.triple)
            .let { it.submit(Command("play", outcome = Outcome.single, decisions = listOf(
                Decision(it.bases[2]!!, 3, 0), Decision(it.batter.id, 0, 1),
            ))) }
        val result = Command("play", outcome = Outcome.doublePlay, decisions = listOf(
            Decision(g.bases[2]!!, 3, 4), Decision(g.bases[0]!!, 1, -1), Decision(g.batter.id, 0, -1),
        ), timingRunCounts = true)
        for (reason in listOf("force", "beforeFirst", "tag", "appealForce")) {
            val ruling = if (reason == "appealForce") PlayRuling(thirdOut = reason, appealOrigin = 1, appealBase = 2)
                else PlayRuling(thirdOut = reason)
            val game = g.submit(result.copy(playRuling = ruling))
            assertEquals(if (reason == "tag") 1 else 0, game.awayRuns)
            assertEquals(3, game.pitching.getValue(g.pitcher.id).outsRecorded)
            checkReplay(game)
        }
    }

    @Test fun c13ThirdOutOnBatterBeforeFirstCannotBecomeATimePlayByChoosingTag() {
        val g = start().hit(Outcome.flyOut, Outcome.flyOut, Outcome.triple)
        for (outcome in listOf(Outcome.groundOut, Outcome.flyOut, Outcome.lineOut, Outcome.foulFlyOut)) {
            val cmd = Command("play", outcome = outcome, decisions = listOf(
                Decision(g.bases[2]!!, 3, 4, scoredBeforeThirdOut = true), Decision(g.batter.id, 0, -1),
            ), playRuling = PlayRuling(thirdOut = "tag"), timingRunCounts = true)
            assertFalse(MatchEngine.needsTiming(g, cmd))
            val game = g.submit(cmd)
            assertEquals(0, game.awayRuns)
            assertEquals(0, game.batting.getValue(g.batter.id).runsBattedIn)
            assertEquals(0, game.pitching.getValue(g.pitcher.id).runs)
            assertFalse(game.isTop)
            assertEquals(false, game.entries.last().decisions.first().scoredBeforeThirdOut)
            checkReplay(game)
        }
    }

    @Test fun c13AndC14WinningTouchBeforeTagKeepsWalkOffDecisionAfterThirdOut() {
        val before = lastHalf().hit(Outcome.flyOut, Outcome.flyOut)
        val tag = before.tag(1)
        assertTrue(MatchEngine.needsTiming(before, tag))
        val game = before.submit(tag)
        assertEquals(1, game.homeRuns)
        assertEquals(1, game.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(3, game.outs)
        assertTrue(game.halfEndedAwaitingDecision)
        assertEquals("walkOff", game.pendingDecision)
        assertEquals(1, game.entries.last().playRuling?.walkOffBases)
        checkReplay(game)
        val ended = game.submit(Command("decision", flag = true))
        assertTrue(ended.isFinal)
        assertEquals("walkOff", ended.endReason)
        val reopened = ended.submit(Command("reopen"))
        val continued = game.submit(Command("decision", flag = false))
        for (next in listOf(reopened, continued)) {
            assertFalse(next.isFinal)
            assertNull(next.pendingDecision)
            assertFalse(next.halfEndedAwaitingDecision)
            assertTrue(next.isTop)
            assertEquals(2, next.inning)
            assertEquals(0, next.outs)
            assertEquals(1, next.homeRuns)
            checkReplay(next)
        }
        assertEquals("regulationHalf", before.submit(before.tag(0)).pendingDecision)
        val legacy = MatchEngine.apply(before, tag.copy(playRuling = null,
            decisions = tag.decisions!!.map { it.copy(scoredBeforeThirdOut = null) }), preserveVersion = true)
        assertNull(legacy.entries.last().playRuling)
        assertEquals("regulationHalf", legacy.pendingDecision)
        checkReplay(legacy)
    }

    private fun lastHalf(behind: Boolean = false): Game {
        val top = start(Rules(innings = 1))
        return (if (behind) top.hit(Outcome.homeRun) else top).submit(Command("endHalf"))
            .hit(Outcome.single, Outcome.double)
    }

    @Test fun c14OnlyWinningRunCountsAndHitIsLimitedByRunnerAndBatterDistances() {
        for (behind in listOf(false, true)) {
            val g = lastHalf(behind)
            val count = if (behind) 2 else 1
            val result = g.hit(Outcome.triple)
            assertEquals(count, result.homeRuns)
            assertEquals(count, result.batting.getValue(g.batter.id).totalBases)
            assertEquals(count, result.batting.getValue(g.batter.id).runsBattedIn)
            assertEquals(count, result.pitching.getValue(g.pitcher.id).earnedRuns)
            assertEquals(count, result.journal.last().command.playRuling?.walkOffBases)
            assertEquals("walkOff", result.pendingDecision)
            assertFalse(result.isFinal)
            checkReplay(result)
            val finish = result.submit(Command("decision", flag = true))
            assertTrue(finish.isFinal)
            assertEquals("walkOff", finish.endReason)
            val first = MatchEngine.suggested(g, Outcome.triple).map { if (it.origin == 0) it.copy(destination = 1) else it }
            val short = g.submit(Command("play", outcome = Outcome.triple, decisions = first))
            assertEquals(1, short.batting.getValue(g.batter.id).totalBases)
            assertEquals(count, short.homeRuns)
        }
    }

    @Test fun c14RevertingACorrectionRestoresTheLegacyWalkOffWithoutRepricingIt() {
        val old = MatchEngine.apply(lastHalf(), Command("play", outcome = Outcome.double), preserveVersion = true)
        val revised = MatchEngine.correct(old, old.cursor - 1, Command("play", outcome = Outcome.triple), "核定安打垒数")
        assertEquals(1, revised.homeRuns)
        assertEquals(1, revised.journal.last().command.playRuling?.walkOffBases)
        val restored = History.commit(revised, History.revertingDraft(revised)).reopen()
        assertEquals(2, restored.homeRuns)
        assertEquals(old.journal.last().command, restored.journal.last().command)
        assertEquals(old.entries, restored.entries)
        assertEquals(old.batting, restored.batting)
        assertEquals(old.pitching, restored.pitching)
        assertEquals(old.pendingDecision, restored.pendingDecision)
    }

    @Test fun insideTheParkWinningBatterCanScoreAfterAnotherRunnerIsTaggedOut() {
        val game = lastHalf(behind = true)
        val moves = listOf(
            Decision(game.bases[2]!!, 3, 4),
            Decision(game.bases[1]!!, 2, -1, cause = "tag", route = listOf(9, 2)),
            Decision(game.batter.id, 0, 4),
        )
        val inside = Command("play", outcome = Outcome.homeRun, decisions = moves,
            playRuling = PlayRuling(walkOffBases = 1))
        val result = requireNotNull(RunAdjudication.resolve(game, inside, moves))
        assertEquals(listOf(game.bases[2], game.batter.id), result.scorers)
        assertEquals(4, result.walkOffBases)
        assertEquals(Outcome.homeRun, result.outcome)
        assertEquals(-1, result.decisions.single { it.origin == 2 }.destination)
        val saved = game.submit(inside)
        assertEquals(2, saved.homeRuns)
        assertEquals(1, saved.outs)
        assertEquals(4, saved.batting.getValue(game.batter.id).totalBases)
        assertEquals("walkOff", saved.pendingDecision)
        checkReplay(saved)
        val overFence = inside.copy(playRuling = PlayRuling(walkOffBases = 4))
        assertThrows(IllegalArgumentException::class.java) {
            RunAdjudication.resolve(game, overFence, moves)
        }
    }

    @Test fun c14HomeRunExceptionDismissalAndLegacyReplay() {
        val g = lastHalf()
        val homer = g.hit(Outcome.homeRun)
        assertEquals(3, homer.homeRuns)
        assertEquals(3, homer.batting.getValue(g.batter.id).runsBattedIn)
        assertEquals(4, homer.batting.getValue(g.batter.id).totalBases)
        assertEquals(4, homer.entries.last().playRuling?.walkOffBases)
        assertEquals("walkOff", homer.pendingDecision)
        checkReplay(homer)
        val inside = g.submit(Command("play", outcome = Outcome.homeRun, playRuling = PlayRuling(walkOffBases = 1)))
        assertEquals(1, inside.homeRuns)
        assertEquals(1, inside.batting.getValue(g.batter.id).totalBases)
        val prior = MatchEngine.apply(g, Command("play", outcome = Outcome.double), preserveVersion = true)
        assertNull(prior.entries.last().playRuling)
        assertEquals(2, prior.homeRuns)
        checkReplay(prior)
        val continued = g.copy(dismissedWalkOffHalf = g.halfKey).hit(Outcome.double)
        assertNull(continued.pendingDecision)
        assertEquals(2, continued.homeRuns)
        assertThrows(IllegalArgumentException::class.java) {
            start().submit(Command("play", outcome = Outcome.single, playRuling = PlayRuling(walkOffBases = 1)))
        }
    }
}
