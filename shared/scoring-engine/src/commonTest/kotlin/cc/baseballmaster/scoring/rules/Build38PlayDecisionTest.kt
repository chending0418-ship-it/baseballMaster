package cc.baseballmaster.scoring.rules

import kotlin.test.*

/** In-memory rule assertions adapted from the Android core tests. */
class Build38PlayDecisionTest {
    private fun start(mode: GameMode = GameMode.standard): Game {
        fun team(id: String) = Team(id, id, (1..12).map { Player("$id-$it", "$id$it", "$it") })
        return starterGame("series", team("home"), team("away"), Rules(mode = mode))
    }

    private fun Game.submit(c: Command) = playCommand(this, c)
    private fun Game.hit(vararg outcomes: Outcome) = outcomes.fold(this) { g, o ->
        g.submit(Command("play", outcome = o))
    }
    private fun Game.pitches(n: Int, action: PitchAction) = (1..n).fold(this) { g, _ ->
        g.submit(Command("pitch", pitch = action))
    }
    private fun Game.mound() = pitching.getValue(pitcher.id)
    private fun Game.defense(position: Int) = reportFielding[fieldingPositions.getValue(position)] ?: FieldingLine()
    private fun Game.checked(command: Command): Game {
        val saved = submit(command)
        assertEquals(cursor + 1, saved.cursor)
        val event = saved.entries.last()
        assertEquals(saved.journal.last().command.playRuling, event.playRuling)
        assertEquals(1, event.earnedRunVersion)
        val loaded = GameJson.decodeFromString<Game>(GameJson.encodeToString(saved))
        val undo = MatchEngine.undo(loaded)
        assertEquals(situation(), undo.situation())
        assertEquals(batting, undo.batting)
        val redo = MatchEngine.redo(undo)
        assertEquals(saved.entries, redo.entries)
        assertEquals(saved.situation(), redo.situation())
        assertEquals(saved.batting, redo.batting)
        assertEquals(saved.pitching, redo.pitching)
        assertEquals(saved.reportFielding, redo.reportFielding)
        return redo
    }

    @Test
    fun c01LooseBallOutRetainsPitchAndRouteWithoutWildPitchOrCaughtStealing() = ruleCase("C01", "loose-out") {
        val g = start().hit(Outcome.double)
        val cmd = Command("runner", pitch = PitchAction.ball, includesPitch = true, runnerKind = "tagOut",
            decisions = listOf(Decision(g.bases[1]!!, 2, -1)),
            playRuling = PlayRuling(pitchCase = "looseBallOut", pitchOrigin = 2, pitchRoute = listOf(2, 5)))
        for (kind in listOf("wildPitch", "passedBall")) {
            assertFailsWith<IllegalArgumentException> {
                g.submit(cmd.copy(runnerKind = kind, playRuling = null))
            }
        }
        val result = g.checked(cmd)
        assertEquals(g.totalPitches + 1, result.totalPitches)
        assertEquals(1, result.balls)
        assertEquals(1, result.outs)
        assertEquals(1, result.defense(2).assists)
        assertEquals(1, result.defense(5).putouts)
        assertNull(result.defense(2).passedBalls)
        assertNull(result.defense(2).catcherCaughtStealing)
        assertEquals(0, result.batting.values.sumOf { it.caughtStealing + it.stolenBases })
        assertEquals(0, result.mound().wildPitches)
        assertEquals(0, result.homeErrors)
        assertFailsWith<IllegalArgumentException> {
            g.submit(cmd.copy(decisions = listOf(Decision(g.bases[1]!!, 2, 3))))
        }
    }

    @Test
    fun c02OnlyForcedRunnerGetsWalkRbiAndPassedBallStaysDistinctFromWildPitch() = ruleCase("C02", "forced-walk") {
        val g = start().hit(Outcome.single, Outcome.single, Outcome.single).pitches(3, PitchAction.ball)
        val batter = g.batter.id
        val ball = Command("pitch", pitch = PitchAction.ball)
        val plain = g.checked(ball)
        assertEquals(1, plain.awayRuns)
        assertEquals(1, plain.batting.getValue(batter).runsBattedIn)
        assertEquals(0, plain.mound().wildPitches)
        val noExtra = g.checked(ball.copy(playRuling = PlayRuling(pitchCase = "fourthBallWP")))
        assertEquals(plain.situation(), noExtra.situation())
        assertEquals(plain.pitching, noExtra.pitching)
        assertNull(noExtra.journal.last().command.playRuling)
        for (wild in listOf(false, true)) {
            val case = if (wild) "fourthBallWP" else "fourthBallPB"
            val rule = PlayRuling(pitchCase = case, pitchAdvances = listOf(2, 4))
            val result = g.checked(ball.copy(playRuling = rule))
            assertEquals(2, result.awayRuns)
            assertEquals(listOf(batter, g.bases[0], null), result.bases)
            assertEquals(1, result.batting.getValue(batter).runsBattedIn)
            assertEquals(1, result.batting.getValue(batter).walks)
            assertEquals(1, result.batting.getValue(batter).plateAppearances)
            assertEquals(0, result.batting.getValue(batter).atBats)
            assertEquals(1, result.mound().walks)
            assertEquals(7, result.mound().pitches)
            assertEquals(3, result.mound().hits)
            assertEquals(g.totalPitches + 1, result.totalPitches)
            assertEquals(0, result.balls)
            assertEquals(if (wild) 1 else 0, result.mound().wildPitches)
            assertEquals(if (wild) 2 else 1, result.mound().earnedRuns)
            assertEquals(if (wild) 0 else 1, result.defense(2).passedBalls ?: 0)
            assertEquals(if (wild) "BB WP" else "BB PB", result.entries.last().notation)
            for (bad in listOf(listOf(2, 3), listOf(0, 2), listOf(2, 4, 2, 4), listOf(3, 4))) {
                assertFailsWith<IllegalArgumentException> {
                    g.submit(ball.copy(playRuling = rule.copy(pitchAdvances = bad)))
                }
            }
        }
    }

    private fun Game.strike(choice: String, batter: Int, route: List<Int>? = null, error: Int? = null,
                            advance: Boolean = false) = Command("droppedThirdStrike",
        decisions = bases.mapIndexedNotNull { i, pid -> pid?.let { Decision(it, i + 1, if (advance) i + 2 else 0) } } +
            Decision(this.batter.id, 0, batter),
        playRuling = PlayRuling(pitchCase = choice, pitchRoute = route, pitchErrorPosition = error))

    @Test
    fun c03StrikeoutRetainedWithWildPitchPassedBallOrSubsequentError() = ruleCase("C03", "missed-strike") {
        val g = start().pitches(2, PitchAction.calledStrike)
        for (command in listOf(
            g.strike("thirdStrikeWP", 1),
            g.strike("thirdStrikePB", 1),
            g.strike("thirdStrikeThrowError", 1, listOf(2), 2),
            g.strike("thirdStrikeCatchError", 1, listOf(2, 3), 3),
        )) {
            val result = g.checked(command)
            val line = result.batting.getValue(g.batter.id)
            assertEquals(1, line.strikeouts)
            assertEquals(1, line.plateAppearances)
            assertEquals(1, line.atBats)
            assertEquals(1, result.mound().strikeouts)
            assertEquals(3, result.mound().pitches)
            assertEquals(3, result.mound().strikes)
            assertEquals(0, result.outs)
            assertEquals(g.batter.id, result.bases.first())
            val rule = command.playRuling!!
            assertEquals(if (rule.pitchCase == "thirdStrikeWP") 1 else 0, result.mound().wildPitches)
            assertEquals(if (rule.pitchCase == "thirdStrikePB") 1 else 0, result.defense(2).passedBalls ?: 0)
            assertEquals(if (rule.pitchErrorPosition == null) 0 else 1, result.homeErrors)
            assertEquals(if (rule.pitchErrorPosition == 3) 1 else 0, result.defense(2).assists)
            rule.pitchErrorPosition?.let { assertEquals(1, result.defense(it).errors) }
        }
    }

    @Test
    fun c03EligibilityAutomaticOutAndTwoOutForce() = ruleCase("C03", "eligibility") {
        val occupied = start().hit(Outcome.single).pitches(2, PitchAction.swingingStrike)
        assertFailsWith<IllegalArgumentException> {
            occupied.submit(occupied.strike("thirdStrikeWP", 1, advance = true))
        }
        val direct = occupied.checked(occupied.strike("thirdStrikeAutomatic", -1))
        assertEquals(1, direct.outs)
        assertEquals(1, direct.defense(2).putouts)
        assertEquals(occupied.bases, direct.bases)
        val passed = occupied.checked(occupied.strike("thirdStrikePB", -1, advance = true))
        assertEquals(1, passed.defense(2).passedBalls)
        assertEquals(1, passed.defense(2).putouts)
        assertEquals(occupied.bases[0], passed.bases[1])
        val two = start().hit(Outcome.groundOut, Outcome.flyOut, Outcome.single)
        val safe = two.checked(two.strike("thirdStrikeWP", 1, advance = true))
        assertEquals(two.batter.id, safe.bases[0])
        assertEquals(2, safe.outs)
        for (outs in listOf(0, 2)) {
            val g = (1..outs).fold(start()) { s, _ -> s.hit(Outcome.groundOut) }.hit(Outcome.triple)
            val out = g.checked(g.strike("thirdStrikeOut", -1, listOf(2, 3), advance = true))
            assertEquals(if (outs == 2) 0 else 1, out.awayRuns)
            assertEquals(1, out.fielding.getValue(g.fieldingPositions.getValue(2)).assists)
            assertEquals(1, out.fielding.getValue(g.fieldingPositions.getValue(3)).putouts)
            assertEquals(0, out.pitching.getValue(g.pitcher.id).wildPitches)
            assertTrue(out.entries.last().text.contains("野手选择"))
        }
    }

    @Test
    fun c04CatcherThrowOnTimeButReceiverDropsTheBall() = ruleCase("C04", "dropped-steal") {
        val g = start().hit(Outcome.single)
        val runner = g.bases.first()!!
        val defense = RunnerDefenseCredit.CaughtStealing(g.fieldingPositions.getValue(2), g.fieldingPositions.getValue(6), 2)
        val safe = g.checked(Command("runner", runnerKind = "caughtStealing",
            decisions = listOf(Decision(runner, 1, 2, runnerDefense = defense))))
        assertEquals(1, safe.batting.getValue(runner).caughtStealing)
        val title = safe.entries.last().text
        assertTrue("CS" in title && "接球失误" in title && "安全" in title, title)
        assertFalse("出局" in title, title)
        assertEquals(0, safe.batting.getValue(runner).stolenBases)
        assertEquals(0, safe.outs)
        assertEquals(1, safe.defense(2).assists)
        assertEquals(1, safe.defense(6).errors)
        assertEquals(0, safe.defense(6).putouts)
        assertEquals(1, safe.homeErrors)
        val steal = g.checked(Command("runner", runnerKind = "stolenBase", pitch = PitchAction.ball,
            includesPitch = true, decisions = listOf(Decision(runner, 1, 2))))
        assertEquals(1, steal.balls)
        assertEquals(1, steal.batting.getValue(runner).stolenBases)
        assertEquals(0, steal.homeErrors)
        assertEquals(0, steal.mound().wildPitches)
        assertEquals(0, steal.defense(2).passedBalls ?: 0)
        for (invalid in listOf(defense.copy(target = 3), defense.copy(receiverID = defense.catcherID))) {
            assertFailsWith<IllegalArgumentException> {
                g.submit(Command("runner", runnerKind = "caughtStealing",
                    decisions = listOf(Decision(runner, 1, 2, runnerDefense = invalid))))
            }
        }
    }

    @Test
    fun c05UnsuccessfulDoubleStealDoesNotCreditOtherRunnerOrChangeOldReplay() = ruleCase("C05", "double-steal") {
        val g = start().hit(Outcome.single, Outcome.single)
        val caught = g.bases[1]!!
        val other = g.bases[0]!!
        val moves = listOf(Decision(other, 1, 2), Decision(caught, 2, -1))
        val cmd = Command("runner", runnerKind = "doubleSteal", decisions = moves)
        val original = playCommand(g, cmd, preserveVersion = true)
        assertEquals(1, original.batting.getValue(other).stolenBases)
        assertEquals(0, original.batting.getValue(caught).caughtStealing)
        assertEquals(original.entries, MatchEngine.redo(MatchEngine.undo(original)).entries)
        val defense = RunnerDefenseCredit.CaughtStealing(g.fieldingPositions.getValue(2), g.fieldingPositions.getValue(5), 3)
        val result = g.checked(cmd.copy(decisions = moves.map { if (it.origin == 2) it.copy(runnerDefense = defense) else it }))
        assertEquals(1, result.batting.getValue(caught).caughtStealing)
        assertEquals(0, result.batting.getValue(other).stolenBases)
        assertEquals(other, result.bases[1])
        assertEquals(1, result.outs)
        assertEquals(1, result.defense(5).putouts)
        assertEquals(1, result.defense(2).assists)
        assertEquals(1, result.defense(2).catcherCaughtStealing)
        val success = g.checked(cmd.copy(decisions = MatchEngine.suggestedRunner(g, "doubleSteal")))
        assertEquals(2, success.batting.values.sumOf { it.stolenBases })
        val ignored = g.checked(Command("runner", runnerKind = "relayAdvance",
            decisions = MatchEngine.suggestedRunner(g, "doubleSteal"), playRuling = PlayRuling(pitchCase = "defensiveIndifference")))
        assertEquals(0, ignored.batting.values.sumOf { it.stolenBases })
        assertEquals("FC", ignored.entries.last().notation)
        assertFailsWith<IllegalArgumentException> {
            g.submit(Command("runner", runnerKind = "relayAdvance", decisions = moves,
                playRuling = PlayRuling(pitchCase = "defensiveIndifference")))
        }
    }

    @Test
    fun c06RundownPreservesEachRelayButOnlyOneAssistPerFielder() = ruleCase("C06", "rundown") {
        val g = start().hit(Outcome.single)
        val runner = g.bases.first()!!
        fun result(choice: String, kind: String, out: Boolean, error: Int? = null) = g.checked(Command("runner",
            runnerKind = kind, decisions = listOf(Decision(runner, 1, if (out) -1 else 2)),
            playRuling = PlayRuling(pitchCase = choice, pitchOrigin = 1, pitchErrorPosition = error,
                pitchRoute = listOf(1, 3, 6, 3, 4))))
        val back = result("rundownBack", "pickoff", true)
        val forward = result("rundownForward", "caughtStealing", true)
        for (out in listOf(back, forward)) {
            assertEquals(1, out.outs)
            assertEquals(1, out.defense(3).assists)
            assertEquals(1, out.defense(4).putouts)
            assertEquals(3, out.fielding.values.sumOf { it.assists })
            assertNull(out.defense(2).catcherCaughtStealing)
            assertFalse(out.entries.last().needsReview)
            assertEquals(g.totalPitches, out.totalPitches)
        }
        assertEquals(0, back.batting.getValue(runner).caughtStealing)
        assertEquals(1, forward.batting.getValue(runner).caughtStealing)
        val escaped = result("rundownEscape", "stolenBase", false)
        assertEquals(1, escaped.batting.getValue(runner).stolenBases)
        assertEquals(0, escaped.homeErrors)
        val error = result("rundownError", "defensiveErrorAdvance", false, 4)
        assertEquals(0, error.batting.getValue(runner).stolenBases)
        assertEquals(1, error.homeErrors)
        assertEquals(1, error.defense(4).errors)
        assertEquals(0, error.outs)
        assertEquals(g.totalPitches, error.totalPitches)
    }

    @Test
    fun c09OnlyOneOutOnWideThrowOrDroppedCatchAndNoRbiForBrokenDoublePlay() = ruleCase("C09", "broken-double") {
        val first = start().hit(Outcome.single)
        val g = first.submit(Command("play", outcome = Outcome.single,
            decisions = listOf(Decision(first.bases[0]!!, 1, 3), Decision(first.batter.id, 0, 1))))
        val route = listOf(6, 4, 3)
        val moves = listOf(Decision(g.bases[2]!!, 3, 4), Decision(g.bases[0]!!, 1, -1), Decision(g.batter.id, 0, 1))
        for (drop in listOf(true, false)) {
            val call = if (drop) "doublePlayDrop" else "doublePlayWide"
            val rule = PlayRuling(battingCall = call, battingRoute = route, battingError = if (drop) 3 else null)
            val game = g.checked(Command("play", outcome = Outcome.fieldersChoice,
                decisions = moves, playRuling = rule, fielding = Fielding(route)))
            assertEquals(1, game.outs)
            assertEquals(1, game.awayRuns)
            assertEquals(if (drop) 0 else 1, game.batting.getValue(g.batter.id).runsBattedIn)
            assertEquals(if (drop) 1 else 0, game.homeErrors)
            assertEquals(game.homeErrors, game.defense(3).errors)
            assertEquals(1, game.defense(4).putouts)
            assertEquals(0, game.defense(3).putouts)
            assertEquals(1, game.defense(6).assists)
            assertEquals(if (drop) 1 else 0, game.defense(4).assists)
            assertEquals(0, game.fielding.values.sumOf { it.doublePlays })
        }
        val complete = g.checked(Command("play", outcome = Outcome.doublePlay, fielding = Fielding(route),
            decisions = moves.map { if (it.origin == 0) it.copy(destination = -1) else it }))
        assertEquals(2, complete.outs)
        assertEquals(1, complete.awayRuns)
        assertEquals(0, complete.batting.getValue(g.batter.id).runsBattedIn)
        assertEquals("groundDoublePlay", complete.entries.last().playRuling?.battingCall)
        assertEquals(1, complete.defense(3).putouts)
        assertEquals(1, complete.defense(4).putouts)
        for (call in listOf("doublePlayDrop", "doublePlayWide")) {
            val wrongError = PlayRuling(battingCall = call, battingRoute = route,
                battingError = if (call == "doublePlayDrop") 4 else 3)
            assertFailsWith<IllegalArgumentException> {
                g.submit(Command("play", outcome = Outcome.fieldersChoice, decisions = moves,
                    playRuling = wrongError, fielding = Fielding(route)))
            }
        }
    }

    @Test
    fun c10SacrificeAndErrorWithNoPhantomOutAndSecondBaseCanScoreOnFly() = ruleCase("C10", "sacrifice") {
        val g = start().hit(Outcome.double)
        for (fly in listOf(false, true)) {
            val outcome = if (fly) Outcome.sacrificeFly else Outcome.sacrificeBunt
            val route = listOf(if (fly) 8 else 1)
            val moves = listOf(Decision(g.bases[1]!!, 2, if (fly) 4 else 3), Decision(g.batter.id, 0, 1))
            val command = Command("play", outcome = outcome, decisions = moves,
                observation = Observation(if (fly) "fly" else "bunt", "region", "center", fielding = Fielding(route)),
                playRuling = PlayRuling(battingCall = "sacrificeError", battingRoute = route, battingError = route.last()))
            val result = g.checked(command)
            val line = result.batting.getValue(g.batter.id)
            assertEquals(1, line.plateAppearances)
            assertEquals(1, line.sacrifices)
            assertEquals(0, line.atBats)
            assertEquals(0, result.outs)
            assertEquals(1, result.homeErrors)
            assertEquals(1, result.defense(route.last()).errors)
            assertEquals(0, result.defense(route.last()).putouts)
            assertEquals(if (fly) 1 else 0, line.runsBattedIn)
            assertFailsWith<IllegalArgumentException> { g.submit(command.copy(playRuling = null)) }
            val clean = g.checked(command.copy(playRuling = null,
                decisions = moves.map { if (it.origin == 0) it.copy(destination = -1) else it }))
            assertEquals(1, clean.outs)
            assertEquals(0, clean.homeErrors)
            assertEquals(1, clean.batting.getValue(g.batter.id).sacrifices)
        }
        val bad = Command("play", outcome = Outcome.sacrificeFly, decisions = listOf(
            Decision(g.bases[1]!!, 2, 3), Decision(g.batter.id, 0, 1)),
            playRuling = PlayRuling(battingCall = "sacrificeError", battingError = 7))
        assertFailsWith<IllegalArgumentException> { g.submit(bad) }
    }

    @Test
    fun c11DeadBallAwardsUseOriginalPositionsOrMomentOfThrowAndCanBeCorrected() = ruleCase("C11", "award") {
        val g = start().hit(Outcome.single)
        val observed = MatchEngine.suggested(g, Outcome.single)
        val atPitch = Command("play", outcome = Outcome.single, decisions = observed, playRuling =
            PlayRuling(battingCall = "awardAtPitch", battingError = 6, battingRoute = listOf(6)))
        val first = g.checked(atPitch)
        assertEquals(listOf(null, g.batter.id, g.bases[0]), first.bases)
        assertEquals(0, first.awayRuns)
        assertEquals(1, first.homeErrors)
        assertEquals(1, first.defense(6).errors)
        assertEquals(observed, first.journal.last().command.decisions)
        assertEquals(2, first.entries.last().decisions.single { it.origin == 0 }.destination)
        assertTrue(first.entries.last().text.contains("死球"))
        for (call in listOf("awardAtThrow", "awardAllAdvanced")) {
            val rule = PlayRuling(battingCall = call, battingError = 4, battingRoute = listOf(4),
                battingAtThrow = listOf(1, 2, -1, -1))
            val later = atPitch.copy(playRuling = rule)
            val result = g.checked(later)
            assertEquals(listOf(null, null, g.batter.id), result.bases)
            assertEquals(1, result.awayRuns)
            assertEquals(1, result.defense(4).errors)
            assertEquals(0, result.batting.getValue(g.batter.id).runsBattedIn)
            assertEquals(1, result.batting.getValue(g.batter.id).totalBases)
            val revised = MatchEngine.correct(first, first.cursor - 1, later, "按裁判确认的出手时垒位判给两垒")
            assertEquals(result.situation(), revised.situation())
            assertEquals(result.reportFielding, revised.reportFielding)
            assertFailsWith<IllegalArgumentException> {
                g.submit(later.copy(playRuling = rule.copy(battingAtThrow = listOf(1, 1, -1, -1))))
            }
        }
        assertFailsWith<IllegalArgumentException> {
            g.submit(atPitch.copy(playRuling = PlayRuling(battingCall = "awardAllAdvanced", battingError = 6,
                battingRoute = listOf(6), battingAtThrow = listOf(0, 2, -1, -1))))
        }
    }

    @Test
    fun c12CatcherInterferenceSettlesEitherPlayOrAwardNeverBoth() = ruleCase("C12", "interference") {
        val g = start().hit(Outcome.groundOut, Outcome.triple)
        val original = listOf(Decision(g.bases[2]!!, 3, 4), Decision(g.batter.id, 0, -1))
        val cmd = Command("play", outcome = Outcome.flyOut, fielding = Fielding(listOf(8)), decisions = original,
            playRuling = PlayRuling(battingCall = "interferenceAward"))
        val awarded = g.checked(cmd)
        assertEquals(1, awarded.outs)
        assertEquals(0, awarded.awayRuns)
        assertEquals(1, awarded.homeErrors)
        assertEquals(1, awarded.defense(2).errors)
        assertEquals(0, awarded.defense(8).putouts)
        assertEquals(0, awarded.batting.getValue(g.batter.id).atBats)
        assertEquals(1, awarded.batting.getValue(g.batter.id).plateAppearances)
        assertEquals(listOf(g.batter.id, null, g.bases[2]), awarded.bases)
        assertEquals("CI", awarded.entries.last().notation)
        assertEquals(original, awarded.journal.last().command.decisions)
        val play = g.checked(cmd.copy(playRuling = PlayRuling(battingCall = "interferencePlay")))
        assertEquals(2, play.outs)
        assertEquals(1, play.awayRuns)
        assertEquals(0, play.homeErrors)
        assertEquals(1, play.defense(8).putouts)
        val automatic = g.checked(Command("play", outcome = Outcome.single, playRuling = cmd.playRuling))
        assertEquals(0, automatic.homeErrors)
        assertEquals(1, automatic.awayRuns)
        assertEquals("interferencePlay", automatic.entries.last().playRuling?.battingCall)
        assertEquals(1, automatic.batting.getValue(g.batter.id).hits)
        assertFailsWith<IllegalArgumentException> {
            g.submit(cmd.copy(playRuling = PlayRuling(battingCall = "interferenceAward", battingError = 8)))
        }
    }

    @Test
    fun c02ReclassificationChangesOnlyResponsiblePlayerAndTheExtraEarnedRun() = ruleCase("C02", "change-owner") {
        val g = (1..3).fold(start()) { game, _ -> game.submit(Command("intentionalWalk")) }
            .pitches(3, PitchAction.ball)
        val command = Command("pitch", pitch = PitchAction.ball,
            playRuling = PlayRuling(pitchCase = "fourthBallWP", pitchAdvances = listOf(2, 4)))
        val first = g.checked(command)
        assertEquals(4, first.mound().pitches)
        assertEquals(4, first.mound().walks)
        assertEquals(0, first.mound().hits)
        val continued = first.pitches(1, PitchAction.calledStrike)
        val next = continued.journal.last()
        val changed = MatchEngine.correct(continued, g.cursor, command.copy(
            playRuling = command.playRuling!!.copy(pitchCase = "fourthBallPB")
        ), "复核为捕逸")
        assertEquals(2, changed.awayRuns)
        assertEquals(1, changed.batting.getValue(g.batter.id).runsBattedIn)
        assertEquals(1, changed.strikes)
        assertEquals(next.id, changed.journal.last().id)
        assertEquals(continued.situation(), changed.situation())
        assertEquals(continued.totalPitches, changed.totalPitches)
        assertEquals(0, changed.mound().wildPitches)
        assertEquals(1, changed.defense(2).passedBalls)
        assertEquals(2, first.mound().earnedRuns)
        assertEquals(1, changed.mound().earnedRuns)
        val restored = History.commit(changed, History.revertingDraft(changed))
        assertEquals(continued.pitching, restored.pitching)
        assertEquals(continued.reportFielding, restored.reportFielding)
    }

    @Test
    fun c02RemovingAnExtraAdvanceLeavesAnOrdinaryForcedWalk() = ruleCase("C02", "remove-extra") {
        val g = start().hit(Outcome.single, Outcome.single, Outcome.single).pitches(3, PitchAction.ball)
        val fourth = Command("pitch", pitch = PitchAction.ball)
        val plain = g.submit(fourth)
        for (case in listOf("fourthBallWP", "fourthBallPB")) {
            val extra = g.submit(fourth.copy(playRuling = PlayRuling(pitchCase = case, pitchAdvances = listOf(2, 4))))
            val recorded = extra.journal.last().command
            for (replacement in listOf(recorded.copy(playRuling = null), recorded.copy(
                decisions = MatchEngine.forced(g), playRuling = PlayRuling(pitchCase = case, pitchAdvances = emptyList())
            ))) {
                val revised = MatchEngine.correct(extra, g.cursor, replacement, "只发生保送强迫进垒")
                assertEquals(1, revised.awayRuns)
                assertEquals(1, revised.batting.getValue(g.batter.id).runsBattedIn)
                assertEquals(plain.situation(), revised.situation())
                assertEquals(plain.pitching, revised.pitching)
                assertEquals(plain.totalPitches, revised.totalPitches)
                assertEquals(plain.reportFielding, revised.reportFielding)
                assertNull(revised.journal.last().command.playRuling)
                assertNull(revised.entries.last().playRuling)
            }
        }
    }

    @Test
    fun c06MisidentifiedRunnerOrAdditionalPitchCannotAlterARundown() = ruleCase("C06", "wrong-runner") {
        val g = start().hit(Outcome.single)
        val moves = listOf(Decision(g.bases.first()!!, 1, -1))
        val ruling = PlayRuling(pitchCase = "rundownBack", pitchOrigin = 1, pitchRoute = listOf(1, 3))
        val command = Command("runner", decisions = moves, runnerKind = "pickoff", playRuling = ruling)
        for (invalid in listOf(
            command.copy(playRuling = ruling.copy(pitchOrigin = 3)),
            command.copy(playRuling = ruling.copy(pitchCase = "rundownForward")),
            command.copy(playRuling = ruling.copy(pitchRoute = listOf(2, 3))),
            command.copy(playRuling = ruling.copy(pitchRoute = listOf(1, 3, 3))),
            command.copy(pitch = PitchAction.ball, includesPitch = true),
        )) assertFailsWith<IllegalArgumentException> { g.submit(invalid) }
        assertEquals(1, g.totalPitches)
        assertEquals(0, g.outs)
        assertEquals(0, g.fielding.values.sumOf { it.assists + it.putouts + it.errors })
    }

    @Test
    fun c09LegacyDoublePlayRetainsItsRecordedRbiDuringReplay() = ruleCase("C09", "old-rbi") {
        val g = start().hit(Outcome.double, Outcome.single)
        val command = Command("play", outcome = Outcome.doublePlay,
            decisions = listOf(Decision(g.bases[2]!!, 3, 4), Decision(g.bases[0]!!, 1, -1), Decision(g.batter.id, 0, -1)))
        val old = playCommand(g, command, preserveVersion = true)
        val restored = MatchEngine.redo(MatchEngine.undo(old))
        assertEquals(1, restored.batting.getValue(g.batter.id).runsBattedIn)
        assertNull(restored.entries.last().playRuling)
        assertNull(restored.entries.last().earnedRunVersion)
        assertEquals(0, g.checked(command).batting.getValue(g.batter.id).runsBattedIn)
    }

    @Test
    fun rejectsUnrelatedOrContradictoryRulingsBeforeAnyStateChange() = ruleCase("invalid", "incompatible") {
        val g = start().hit(Outcome.single)
        val before = GameJson.encodeToString(g)
        val pitch = PlayRuling(pitchCase = "fourthBallPB", pitchAdvances = listOf(1, 3))
        val third = PlayRuling(thirdOut = "tag")
        val intrusion = PlayRuling(battingCall = "interferenceAward", battingError = 6)
        val bad = listOf(
            Command("pitch", pitch = PitchAction.ball, playRuling = pitch),
            Command("play", outcome = Outcome.single, playRuling = pitch),
            Command("runner", runnerKind = "tagOut", playRuling = third),
            Command("play", outcome = Outcome.flyOut, playRuling = intrusion),
            Command("play", outcome = Outcome.single, playRuling = PlayRuling(pitchOrigin = 1)),
            Command("note", text = "备注", playRuling = third),
            Command("droppedThirdStrike", playRuling = PlayRuling(pitchCase = "thirdStrikeWP", battingCall = "interferenceAward")),
        )
        assertFailsWith<IllegalArgumentException> {
            g.submit(Command("play", outcome = Outcome.double, earnedRunVersion = 2))
        }
        for (command in bad) assertFailsWith<IllegalArgumentException> { g.submit(command) }
        assertEquals(before, GameJson.encodeToString(g))
        assertFailsWith<IllegalArgumentException> {
            start(GameMode.slowPitch).submit(Command("play", outcome = Outcome.single,
                playRuling = PlayRuling(battingCall = "interferencePlay")))
        }
    }
}
