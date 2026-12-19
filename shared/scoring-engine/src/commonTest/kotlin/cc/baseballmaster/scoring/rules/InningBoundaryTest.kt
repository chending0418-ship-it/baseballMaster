package cc.baseballmaster.scoring.rules

import kotlin.test.*

/** D06 branches absent from the frozen snapshots. Simulated clocks never read device time. */
class InningBoundaryTest {
    private fun start(rules: Rules): Game {
        fun team(side: String) = Team(side, side, (1..12).map { Player("$side-$it", "球员$it", "$it") })
        return starterGame("boundaries", team("home"), team("away"), rules)
    }

    private fun Game.step(command: Command) = playCommand(this, command)
    private fun Game.hit(outcome: Outcome) = step(Command("play", outcome = outcome))
    private fun Game.decide(end: Boolean) = step(Command("decision", flag = end))

    private fun Game.reject(command: Command) {
        val original = GameJson.encodeToString(this)
        assertFailsWith<IllegalArgumentException>(command.kind) { step(command) }
        assertEquals(original, GameJson.encodeToString(this), "Rejected ${command.kind} mutated its input")
    }

    private fun Game.checkReplay() {
        val loaded = GameJson.decodeFromString<Game>(GameJson.encodeToString(this))
        assertEquals(this, loaded)
        val replay = MatchEngine.redo(MatchEngine.undo(loaded))
        assertEquals(situation(), replay.situation())
        assertEquals(isFinal, replay.isFinal)
        assertEquals(endReason, replay.endReason)
        assertEquals(pendingDecision, replay.pendingDecision)
        assertEquals(entries, replay.entries)
        assertEquals(batting, replay.batting)
        assertEquals(pitching, replay.pitching)
        assertEquals(automaticRunnerIDs, replay.automaticRunnerIDs)
        assertEquals(tiebreakPlacementKeys, replay.tiebreakPlacementKeys)
    }

    @Test
    fun capRequiresDecisionThenResetsOnChangeOfSides() = ruleCase("D06", "run-cap") {
        val before = start(Rules(halfRunLimit = 2)).hit(Outcome.single).hit(Outcome.single)
        val capped = before.hit(Outcome.homeRun)
        assertEquals(2, capped.awayRuns)
        assertEquals(2, capped.batting.values.sumOf { it.runs })
        assertEquals(2, capped.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(2, capped.pitching.getValue(before.pitcher.id).runs)
        assertEquals(0, capped.remainingRuns)
        assertEquals("runLimit", capped.pendingDecision)
        capped.reject(Command("pitch", pitch = PitchAction.ball))
        capped.reject(Command("endHalf"))
        capped.checkReplay()
        val next = capped.decide(true)
        assertFalse(next.isTop)
        assertFalse(next.isFinal)
        assertNull(next.pendingDecision)
        assertEquals(2, next.remainingRuns)
        assertEquals(0, next.outs)
        assertTrue(next.bases.all { it == null })
        assertEquals(1, next.hit(Outcome.homeRun).homeRuns)
        next.checkReplay()
        val continued = capped.decide(false).hit(Outcome.homeRun)
        assertTrue(continued.isTop)
        assertNull(continued.pendingDecision)
        assertEquals(2, continued.awayRuns)
        assertEquals(2, continued.batting.values.sumOf { it.runsBattedIn })
        assertEquals(4, continued.awayHits)
    }

    @Test
    fun winningRunAtCapTakesPrecedenceButTieDoesNot() = ruleCase("D06", "cap-walkoff") {
        val first = start(Rules(innings = 1, halfRunLimit = 1))
        val winner = first.step(Command("endHalf")).hit(Outcome.homeRun)
        assertEquals(1, winner.homeRuns)
        assertEquals(0, winner.remainingRuns)
        assertEquals("walkOff", winner.pendingDecision)
        assertFalse(winner.isFinal)
        winner.reject(Command("play", outcome = Outcome.single))
        val final = winner.decide(true)
        assertEquals("walkOff", final.endReason)
        assertNull(final.pendingDecision)
        assertTrue(final.isFinal)
        final.checkReplay()
        val tie = first.hit(Outcome.homeRun).decide(true).hit(Outcome.homeRun)
        assertEquals(1, tie.homeRuns)
        assertEquals(1, tie.awayRuns)
        assertEquals("runLimit", tie.pendingDecision)
        val pending = tie.decide(true)
        assertEquals("regulationHalf", pending.pendingDecision)
        assertTrue(pending.halfEndedAwaitingDecision)
        pending.reject(Command("pitch", pitch = PitchAction.calledStrike))
        assertEquals("regulation", pending.decide(true).endReason)
        assertEquals(2, pending.decide(false).inning)
    }

    private fun extension(): Game {
        val first = start(Rules(innings = 1))
        first.reject(Command("extraInning"))
        first.reject(Command("enableTB"))
        val tied = first.step(Command("endHalf")).step(Command("endHalf"))
        assertEquals("regulationHalf", tied.pendingDecision)
        return tied.decide(false)
    }

    @Test
    fun ordinaryExtraInningDoesNotPlaceRunners() = ruleCase("D06", "extra") {
        val game = extension()
        assertTrue(game.isTop)
        assertEquals(2, game.inning)
        assertTrue(game.canConfirmExtraInning(game.updatedAt))
        val extra = game.step(Command("extraInning", flag = false))
        assertTrue(extra.extraInningConfirmed)
        assertFalse(extra.requiresTiebreakPlacement)
        assertNull(extra.tiebreakStartInning)
        assertTrue(extra.automaticRunnerIDs.isEmpty())
        assertTrue(extra.bases.all { it == null })
        assertEquals("EX", extra.entries.last().notation)
        extra.reject(Command("extraInning", flag = true))
        extra.reject(Command("skipTB"))
        extra.checkReplay()
        val run = extra.hit(Outcome.homeRun)
        assertEquals(listOf(0, 1), run.awayRunsByInning)
        assertEquals(1, run.pitching.getValue(extra.pitcher.id).earnedRuns)
    }

    @Test
    fun placementIsScopedToEligibleRunnersAndTheCurrentHalf() = ruleCase("D06", "placement") {
        val game = extension()
        game.reject(Command("extraInning", flag = true, runnerBases = listOf(4)))
        val extra = game.step(Command("extraInning", flag = true, runnerBases = listOf(2, 1)))
        assertEquals(listOf(1, 2), extra.tiebreakRunnerBases)
        assertTrue(extra.requiresTiebreakPlacement)
        val (first, second) = extra.eligibleTiebreakRunners.take(2)
        fun place(id: String, base: Int) = Command("placeTB", playerID = id, position = base)
        extra.reject(place(extra.batter.id, 1))
        extra.reject(place(extra.home.players.first().id, 1))
        extra.reject(place(first.id, 3))
        val one = extra.step(place(first.id, 1))
        one.reject(place(first.id, 2))
        one.reject(place(second.id, 1))
        val both = one.step(place(second.id, 2))
        assertFalse(both.requiresTiebreakPlacement)
        assertEquals(listOf(first.id, second.id, null), both.bases)
        assertEquals(setOf(first.id, second.id), both.automaticRunnerIDs)
        assertEquals(0, both.totalPitches)
        both.reject(Command("skipTB"))
        both.checkReplay()
        val scored = both.hit(Outcome.homeRun)
        assertEquals(3, scored.awayRuns)
        assertEquals(1, scored.pitching.getValue(both.pitcher.id).earnedRuns)
        val bottom = scored.step(Command("endHalf"))
        assertTrue(bottom.requiresTiebreakPlacement)
        assertTrue(bottom.automaticRunnerIDs.isEmpty())
        val skipped = bottom.step(Command("skipTB"))
        assertFalse(skipped.requiresTiebreakPlacement)
        assertTrue(skipped.entries.last().needsReview)
        skipped.checkReplay()
    }

    @Test
    fun timedSlowPitchUsesActiveTimeAndExplicitFinish() = ruleCase("D06", "clock") {
        val game = start(Rules(mode = GameMode.slowPitch, timeLimitMinutes = 1))
        assertEquals(10, game.fieldingPositions.size)
        assertEquals(1, game.balls)
        assertEquals(1, game.strikes)
        assertNull(game.rules.regulationInnings)
        fun Game.at(ms: Long, command: Command) =
            MatchEngine.apply(this, command.copy(at = GAME_START + ms), "clock-$ms")
        val started = game.at(1_000, Command("clock", text = "start"))
        val paused = started.at(21_000, Command("suspend"))
        assertEquals(40_000L, paused.remainingTime(GAME_START + 60_000))
        val resumed = paused.at(61_000, Command("clock", text = "resume"))
        assertEquals(1L, resumed.remainingTime(GAME_START + 100_999))
        assertFailsWith<IllegalArgumentException> { resumed.at(100_999, Command("extraInning")) }
        assertEquals(0L, resumed.remainingTime(GAME_START + 101_000))
        val extra = resumed.at(101_000, Command("extraInning"))
        assertTrue(extra.extraInningConfirmed)
        assertFalse(extra.isFinal)
        val final = resumed.at(101_000, Command("finish", text = "timeLimit"))
        assertTrue(final.isFinal)
        assertEquals("timeLimit", final.endReason)
        assertEquals(60_000L, final.clockElapsedMs)
        assertNull(final.clockRunningSince)
        assertEquals(0, final.totalPitches)
        final.checkReplay()
    }

    @Test
    fun manualFinishCanReopenMidCountWithoutLosingARunner() = ruleCase("D06", "reopen") {
        val live = start(Rules()).hit(Outcome.single).step(Command("pitch", pitch = PitchAction.ball))
        assertEquals(9, live.fieldingPositions.size)
        live.reject(Command("finish", text = "unknown"))
        live.reject(Command("reopen"))
        val final = live.step(Command("finish", text = "weather"))
        assertTrue(final.isFinal)
        assertEquals("weather", final.endReason)
        assertEquals(final.updatedAt, final.endedAt)
        assertNull(final.clockRunningSince)
        final.reject(Command("finish"))
        final.reject(Command("pitch", pitch = PitchAction.ball))
        val back = final.step(Command("reopen"))
        assertFalse(back.isFinal)
        assertNull(back.endReason)
        assertNull(back.endedAt)
        assertNull(back.clockRunningSince)
        assertEquals(live.situation(), back.situation())
        assertEquals(live.totalPitches, back.totalPitches)
        back.checkReplay()
        val next = back.step(Command("pitch", pitch = PitchAction.calledStrike))
        assertEquals(1, next.balls)
        assertEquals(1, next.strikes)
        assertEquals(live.bases, next.bases)
        assertEquals(live.totalPitches + 1, next.totalPitches)
    }
}
