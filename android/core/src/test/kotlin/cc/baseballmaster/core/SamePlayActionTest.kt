package cc.baseballmaster.core

import cc.baseballmaster.scoring.live.moundAppearance

import java.io.File
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The drills start with ordinary Android games, so earlier pitches and owners must survive replay. */
class SamePlayActionTest {
    private fun uuid(key: String) = UUID.nameUUIDFromBytes("android-090/$key".toByteArray()).toString()
    private fun seed(method: String = "traditional"): Game {
        fun team(side: String) = Team(uuid(side), side, (1..12).map {
            Player(uuid("$side-$it"), "$side$it", "$it", position = (it - 1) % 9 + 1)
        }, isOpponent = side == "主队")
        val away = team("客队")
        return MatchFactory.create(uuid("match"), team("主队"), away, Rules(recordingMethod = method), away.id)
    }

    private fun Game.play(vararg results: Outcome) = results.fold(this) { game, outcome ->
        MatchEngine.apply(game, Command("play", outcome = outcome))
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
        val details = LiveProjection.create(after, includeBoxScore = true).getValue("entries").jsonArray
            .flatMap { it.jsonObject.getValue("details").jsonArray }.map { it.jsonObject }
        assertEquals(event.text, details.single { it.getValue("id").jsonPrimitive.content == event.id }
            .getValue("text").jsonPrimitive.content)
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

    @Test fun passedBallThenThrowOrDropTransfersOnlyTheError() {
        for (method in listOf("traditional", "situation")) {
            val before = seed(method).play(Outcome.double)
            val first = before.loose()
            val normal = MatchEngine.apply(before, first.copy(followUps = emptyList()))
            assertEquals(before.bases[1], normal.bases[2])
            assertEquals(0, normal.awayRuns)
            assertEquals(0, normal.homeErrors)
            assertEquals(1, normal.defense(2).passedBalls)
            val a1 = MatchEngine.apply(before, first)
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

    @Test fun hitValueDoesNotChangeWithExtraBasesAndLaterHomeRun() {
        for (method in listOf("traditional", "situation")) {
            for (occupied in listOf(false, true)) {
                val before = if (occupied) seed(method).play(Outcome.triple) else seed(method)
                val after = MatchEngine.apply(before, before.single(misplay(AdvanceLeg(0, 1, 3))))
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

    @Test fun wildPitchAndInheritedRunnerHaveDifferentPitcherOwners() {
        val original = seed().play(Outcome.double)
        val before = MatchEngine.apply(original, Command("pitcher", playerID = original.home.players.last().id))
        val wp = MatchEngine.apply(before, before.loose(passed = false).copy(pitch = PitchAction.ball))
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

    @Test fun stealThenBadThrowIsOneStealAndOneError() {
        val before = seed().play(Outcome.single)
        val command = Command("runner", runnerKind = "stolenBase", decisions = MatchEngine.suggestedRunner(before, "stolenBase"),
            followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(1, 2, 3)), listOf(2, 6), 2, 2)))
        val steal = MatchEngine.apply(before, command)
        assertEquals(before.bases[0], steal.bases[2])
        assertEquals(1, steal.defense(2).errors)
        assertEquals(1, steal.batting.getValue(before.bases[0]!!).stolenBases)
        assertEquals(0, MatchEngine.apply(before, command.copy(followUps = emptyList())).homeErrors)
        verifyReplay(before, steal)
    }

    @Test fun catcherPickoffSeparatesOriginalBaseDestinationAndPitch() {
        val before = seed().play(Outcome.double)
        for (to in 3..4) for (pitch in listOf(null, PitchAction.ball, PitchAction.calledStrike)) {
            val game = MatchEngine.apply(before, before.pickoff(to, pitch))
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

    @Test fun pickoffPendingCanBeCreditedToShortstopWithoutCountingTwice() {
        val before = seed().play(Outcome.double)
        val raw = before.pickoff()
        val action = raw.followUps.single().copy(kind = ActionKind.receivingError, errorPosition = null)
        val pending = MatchEngine.apply(before, raw.copy(followUps = listOf(action)))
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

    @Test fun hitThenRelayOrTagChangesOnlyTheAdvanceAndDefense() {
        for (method in listOf("traditional", "situation")) {
            val before = seed(method).play(Outcome.single)
            val relay = PlayAction(ActionKind.relay, listOf(AdvanceLeg(0, 1, 2)), listOf(9, 5), 3)
            val hit = before.single(relay).copy(decisions = listOf(Decision(before.bases[0]!!, 1, 3), Decision(before.batter.id, 0, 1)))
            val second = MatchEngine.apply(before, hit)
            assertEquals(before.batter.id, second.bases[1])
            assertEquals(0, second.homeErrors)
            assertEquals(1, second.batting.getValue(before.batter.id).totalBases)
            val tag = PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 6), 2)
            val out = MatchEngine.apply(before, hit.copy(followUps = listOf(tag)))
            assertTrue(out.entries.last().text, out.entries.last().text.contains("抢二垒时被触杀"))
            assertEquals(1, out.outs)
            assertEquals(1, out.batting.getValue(before.batter.id).totalBases)
            assertEquals(1, out.defense(9).assists)
            assertEquals(1, out.defense(6).putouts)
            assertEquals(1, out.fielding.values.sumOf { it.putouts })
            assertEquals(0, out.homeErrors)
            verifyReplay(before, out)
        }
    }

    @Test fun scoringBeforeThirdOutAfterReachingFirstRequiresTiming() {
        val before = seed().play(Outcome.groundOut, Outcome.groundOut, Outcome.triple)
        val play = before.single(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 6), 2))
        assertTrue(MatchEngine.needsTiming(before, play))
        assertThrows(IllegalArgumentException::class.java) { MatchEngine.apply(before, play) }
        for (counts in listOf(true, false)) {
            val after = MatchEngine.apply(before, play.copy(timingRunCounts = counts))
            assertFalse(after.isTop)
            assertEquals(if (counts) 1 else 0, after.awayRuns)
            assertEquals(!counts, after.entries.last().text.contains("不计分"))
            assertEquals(after.awayRuns, after.batting.getValue(before.batter.id).runsBattedIn)
            assertEquals(1, after.fielding.getValue(before.fieldingPositions.getValue(6)).putouts)
            verifyReplay(before, after)
        }
    }

    @Test fun sharedErrorCountsOnceButTwoIndependentErrorsBySamePlayerCountTwice() {
        val before = seed().play(Outcome.single, Outcome.double)
        val shared = misplay(AdvanceLeg(2, 3, 4), AdvanceLeg(0, 1, 2))
        val one = MatchEngine.apply(before, before.single(shared))
        assertTrue(one.entries.last().text, one.entries.last().text.contains("三垒 → 本垒"))
        for (id in before.bases.filterNotNull()) {
            val name = before.battingTeam.players.single { it.id == id }.name
            assertTrue(one.entries.last().text, one.entries.last().text.contains(name))
        }
        assertEquals(2, one.awayRuns)
        assertEquals(1, one.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(1, one.pitching.getValue(before.pitcher.id).earnedRuns)
        assertEquals(1, one.homeErrors)
        assertEquals(1, one.defense(9).errors)
        assertEquals(before.batter.id, one.bases[1])
        verifyReplay(before, one)
        val second = PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(0, 2, 3)), listOf(9, 5), 3, 9)
        val two = MatchEngine.apply(before, before.single(shared, second))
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

    @Test fun olderRecordsDoNotInferAThrowAndStaySeparate() {
        val before = seed().play(Outcome.double)
        val traditional = MatchEngine.apply(before, before.loose().copy(followUps = emptyList()))
        val old = MatchEngine.apply(traditional, Command("runner", runnerKind = "defensiveErrorAdvance",
            runnerErrorResponsibility = RunnerErrorResponsibility(before.fieldingPositions.getValue(2))))
        assertFalse(GameJson.encodeToString(old).contains("followUps"))
        val game = MatchEngine.redo(MatchEngine.undo(old.reopen()))
        assertEquals(3, game.entries.size)
        assertEquals(old.entries, game.entries)
        assertFalse(game.entries.last().text.contains("牵制"))
        assertEquals(1, game.defense(2).passedBalls)
        assertEquals(1, game.homeErrors)
    }

    @Test fun invalidLegsAndConflictingCreditsLeaveSourceUntouched() {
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
        )) assertThrows(bad.toString(), IllegalArgumentException::class.java) { MatchEngine.apply(before, bad) }
        assertEquals(untouched, GameJson.encodeToString(before))
    }

    @Test fun intermediateBasesCannotOverlapOrReverseRunnerOrder() {
        val game = seed().play(Outcome.single)
        val trailing = AdvanceLeg(0, 1, 2)
        val leading = AdvanceLeg(1, 2, 3)
        assertThrows(IllegalArgumentException::class.java) {
            MatchEngine.apply(game, game.single(misplay(trailing), misplay(leading)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MatchEngine.apply(game, game.single(misplay(trailing.copy(to = 3))))
        }
        val simultaneous = MatchEngine.apply(game, game.single(misplay(trailing, leading)))
        assertEquals(listOf(null, game.batter.id, game.bases.first()), simultaneous.bases)
        assertEquals(1, simultaneous.homeErrors)
    }

    @Test fun onlyTheLastLiveEligiblePitchMayBeAttached() {
        val before = seed().play(Outcome.double)
        assertNull(before.attachablePitch())
        for (action in listOf(PitchAction.ball, PitchAction.calledStrike, PitchAction.swingingStrike)) {
            val game = MatchEngine.apply(before, Command("pitch", pitch = action))
            assertEquals(action, game.reopen().attachablePitch())
            val intervening = MatchEngine.apply(game, Command("note", text = "暂停"))
            assertNull(intervening.attachablePitch())
            assertNull(MatchEngine.undo(intervening).attachablePitch())
            assertEquals(action, game.copy(appleSourceID = "a".repeat(64)).attachablePitch())
            assertNull(game.copy(correctionBoundary = game.cursor).attachablePitch())
            assertNull(game.copy(isFinal = true).attachablePitch())
            assertNull(game.copy(pendingDecision = "walkOff").attachablePitch())
            val last = game.journal.last()
            val audited = last.copy(additionalErrors = listOf(ErrorCredit(game.fieldingPositions.getValue(2))))
            assertNull(game.copy(journal = game.journal.dropLast(1) + audited).attachablePitch())
        }
        assertNull(MatchEngine.apply(before, Command("pitch", pitch = PitchAction.foul)).attachablePitch())
        val thirdStrike = (1..3).fold(before) { state, _ ->
            MatchEngine.apply(state, Command("pitch", pitch = PitchAction.calledStrike))
        }
        assertNull(thirdStrike.attachablePitch())
    }

    @Test fun reassigningErrorOnAttachedPitchRetainsSubsequentPitchesAndPriorAudit() {
        val before = seed().play(Outcome.double)
        val pitched = MatchEngine.apply(before, Command("pitch", pitch = PitchAction.calledStrike))
        val original = before.pickoff(pitch = requireNotNull(pitched.attachablePitch())).copy(includesPitch = true)
        val index = pitched.cursor - 1
        val merged = MatchEngine.correct(pitched, index, original, "补入牵制传偏")
        assertNull(merged.attachablePitch())
        val later = MatchEngine.apply(merged, Command("pitch", pitch = PitchAction.ball))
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
        val encoded = AppleBackupEnvelope.inspect(AppleExportPrototype.encode(revised))
        val replayed = AppleReplayPrototype.replay(encoded.snapshot.getValue("games").jsonArray.single().jsonObject)
        assertEquals(revised.situation(), replayed.situation())
        assertEquals(revised.historyRevisions.size, replayed.historyRevisions.size)
        assertEquals(revised.journal[index].command, replayed.journal[index].command)
        val restored = History.commit(replayed, History.revertingDraft(replayed))
        assertEquals(later.situation(), restored.situation())
        assertEquals(later.reportFielding, restored.reportFielding)
    }

    @Test fun removingLastThrowKeepsExplicitPitchAndOriginalPassedBallThroughReplay() {
        val before = seed().play(Outcome.double)
        val pitched = MatchEngine.apply(before, Command("pitch", pitch = PitchAction.ball))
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
        val encoded = AppleBackupEnvelope.inspect(AppleExportPrototype.encode(revised))
        val replayed = AppleReplayPrototype.replay(encoded.snapshot.getValue("games").jsonArray.single().jsonObject)
        assertEquals(revised.situation(), replayed.situation())
        assertEquals(revised.journal.last().command, replayed.journal.last().command)
        assertEquals(revised.reportFielding, replayed.reportFielding)
        assertEquals(revised.pitching, replayed.pitching)
        val legacy = MatchEngine.apply(before, onlyPB.copy(includesPitch = false))
        assertEquals(before.totalPitches, legacy.totalPitches)
        assertEquals(before.balls, legacy.balls)
    }

    @Test fun pitchAttachedToPickoffCanReplaceOnlyANonTerminalPitch() {
        val game = seed().play(Outcome.double)
        val pitch = MatchEngine.apply(game, Command("pitch", pitch = PitchAction.ball))
        val amended = MatchEngine.correct(pitch, pitch.cursor - 1, game.pickoff(), "补入捕手牵制")
        assertEquals(pitch.cursor, amended.cursor)
        assertEquals(pitch.entries.last().id, amended.entries.last().id)
        assertEquals(pitch.totalPitches, amended.totalPitches)
        assertEquals(pitch.balls, amended.balls)
        assertEquals(1, amended.awayRuns)
        assertEquals(game.situation(), amended.entries.last().moundAppearance(amended.journal.last().command, true))
        val standalone = MatchEngine.apply(game, game.pickoff(pitch = null))
        assertNull(standalone.entries.last().moundAppearance(standalone.journal.last().command, true))
        for ((action, count) in listOf(PitchAction.ball to 3, PitchAction.calledStrike to 2)) {
            val full = (1..count).fold(game) { prior, _ -> MatchEngine.apply(prior, Command("pitch", pitch = action)) }
            assertThrows(IllegalArgumentException::class.java) { MatchEngine.apply(full, full.pickoff(pitch = action)) }
        }
    }

    @Test fun bottomHalfDoubleThenRelayAndErrorRetainsEachLeg() {
        val before = MatchEngine.apply(seed(), Command("endHalf"))
        val command = Command("play", outcome = Outcome.double, decisions = MatchEngine.suggested(before, Outcome.double),
            followUps = listOf(
                PlayAction(ActionKind.relay, listOf(AdvanceLeg(0, 2, 3)), listOf(8, 6, 2), 4),
                PlayAction(ActionKind.receivingError, listOf(AdvanceLeg(0, 3, 4)), listOf(6, 5), 3, 5),
            ))
        val after = MatchEngine.apply(before, command)
        assertEquals(1, after.homeRuns)
        assertEquals(1, after.awayErrors)
        assertEquals(2, after.batting.getValue(before.batter.id).totalBases)
        assertEquals(0, after.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(0, after.pitching.getValue(before.pitcher.id).earnedRuns)
        assertEquals(1, after.defense(5).errors)
        assertEquals(command.followUps, after.journal.last().command.followUps)
        verifyReplay(before, after)
    }

    @Test fun handoffCanReplayActionsWithoutTheAndroidGameCache() {
        // Converting to floating Unix seconds before subtracting the Apple epoch
        // used to turn this particular millisecond into 811692800.0009999.
        val at = 1_790_000_000_001L
        val original = seed().copy(isScheduled = true, createdAt = at - 5000, scheduledAt = at - 3000)
        val opening = ScheduleField.opening(original)
        val start = opening.editingView(original.id).copy(createdAt = original.createdAt)
        val before = MatchEngine.apply(start, Command("play", outcome = Outcome.double, at = at - 1))
        val game = MatchEngine.apply(before, before.pickoff().copy(at = at, includesPitch = true))
        val field = opening.withGame(game)
        val payload = ScheduleCheckpoint.document(game, null, field).getValue("payload").jsonObject
        val notice = TeamScheduleNotice(game.home.id, game.id, original.scheduledAt!!, game.away.name, game.home.name,
            "合成球场", false, 1)
        for (document in listOf(payload, JsonObject(payload - "androidScheduleGame"))) {
            val restored = ScheduleCheckpoint.receive(document, notice, field)
            assertEquals(game.situation(), restored.situation())
            assertEquals(game.reportFielding, restored.reportFielding)
            assertEquals(game.journal.last().command, restored.journal.last().command)
            assertEquals(before.situation(), MatchEngine.undo(restored).situation())
        }
    }

    @Test fun handoffPreservesTheUnallocatedTotalAndRejectsAnErasedReviewFlag() {
        val at = 1_790_000_000_001L
        val scheduled = seed().copy(isScheduled = true, createdAt = at - 5000, scheduledAt = at - 3000)
        val opening = ScheduleField.opening(scheduled)
        val start = opening.editingView(scheduled.id).copy(createdAt = scheduled.createdAt)
        val notice = TeamScheduleNotice(start.home.id, start.id, scheduled.scheduledAt!!, start.away.name, start.home.name,
            "合成球场", false, 1)
        fun apply(g: Game, c: Command) = MatchEngine.apply(g, c.copy(at = at + g.cursor * 1000))
        val walk = Command("intentionalWalk")
        val pair = listOf(walk, Command("pitcher", playerID = start.home.players.last().id), walk).fold(start, ::apply)
        val game = apply(pair, Command("adjudication", runnerKind = "catcherInterference",
            decisions = listOf(Decision(pair.bases[1]!!, 2, 4), Decision(pair.bases[0]!!, 1, 4), Decision(pair.batter.id, 0, 2)),
            adjudication = Ruling(plateAppearance = "batterFirst", countsAsAtBat = true,
                battingCredit = "double", runsBattedIn = 2, earnedRuns = 1)))
        val field = opening.withGame(game)
        val payload = ScheduleCheckpoint.document(game, null, field).getValue("payload").jsonObject
        val portable = JsonObject(payload - "androidScheduleGame")
        val state = portable.getValue("state").jsonObject
        val events = state.getValue("scoringEvents").jsonArray
        val award = events.last().jsonObject
        assertEquals("violation", award.getValue("category").jsonPrimitive.content)
        assertTrue(award.getValue("needsReview").jsonPrimitive.boolean)
        assertEquals(2, award.getValue("effectiveScorerIDs").jsonArray.size)
        for (document in listOf(payload, portable)) {
            val result = ScheduleCheckpoint.receive(document, notice, field)
            assertTrue(result.entries.last().needsSplitEarnedReview)
            assertEquals(game.pitching, result.pitching)
            assertEquals(game.journal.last().command, result.journal.last().command)
        }
        for (fieldName in listOf("needsReview", "effectiveScorerIDs", "ballStatus")) {
            val mutated = JsonObject(award + (fieldName to when (fieldName) {
                "needsReview" -> JsonPrimitive(false)
                "effectiveScorerIDs" -> JsonArray(emptyList())
                else -> JsonPrimitive("未知状态")
            }))
            val broken = JsonObject(state + ("scoringEvents" to JsonArray(events.dropLast(1) + mutated)))
            assertThrows(IllegalArgumentException::class.java) {
                ScheduleCheckpoint.receive(JsonObject(portable + ("state" to broken)), notice, field)
            }
        }
    }

    @Test fun replacingAPublishedHomeRunKeepsBothCommandsAndOnlyOneVisibleResult() {
        val at = 1_790_000_000_001L
        val scheduled = seed().copy(isScheduled = true, createdAt = at - 5000, scheduledAt = at - 3000)
        val opening = ScheduleField.opening(scheduled)
        val start = opening.editingView(scheduled.id).copy(createdAt = scheduled.createdAt)
        val notice = TeamScheduleNotice(start.home.id, start.id, scheduled.scheduledAt!!, start.away.name, start.home.name,
            "合成球场", false, 1)
        fun apply(g: Game, c: Command) = MatchEngine.apply(g, c.copy(at = at + g.cursor * 1000))
        val walk = Command("intentionalWalk")
        val pair = listOf(walk, Command("pitcher", playerID = start.home.players.last().id), walk).fold(start, ::apply)
        val homer = apply(pair, Command("play", outcome = Outcome.homeRun))
        val prior = ScheduleCheckpoint.document(homer, null, opening.withGame(homer)).getValue("payload").jsonObject
        val game = apply(homer, Command("adjudication", runnerKind = "catcherInterference",
            decisions = listOf(Decision(pair.bases[1]!!, 2, 4), Decision(pair.bases[0]!!, 1, 4), Decision(pair.batter.id, 0, 2)),
            adjudication = Ruling(previousPlay = "cancel", plateAppearance = "batterFirst", countsAsAtBat = true,
                battingCredit = "double", runsBattedIn = 2, earnedRuns = 1)))
        val field = opening.withGame(game)
        val payload = ScheduleCheckpoint.document(game, prior, field).getValue("payload").jsonObject
        val state = payload.getValue("state").jsonObject
        val ops = state.getValue("historyJournal").jsonObject.getValue("operations").jsonArray
        assertEquals(5, ops.size)
        val events = state.getValue("scoringEvents").jsonArray
        assertEquals(4, events.size)
        assertEquals(4, state.getValue("playLog").jsonArray.size)
        assertEquals(2, events.last().jsonObject.getValue("beforeSituation").jsonObject.getValue("baseRunners").jsonArray.size)
        assertEquals(0, ops.last().jsonObject.getValue("context").jsonObject.getValue("runners").jsonArray.size)
        for (document in listOf(payload, JsonObject(payload - "androidScheduleGame"))) {
            val result = ScheduleCheckpoint.receive(document, notice, field)
            assertEquals(2, result.awayRuns)
            assertEquals(Outcome.homeRun, result.journal[3].command.outcome)
            assertEquals(4, result.entries.size)
            assertEquals(5, result.journal.size)
            assertTrue(result.entries.last().needsSplitEarnedReview)
            assertEquals(game.pitching, result.pitching)
            assertEquals(game.journal.last().command, result.journal.last().command)
        }
    }

    @Test fun handoffRetainsRulingsWhenReplayingOnlyThePortableJournal() {
        val at = 1_790_000_000_001L
        val original = seed().copy(isScheduled = true, createdAt = at - 5000, scheduledAt = at - 3000)
        val opening = ScheduleField.opening(original)
        val start = opening.editingView(original.id).copy(createdAt = original.createdAt)
        val notice = TeamScheduleNotice(start.home.id, start.id, original.scheduledAt!!, start.away.name, start.home.name,
            "合成球场", false, 1)
        val hit = Command("play", outcome = Outcome.single)
        val out = Command("play", outcome = Outcome.flyOut)
        val ball = Command("pitch", pitch = PitchAction.ball)
        fun apply(g: Game, c: Command) = MatchEngine.apply(g, c.copy(at = at + g.cursor * 1000))
        val walk = listOf(hit, hit, hit, ball, ball, ball).fold(start, ::apply)
        val twoOut = listOf(out, out, hit, Command("play", outcome = Outcome.double)).fold(start, ::apply)
        val timing = Command("play", outcome = Outcome.single, decisions = listOf(
            Decision(twoOut.bases[2]!!, 3, 4, scoredBeforeThirdOut = true),
            Decision(twoOut.bases[1]!!, 2, 4, scoredBeforeThirdOut = false), Decision(twoOut.batter.id, 0, 1)),
            timingRunCounts = true, playRuling = PlayRuling(thirdOut = "tag"),
            followUps = listOf(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 4), 2)))
        for (game in listOf(apply(walk, ball.copy(playRuling = PlayRuling(pitchCase = "fourthBallWP",
            pitchAdvances = listOf(2, 4)))), apply(twoOut, timing))) {
            val field = opening.withGame(game)
            val payload = ScheduleCheckpoint.document(game, null, field).getValue("payload").jsonObject
            val copy = game.copy(entries = game.entries.dropLast(1) + game.entries.last().copy(playRuling = null))
            val broken = JsonObject(payload + ("androidScheduleGame" to GameJson.encodeToJsonElement(copy)))
            assertThrows(IllegalArgumentException::class.java) { ScheduleCheckpoint.receive(broken, notice, field) }
            val state = payload.getValue("state").jsonObject
            val events = state.getValue("scoringEvents").jsonArray
            val unknown = JsonObject(events.last().jsonObject + ("playRuling" to buildJsonObject { put("thirdOut", "future") }))
            val bad = JsonObject(state + ("scoringEvents" to JsonArray(events.dropLast(1) + unknown)))
            assertThrows(IllegalArgumentException::class.java) {
                ScheduleCheckpoint.receive(JsonObject(payload + ("state" to bad)), notice, field)
            }
            for (document in listOf(payload, JsonObject(payload - "androidScheduleGame"))) {
                val restored = ScheduleCheckpoint.receive(document, notice, field)
                assertEquals(game.situation(), restored.situation())
                assertEquals(game.pitching, restored.pitching)
                assertEquals(game.journal.last().command, restored.journal.last().command)
                assertEquals(game.entries.last().playRuling, restored.entries.last().playRuling)
                assertEquals(game.entries.last().decisions, restored.entries.last().decisions)
            }
        }
    }

    @Test fun swiftHistoryReplaysOriginalDecisionsWithFollowUpsAndAnOptionalPitch() {
        val empty = seed()
        val second = empty.play(Outcome.double)
        for ((before, input) in listOf(
            empty to empty.single(misplay(AdvanceLeg(0, 1, 3))),
            second to second.loose(passed = false),
            second to second.pickoff().copy(includesPitch = true),
        )) {
            val finished = MatchEngine.apply(before, input)
            val encoded = AppleBackupEnvelope.inspect(AppleExportPrototype.encode(finished))
            val stored = encoded.snapshot.getValue("games").jsonArray.single().jsonObject
            val state = stored.getValue("state").jsonObject
            val journal = state.getValue("historyJournal").jsonObject
            val operations = journal.getValue("operations").jsonArray
            // Swift writes the initial decision in the command, then adds the route and pitch as siblings.
            val operation = operations.last().jsonObject
            val initial = input.copy(followUps = emptyList(), includesPitch = false, pitch = null)
            val action = AppleHistoryCommandCodec.encodeAction(initial, before, finished, input.decisions!!)
            val fields = buildJsonObject {
                put("command", action)
                put("followUps", GameJson.encodeToJsonElement(input.followUps))
                input.pitch?.let { put("runnerPitch", it.title) }
            }
            fun replay(details: JsonObject): Game {
                val ops = JsonArray(operations.dropLast(1) + JsonObject(operation + details))
                val source = JsonObject(journal + ("operations" to ops))
                val body = JsonObject(state + ("historyJournal" to source))
                return AppleReplayPrototype.replay(JsonObject(stored + ("state" to body)))
            }
            val restored = replay(fields)
            assertEquals(finished.situation(), restored.situation())
            assertEquals(input.followUps, restored.journal.last().command.followUps)
            assertEquals(input.pitch, restored.journal.last().command.pitch)
            assertEquals(finished.pitching, restored.pitching)
            assertEquals(finished.reportFielding, restored.reportFielding)
            val responsible = if (input.kind == "runner") setOf(second.bases[1]!!) else emptySet()
            assertEquals(responsible, restored.unearnedRunnerIDs)
            assertThrows(IllegalArgumentException::class.java) {
                replay(JsonObject(fields - "followUps"))
            }
        }
    }

    /** Kotlin encoder and decoder only. These synthetic examples are inputs for later native iOS checks. */
    @Test fun prototypeSnapshotsAndSyntheticCasesKeepOriginalAndFinalDecisions() {
        val start = 1_790_000_000_001L
        val initial = seed().copy(createdAt = start, updatedAt = start)
        fun Game.step(command: Command) = MatchEngine.apply(this, command.copy(at = start + (cursor + 1) * 1_000),
            uuid("play-$cursor"))
        val first = initial.step(Command("play", outcome = Outcome.single))
        val second = initial.step(Command("play", outcome = Outcome.double))
        val corners = first.step(Command("play", outcome = Outcome.double))
        val error = misplay(AdvanceLeg(2, 3, 4), AdvanceLeg(0, 1, 2))
        val fixtures = linkedMapOf(
            "A1" to (second to second.loose()),
            "A2" to (second to second.loose().copy(followUps = listOf(second.loose().followUps.single()
                .copy(kind = ActionKind.receivingError, errorPosition = 5)))),
            "B" to (initial to initial.single(misplay(AdvanceLeg(0, 1, 3)))),
            "C01" to (second to second.loose(passed = false).copy(pitch = PitchAction.ball)),
            "C04" to (first to Command("runner", runnerKind = "stolenBase",
                decisions = MatchEngine.suggestedRunner(first, "stolenBase"),
                followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(1, 2, 3)), listOf(2, 6), 2, 2)))),
            "C06b" to (second to second.pickoff().copy(includesPitch = true)),
            "C07-relay" to (first to first.single(PlayAction(ActionKind.relay, listOf(AdvanceLeg(0, 1, 2)), listOf(9, 5), 3))
                .copy(decisions = listOf(Decision(first.bases[0]!!, 1, 3), Decision(first.batter.id, 0, 1)))),
            "C07-tag" to (initial to initial.single(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 6), 2))),
            "C08-one" to (corners to corners.single(error)),
            "C08-two" to (corners to corners.single(error,
                PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(0, 2, 3)), listOf(9, 5), 3, 9))),
        )
        val compact = Json { encodeDefaults = false; prettyPrint = true }
        val cases = buildJsonArray {
            for ((label, input) in fixtures) {
                val (before, command) = input
                val game = before.step(command)
                val bytes = AppleExportPrototype.encode(game)
                val stored = AppleBackupEnvelope.inspect(bytes).snapshot.getValue("games").jsonArray.single().jsonObject
                val replay = AppleReplayPrototype.replay(stored)
                assertEquals(label, game.situation(), replay.situation())
                assertEquals(label, game.journal.last().command, replay.journal.last().command)
                assertEquals(label, game.reportFielding, replay.reportFielding)
                assertEquals(label, game.entries.last().followUps, replay.entries.last().followUps)
                add(buildJsonObject {
                    put("case", label)
                    put("before", compact.encodeToJsonElement(before.situation()))
                    put("batterID", before.batter.id)
                    put("setup", compact.encodeToJsonElement(before.journal.map { it.command.copy(at = 0) }))
                    put("command", compact.encodeToJsonElement(command))
                    put("expected", buildJsonObject {
                        put("after", compact.encodeToJsonElement(game.situation()))
                        put("pitchDelta", game.totalPitches - before.totalPitches)
                        put("runDelta", game.awayRuns - before.awayRuns)
                        put("errorDelta", game.homeErrors - before.homeErrors)
                        put("hitDelta", game.awayHits - before.awayHits)
                        put("rbiDelta", game.batting.values.sumOf { it.runsBattedIn } - before.batting.values.sumOf { it.runsBattedIn })
                        put("defense", compact.encodeToJsonElement(game.reportFielding))
                        put("pitching", compact.encodeToJsonElement(game.pitching))
                        put("batting", compact.encodeToJsonElement(game.batting))
                        put("finalDecisions", compact.encodeToJsonElement(game.entries.last().decisions))
                        put("text", game.entries.last().text)
                    })
                })
            }
        }
        System.getProperty("wire.output")?.let { base ->
            val output = File(File(base).parentFile.parentFile, "0.9.0")
            output.mkdirs()
            val catalog = buildJsonObject {
                put("source", "Android 0.9.0 synthetic cases, Kotlin only")
                put("home", compact.encodeToJsonElement(initial.home))
                put("away", compact.encodeToJsonElement(initial.away))
                put("cases", cases)
            }
            File(output, "same-play-cases.json").writeText(compact.encodeToString(catalog))
        }
    }
}
