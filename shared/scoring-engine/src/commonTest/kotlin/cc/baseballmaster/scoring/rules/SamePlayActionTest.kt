package cc.baseballmaster.scoring.rules

import kotlin.test.*

/** In-memory rule assertions adapted from the Android core tests. */
class SamePlayActionTest {
    private fun seed(method: String = "traditional"): Game {
        fun team(side: String) = Team(side, side, (1..12).map {
            Player("$side-$it", "$side$it", "$it", position = (it - 1) % 9 + 1)
        }, isOpponent = side == "主队")
        val away = team("客队")
        return starterGame("match", team("主队"), away, Rules(recordingMethod = method), away.id)
    }

    private fun Game.play(vararg results: Outcome) = results.fold(this) { game, outcome ->
        playCommand(game, Command("play", outcome = outcome))
    }

    private fun Game.single(vararg actions: PlayAction) = Command(
        "play", outcome = Outcome.single, decisions = MatchEngine.suggested(this, Outcome.single),
        followUps = actions.toList(), recordingMethod = rules.recordingMethod,
        observation = if (rules.recordingMethod == "situation")
            Observation("line", "region", "right", fielding = Fielding(listOf(9))) else null,
    )

    private fun Game.loose(passed: Boolean = true) = Command(
        "runner", runnerKind = if (passed) "passedBall" else "wildPitch",
        decisions = listOf(Decision(bases[1]!!, 2, 3, runnerDefense =
            if (passed) RunnerDefenseCredit.PassedBall(fieldingPositions.getValue(2)) else null)),
        followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(2, 3, 4)), listOf(2, 5), 3, 2)),
    )

    private fun Game.pickoff(to: Int = 4, pitch: PitchAction? = PitchAction.ball) = Command(
        "runner", runnerKind = "defensiveErrorAdvance", pitch = pitch,
        decisions = listOf(Decision(bases[1]!!, 2, 0)),
        followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(2, 2, to)), listOf(2), 2, 2, pickoff = true)),
    )

    private fun misplay(vararg legs: AdvanceLeg) = PlayAction(ActionKind.fieldingError, legs.toList(), errorPosition = 9)
    private fun Game.defense(position: Int) = reportFielding[fieldingPositions.getValue(position)] ?: FieldingLine()
    private fun Game.reopen() = GameJson.decodeFromString<Game>(GameJson.encodeToString(this))

    private fun verifyReplay(before: Game, after: Game) {
        assertEquals(before.journal.size + 1, after.journal.size)
        assertEquals(before.entries.size + 1, after.entries.size)
        val event = after.entries.last()
        val command = after.journal.last().command
        assertEquals(command.followUps, event.followUps)
        assertEquals(command.finalDecisions(), event.decisions)
        val undone = MatchEngine.undo(after.reopen())
        assertEquals(before.situation(), undone.situation())
        assertEquals(before.reportFielding, undone.reportFielding)
        assertEquals(before.totalPitches, undone.totalPitches)
        val redone = MatchEngine.redo(undone.reopen())
        assertEquals(after.situation(), redone.situation())
        assertEquals(after.totalPitches, redone.totalPitches)
        assertEquals(after.batting, redone.batting)
        assertEquals(after.pitching, redone.pitching)
        assertEquals(after.reportFielding, redone.reportFielding)
        assertEquals(event, redone.entries.last())
    }

    @Test
    fun passedBallThenThrowOrDropTransfersOnlyTheError() = ruleCase("A", "passed-error") {
        for (method in listOf("traditional", "situation")) {
            val before = seed(method).play(Outcome.double)
            val first = before.loose()
            val normal = playCommand(before, first.copy(followUps = emptyList()))
            assertEquals(before.bases[1], normal.bases[2])
            assertEquals(0, normal.awayRuns)
            assertEquals(0, normal.homeErrors)
            assertEquals(1, normal.defense(2).passedBalls)
            val a1 = playCommand(before, first)
            assertTrue(a1.entries.last().text.contains("E2"))
            assertTrue(a1.entries.last().text.contains("三垒"))
            assertEquals(1, a1.defense(2).errors)
            val a2 = MatchEngine.correct(a1, a1.cursor - 1, first.copy(followUps = listOf(
                first.followUps.single().copy(kind = ActionKind.receivingError, errorPosition = 5)
            )), "三垒手漏接").reopen()
            assertEquals(0, a2.defense(2).errors)
            assertEquals(1, a2.defense(5).errors)
            assertTrue(a2.entries.last().text.contains("E5"))
            for (game in listOf(a1, a2)) {
                assertEquals(1, game.defense(2).passedBalls)
                assertEquals(1, game.homeErrors)
                assertEquals(1, game.awayRuns)
                assertTrue(game.bases.all { it == null })
                assertEquals(1, game.batting.getValue(before.bases[1]!!).runs)
                assertEquals(0, game.batting.values.sumOf { it.runsBattedIn + it.stolenBases })
                assertEquals(before.totalPitches, game.totalPitches)
                assertEquals(before.batter.id, game.batter.id)
                assertEquals(0, game.pitching.getValue(before.pitcher.id).earnedRuns)
            }
            verifyReplay(before, a1)
            assertEquals(a1.reportFielding, History.commit(a2, History.revertingDraft(a2)).reportFielding)
        }
    }

    @Test
    fun hitValueDoesNotChangeWithExtraBasesAndLaterHomeRun() = ruleCase("B", "hit-value") {
        for (method in listOf("traditional", "situation")) {
            for (occupied in listOf(false, true)) {
                val before = if (occupied) seed(method).play(Outcome.triple) else seed(method)
                val after = playCommand(before, before.single(misplay(AdvanceLeg(0, 1, 3))))
                assertEquals(1, after.batting.getValue(before.batter.id).totalBases)
                assertEquals(1, after.defense(9).errors)
                assertEquals(before.awayHits + 1, after.awayHits)
                assertEquals(if (occupied) 1 else 0, after.awayRuns)
                assertEquals(after.awayRuns, after.batting.getValue(before.batter.id).runsBattedIn)
                assertEquals(listOf(null, null, before.batter.id), after.bases)
                verifyReplay(before, after)
                val hr = after.play(Outcome.homeRun)
                assertEquals(after.awayRuns + 2, hr.pitching.getValue(before.pitcher.id).earnedRuns)
            }
        }
        val g = seed()
        assertEquals(3, g.play(Outcome.triple).batting.getValue(g.batter.id).totalBases)
        assertEquals(0, g.play(Outcome.error).batting.getValue(g.batter.id).hits)
    }

    @Test
    fun wildPitchAndInheritedRunnerHaveDifferentPitcherOwners() = ruleCase("C01", "inherited") {
        val original = seed().play(Outcome.double)
        val before = playCommand(original, Command("pitcher", playerID = original.home.players.last().id))
        val wp = playCommand(before, before.loose(passed = false).copy(pitch = PitchAction.ball))
        assertEquals(1, wp.balls)
        assertEquals(before.totalPitches + 1, wp.totalPitches)
        assertEquals(1, wp.pitching.getValue(before.pitcher.id).wildPitches)
        assertEquals(0, wp.pitching.getValue(before.pitcher.id).runs)
        assertEquals(1, wp.pitching.getValue(original.pitcher.id).runs)
        assertEquals(0, wp.pitching.getValue(original.pitcher.id).earnedRuns)
        assertEquals(1, wp.defense(2).errors)
        assertNull(wp.defense(2).passedBalls)
        verifyReplay(before, wp)
    }

    @Test
    fun stealThenBadThrowIsOneStealAndOneError() = ruleCase("C04", "steal-error") {
        val before = seed().play(Outcome.single)
        val command = Command("runner", runnerKind = "stolenBase", decisions = MatchEngine.suggestedRunner(before, "stolenBase"),
            followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(1, 2, 3)), listOf(2, 6), 2, 2)))
        val steal = playCommand(before, command)
        assertEquals(before.bases[0], steal.bases[2])
        assertEquals(1, steal.defense(2).errors)
        assertEquals(1, steal.batting.getValue(before.bases[0]!!).stolenBases)
        assertEquals(0, playCommand(before, command.copy(followUps = emptyList())).homeErrors)
        verifyReplay(before, steal)
    }

    @Test
    fun catcherPickoffSeparatesOriginalBaseDestinationAndPitch() = ruleCase("C06b", "pickoff") {
        val before = seed().play(Outcome.double)
        for (to in 3..4) for (pitch in listOf(null, PitchAction.ball, PitchAction.calledStrike)) {
            val game = playCommand(before, before.pickoff(to, pitch))
            assertEquals(if (pitch == null) 0 else 1, game.totalPitches - before.totalPitches)
            assertEquals(if (pitch == PitchAction.ball) 1 else 0, game.balls)
            assertEquals(if (pitch == PitchAction.calledStrike) 1 else 0, game.strikes)
            assertEquals(1, game.homeErrors)
            assertEquals(1, game.defense(2).errors)
            assertEquals(0, game.outs)
            assertEquals(0, game.batting.values.sumOf { it.stolenBases + it.caughtStealing + it.runsBattedIn })
            assertEquals(0, game.reportFielding.values.sumOf { it.assists + it.putouts +
                (it.passedBalls ?: 0) + (it.catcherCaughtStealing ?: 0) })
            assertEquals(0, game.pitching.getValue(before.pitcher.id).wildPitches)
            assertEquals(before.batter.id, game.batter.id)
            assertTrue(game.entries.last().text.contains("二垒"))
            assertEquals(listOf(2), game.entries.last().followUps.single().route)
            assertEquals(if (to == 4) 1 else 0, game.awayRuns)
            assertEquals(if (to == 4) null else before.bases[1], game.bases[2])
            verifyReplay(before, game)
        }
    }

    @Test
    fun pickoffPendingCanBeCreditedToShortstopWithoutCountingTwice() = ruleCase("C06b", "pending") {
        val before = seed().play(Outcome.double)
        val raw = before.pickoff()
        val action = raw.followUps.single().copy(kind = ActionKind.receivingError, errorPosition = null)
        val pending = playCommand(before, raw.copy(followUps = listOf(action)))
        assertTrue(pending.entries.last().needsReview)
        assertEquals(1, pending.homeErrors)
        assertEquals(0, pending.reportFielding.values.sumOf { it.errors })
        val corrected = MatchEngine.correct(pending, pending.cursor - 1, raw.copy(followUps = listOf(
            action.copy(route = listOf(2, 6), errorPosition = 6))), "补认游击手")
        assertFalse(corrected.entries.last().needsReview)
        assertEquals(pending.situation(), corrected.situation())
        assertEquals(1, corrected.homeErrors)
        assertEquals(0, corrected.defense(2).errors)
        assertEquals(1, corrected.defense(6).errors)
        val draft = History.draft(corrected)
        val last = draft.records.last()
        val duplicate = last.copy(additionalErrors = listOf(ErrorCredit(before.fieldingPositions.getValue(6))))
        assertEquals(last.id, History.preview(corrected, draft.copy(records = draft.records.dropLast(1) + duplicate)).conflictID)
    }

    @Test
    fun hitThenRelayOrTagChangesOnlyTheAdvanceAndDefense() = ruleCase("C07", "relay-tag") {
        for (method in listOf("traditional", "situation")) {
            val before = seed(method).play(Outcome.single)
            val relay = PlayAction(ActionKind.relay, listOf(AdvanceLeg(0, 1, 2)), listOf(9, 5), 3)
            val hit = before.single(relay).copy(decisions = listOf(Decision(before.bases[0]!!, 1, 3), Decision(before.batter.id, 0, 1)))
            assertFailsWith<IllegalArgumentException> {
                playCommand(before, hit.copy(followUps = listOf(relay.copy(route = emptyList()))))
            }
            val second = playCommand(before, hit)
            assertEquals(before.batter.id, second.bases[1])
            assertEquals(0, second.homeErrors)
            assertEquals(1, second.batting.getValue(before.batter.id).totalBases)
            val tag = PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 6), 2)
            val out = playCommand(before, hit.copy(followUps = listOf(tag)))
            assertTrue(out.entries.last().text.contains("抢二垒时被触杀"), out.entries.last().text)
            assertEquals(1, out.outs)
            assertEquals(1, out.batting.getValue(before.batter.id).totalBases)
            assertEquals(1, out.defense(9).assists)
            assertEquals(1, out.defense(6).putouts)
            assertEquals(1, out.fielding.values.sumOf { it.putouts })
            assertEquals(0, out.homeErrors)
            verifyReplay(before, out)
        }
    }

    @Test
    fun scoringBeforeThirdOutAfterReachingFirstRequiresTiming() = ruleCase("C13", "timing") {
        val before = seed().play(Outcome.groundOut, Outcome.groundOut, Outcome.triple)
        val play = before.single(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 6), 2))
        assertTrue(MatchEngine.needsTiming(before, play))
        assertFailsWith<IllegalArgumentException> { playCommand(before, play) }
        for (counts in listOf(true, false)) {
            val after = playCommand(before, play.copy(timingRunCounts = counts))
            assertFalse(after.isTop)
            assertEquals(if (counts) 1 else 0, after.awayRuns)
            assertEquals(!counts, after.entries.last().text.contains("不计分"))
            assertEquals(after.awayRuns, after.batting.getValue(before.batter.id).runsBattedIn)
            assertEquals(1, after.fielding.getValue(before.fieldingPositions.getValue(6)).putouts)
            verifyReplay(before, after)
        }
    }

    @Test
    fun sharedErrorCountsOnceButTwoIndependentErrorsBySamePlayerCountTwice() = ruleCase("C08", "shared-error") {
        val before = seed().play(Outcome.single, Outcome.double)
        val shared = misplay(AdvanceLeg(2, 3, 4), AdvanceLeg(0, 1, 2))
        val one = playCommand(before, before.single(shared))
        assertTrue(one.entries.last().text.contains("三垒 → 本垒"), one.entries.last().text)
        for (id in before.bases.filterNotNull()) {
            val name = before.battingTeam.players.single { it.id == id }.name
            assertTrue(one.entries.last().text.contains(name), one.entries.last().text)
        }
        assertEquals(2, one.awayRuns)
        assertEquals(1, one.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(1, one.pitching.getValue(before.pitcher.id).earnedRuns)
        assertEquals(1, one.homeErrors)
        assertEquals(1, one.defense(9).errors)
        assertEquals(before.batter.id, one.bases[1])
        verifyReplay(before, one)
        val second = PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(0, 2, 3)), listOf(9, 5), 3, 9)
        val two = playCommand(before, before.single(shared, second))
        assertEquals(2, two.homeErrors)
        assertEquals(2, two.defense(9).errors)
        assertEquals(before.batter.id, two.bases[2])
        verifyReplay(before, two)
        val revised = MatchEngine.correct(two, two.cursor - 1, before.single(), "改判正常处理")
        assertEquals(0, revised.homeErrors)
        assertEquals(1, revised.awayRuns)
        assertEquals(before.batter.id, revised.bases[0])
        assertEquals(before.bases[1], revised.bases[2])
    }

    @Test
    fun olderRecordsDoNotInferAThrowAndStaySeparate() = ruleCase("A", "old-entries") {
        val before = seed().play(Outcome.double)
        val traditional = playCommand(before, before.loose().copy(followUps = emptyList()))
        val old = playCommand(traditional, Command("runner", runnerKind = "defensiveErrorAdvance",
            runnerErrorResponsibility = RunnerErrorResponsibility(before.fieldingPositions.getValue(2))))
        assertFalse(GameJson.encodeToString(old).contains("followUps"))
        val game = MatchEngine.redo(MatchEngine.undo(old.reopen()))
        assertEquals(3, game.entries.size)
        assertEquals(old.entries, game.entries)
        assertFalse(game.entries.last().text.contains("牵制"))
        assertEquals(1, game.defense(2).passedBalls)
        assertEquals(1, game.homeErrors)
    }

    @Test
    fun invalidLegsAndConflictingCreditsLeaveSourceUntouched() = ruleCase("C07", "invalid-legs") {
        val before = seed().play(Outcome.double)
        val untouched = GameJson.encodeToString(before)
        val command = before.pickoff()
        val action = command.followUps.single()
        fun changed(value: PlayAction) = command.copy(followUps = listOf(value))
        for (bad in listOf(
            changed(action.copy(route = listOf(2, 2))), changed(action.copy(targetBase = 3)),
            changed(action.copy(legs = action.legs + action.legs)), changed(action.copy(legs = emptyList())),
            changed(action.copy(errorPosition = 5)), changed(action.copy(route = listOf(10))),
            changed(action.copy(legs = listOf(AdvanceLeg(2, 2, 2)))),
            command.copy(runnerErrorResponsibility = RunnerErrorResponsibility()),
            command.copy(pitch = PitchAction.foul), command.copy(kind = "note", text = "旁注"),
            before.single(misplay(AdvanceLeg(0, 2, 3))), before.single(misplay(AdvanceLeg(0, 1, 3))),
        )) assertFailsWith<IllegalArgumentException>(bad.toString()) { playCommand(before, bad) }
        assertEquals(untouched, GameJson.encodeToString(before))
    }

    @Test
    fun intermediateBasesCannotOverlapOrReverseRunnerOrder() = ruleCase("C08", "order") {
        val game = seed().play(Outcome.single)
        val trailing = AdvanceLeg(0, 1, 2)
        val leading = AdvanceLeg(1, 2, 3)
        assertFailsWith<IllegalArgumentException> {
            playCommand(game, game.single(misplay(trailing), misplay(leading)))
        }
        assertFailsWith<IllegalArgumentException> {
            playCommand(game, game.single(misplay(trailing.copy(to = 3))))
        }
        val simultaneous = playCommand(game, game.single(misplay(trailing, leading)))
        assertEquals(listOf(null, game.batter.id, game.bases.first()), simultaneous.bases)
        assertEquals(1, simultaneous.homeErrors)
    }

    @Test
    fun onlyTheLastLiveEligiblePitchMayBeAttached() = ruleCase("C06b", "last-pitch") {
        val before = seed().play(Outcome.double)
        assertNull(before.attachablePitch())
        for (action in listOf(PitchAction.ball, PitchAction.calledStrike, PitchAction.swingingStrike)) {
            val game = playCommand(before, Command("pitch", pitch = action))
            assertEquals(action, game.reopen().attachablePitch())
            val intervening = playCommand(game, Command("note", text = "暂停"))
            assertNull(intervening.attachablePitch())
            assertNull(MatchEngine.undo(intervening).attachablePitch())
            assertNull(game.copy(correctionBoundary = game.cursor).attachablePitch())
            assertNull(game.copy(isFinal = true).attachablePitch())
            assertNull(game.copy(pendingDecision = "walkOff").attachablePitch())
            val last = game.journal.last()
            val audited = last.copy(additionalErrors = listOf(ErrorCredit(game.fieldingPositions.getValue(2))))
            assertNull(game.copy(journal = game.journal.dropLast(1) + audited).attachablePitch())
        }
        assertNull(playCommand(before, Command("pitch", pitch = PitchAction.foul)).attachablePitch())
        val thirdStrike = (1..3).fold(before) { state, _ ->
            playCommand(state, Command("pitch", pitch = PitchAction.calledStrike))
        }
        assertNull(thirdStrike.attachablePitch())
    }

    @Test
    fun reassigningErrorOnAttachedPitchRetainsSubsequentPitchesAndPriorAudit() = ruleCase("C06b", "reassign") {
        val before = seed().play(Outcome.double)
        val pitched = playCommand(before, Command("pitch", pitch = PitchAction.calledStrike))
        val original = before.pickoff(pitch = requireNotNull(pitched.attachablePitch())).copy(includesPitch = true)
        val index = pitched.cursor - 1
        val merged = MatchEngine.correct(pitched, index, original, "补入牵制传偏")
        assertNull(merged.attachablePitch())
        val later = playCommand(merged, Command("pitch", pitch = PitchAction.ball))
        val amended = original.copy(followUps = listOf(original.followUps.single().copy(
            kind = ActionKind.receivingError, route = listOf(2, 6), errorPosition = 6)))
        val revised = MatchEngine.correct(later, index, amended, "接应球员漏接").reopen()
        assertEquals(later.totalPitches, revised.totalPitches)
        assertEquals(later.pitching, revised.pitching)
        assertEquals(later.situation(), revised.situation())
        assertEquals(1, revised.balls)
        assertEquals(1, revised.strikes)
        assertEquals(1, revised.homeErrors)
        assertEquals(0, revised.defense(2).errors)
        assertEquals(1, revised.defense(6).errors)
        assertEquals(later.entries.map { it.id }, revised.entries.map { it.id })
        assertEquals(2, revised.historyRevisions.size)
        val replayed = revised.reopen()
        assertEquals(revised.situation(), replayed.situation())
        assertEquals(revised.historyRevisions.size, replayed.historyRevisions.size)
        assertEquals(revised.journal[index].command, replayed.journal[index].command)
        val restored = History.commit(replayed, History.revertingDraft(replayed))
        assertEquals(later.situation(), restored.situation())
        assertEquals(later.reportFielding, restored.reportFielding)
    }

    @Test
    fun removingLastThrowKeepsExplicitPitchAndOriginalPassedBallThroughReplay() = ruleCase("A", "remove-throw") {
        val before = seed().play(Outcome.double)
        val pitched = playCommand(before, Command("pitch", pitch = PitchAction.ball))
        val original = before.loose().copy(pitch = requireNotNull(pitched.attachablePitch()), includesPitch = true)
        val index = pitched.cursor - 1
        val merged = MatchEngine.correct(pitched, index, original, "补入捕逸和传球失误")
        val onlyPB = original.copy(followUps = emptyList())
        val revised = MatchEngine.correct(merged, index, onlyPB, "去掉后续失误").reopen()
        assertEquals(pitched.totalPitches, revised.totalPitches)
        assertEquals(pitched.pitching, revised.pitching)
        assertEquals(pitched.balls, revised.balls)
        assertEquals(pitched.bases[1], revised.bases[2])
        assertEquals(0, revised.homeErrors)
        assertEquals(0, revised.awayRuns)
        assertEquals(1, revised.defense(2).passedBalls)
        val replayed = revised.reopen()
        assertEquals(revised.situation(), replayed.situation())
        assertEquals(revised.journal.last().command, replayed.journal.last().command)
        assertEquals(revised.reportFielding, replayed.reportFielding)
        assertEquals(revised.pitching, replayed.pitching)
        val legacy = playCommand(before, onlyPB.copy(includesPitch = false))
        assertEquals(before.totalPitches, legacy.totalPitches)
        assertEquals(before.balls, legacy.balls)
    }

    @Test
    fun pitchAttachedToPickoffCanReplaceOnlyANonTerminalPitch() = ruleCase("C06b", "terminal") {
        val game = seed().play(Outcome.double)
        val pitch = playCommand(game, Command("pitch", pitch = PitchAction.ball))
        val amended = MatchEngine.correct(pitch, pitch.cursor - 1, game.pickoff(), "补入捕手牵制")
        assertEquals(pitch.cursor, amended.cursor)
        assertEquals(pitch.entries.last().id, amended.entries.last().id)
        assertEquals(pitch.totalPitches, amended.totalPitches)
        assertEquals(pitch.balls, amended.balls)
        assertEquals(1, amended.awayRuns)
        assertEquals(game.situation(), amended.entries.last().moundAppearance(amended.journal.last().command, true))
        val standalone = playCommand(game, game.pickoff(pitch = null))
        assertNull(standalone.entries.last().moundAppearance(standalone.journal.last().command, true))
        for ((action, count) in listOf(PitchAction.ball to 3, PitchAction.calledStrike to 2)) {
            val full = (1..count).fold(game) { prior, _ -> playCommand(prior, Command("pitch", pitch = action)) }
            assertFailsWith<IllegalArgumentException> { playCommand(full, full.pickoff(pitch = action)) }
        }
    }

    @Test
    fun bottomHalfDoubleThenRelayAndErrorRetainsEachLeg() = ruleCase("C07", "bottom-half") {
        val before = playCommand(seed(), Command("endHalf"))
        val command = Command("play", outcome = Outcome.double, decisions = MatchEngine.suggested(before, Outcome.double),
            followUps = listOf(
                PlayAction(ActionKind.relay, listOf(AdvanceLeg(0, 2, 3)), listOf(8, 6, 2), 4),
                PlayAction(ActionKind.receivingError, listOf(AdvanceLeg(0, 3, 4)), listOf(6, 5), 3, 5),
            ))
        val after = playCommand(before, command)
        assertEquals(1, after.homeRuns)
        assertEquals(1, after.awayErrors)
        assertEquals(2, after.batting.getValue(before.batter.id).totalBases)
        assertEquals(0, after.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(0, after.pitching.getValue(before.pitcher.id).earnedRuns)
        assertEquals(1, after.defense(5).errors)
        assertEquals(command.followUps, after.journal.last().command.followUps)
        verifyReplay(before, after)
    }
}
