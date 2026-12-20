package cc.baseballmaster.scoring.rules

import kotlin.test.*

/** In-memory coverage ported from Android HalfInningRunsTest. */
class EarnedRunReconstructionTest {
    private fun start(): Game {
        fun team(id: String) = Team(id, id, (1..12).map { Player("$id-$it", "球员$it", "$it") })
        return MatchFactory.create("earned", team("home"), team("away"), Rules())
    }

    private fun Game.submit(c: Command) = MatchEngine.apply(this, c)
    private fun Game.hit(vararg outcomes: Outcome) = outcomes.fold(this) { g, o -> g.submit(Command("play", outcome = o)) }
    private fun Game.er(id: String = pitcher.id) = pitching.getValue(id).earnedRuns
    private fun Game.reopen() = GameJson.decodeFromString<Game>(GameJson.encodeToString(this))
    private fun Game.relieve() = submit(Command("pitcher", playerID = home.players.last().id))
    private fun Game.misplay(to: Int) = submit(Command(
        "play", outcome = Outcome.single, decisions = MatchEngine.suggested(this, Outcome.single),
        followUps = listOf(PlayAction(ActionKind.fieldingError, listOf(AdvanceLeg(0, 1, to)), errorPosition = 9)),
    ))

    private fun Game.play(outcome: Outcome, vararg paths: Pair<Int, Int>) = submit(Command("play",
        outcome = outcome, decisions = paths.map { (from, to) ->
            Decision(if (from == 0) batter.id else bases[from - 1]!!, from, to)
        }))

    private fun Game.forcedAtThird() = play(Outcome.fieldersChoice, 2 to -1, 1 to 2, 0 to 1)

    private fun Game.automaticRunner() = copy(rules = rules.copy(innings = 1))
        .submit(Command("endHalf")).submit(Command("endHalf")).submit(Command("decision", flag = false))
        .submit(Command("extraInning", flag = true))
        .let { it.submit(Command("placeTB", playerID = it.eligibleTiebreakRunners.first().id, position = 2)) }

    private fun Game.withManualEarned(count: Int): CorrectionDraft {
        val draft = History.draft(this)
        val record = draft.records.last().copy(edited = true, statisticsRuling = StatisticsRuling(
            batting.getValue(entries.last().batterID!!).runsBattedIn, mapOf(pitcher.id to count),
        ))
        return draft.copy(records = draft.records.dropLast(1) + record, reason = "核对本次自责分")
    }

    private fun roundTrip(g: Game) {
        val redone = MatchEngine.redo(MatchEngine.undo(g.reopen()).reopen())
        assertEquals(g.entries, redone.entries)
        assertEquals(g.situation(), redone.situation())
        assertEquals(g.pitching, redone.pitching)
        assertEquals(g.batting, redone.batting)
    }

    @Test
    fun missingThirdOutDoesNotForgiveTheRelieverAndAnActualOutIsNotChargedTwice() {
        val withError = start().hit(Outcome.flyOut, Outcome.flyOut, Outcome.error)
        val continued = withError.hit(Outcome.homeRun, Outcome.homeRun)
        assertEquals(3, continued.awayRuns)
        assertEquals(0, continued.er())
        roundTrip(continued)
        val relieved = withError.relieve().hit(Outcome.homeRun)
        assertEquals(0, relieved.er(withError.pitcher.id))
        assertEquals(1, relieved.pitching.getValue(withError.pitcher.id).runs)
        assertEquals(1, relieved.er())
        roundTrip(relieved)
        val actual = start().hit(Outcome.error).submit(Command("runner", runnerKind = "pickoff"))
            .hit(Outcome.flyOut, Outcome.homeRun)
        assertEquals(2, actual.outs)
        assertEquals(1, actual.er())
        roundTrip(actual)
    }

    @Test
    fun passedBallIsRemovedAndWildPitchRemainsInTheCleanInning() {
        for (kind in listOf("passedBall", "wildPitch")) {
            val g = start().hit(Outcome.triple).submit(Command("runner", runnerKind = kind))
            assertEquals(1, g.awayRuns)
            assertEquals(if (kind == "passedBall") 0 else 1, g.er())
            val later = g.hit(Outcome.homeRun)
            assertEquals(2, later.er())
            roundTrip(later)
        }
        val one = start().hit(Outcome.double).submit(Command("runner", runnerKind = "passedBall"))
            .hit(Outcome.single)
        assertEquals(1, one.awayRuns)
        assertEquals(0, one.er())
        assertTrue(one.entries.last().reviewNote.orEmpty().contains("自责分待复核"))
        val certain = one.hit(Outcome.triple)
        assertEquals(2, certain.er())
        assertNull(certain.entries[2].reviewNote)
        roundTrip(certain)
    }

    @Test
    fun errorAdvanceIsNotPermanentAndAConclusiveLaterPlayCanRescueAnEarlierRun() {
        val bases = start().misplay(3)
        assertEquals(2, bases.hit(Outcome.homeRun).er())
        val early = start().misplay(4)
        assertEquals(1, early.awayRuns)
        assertEquals(0, early.er())
        val triple = early.hit(Outcome.triple)
        assertEquals(1, triple.er())
        assertEquals(1, triple.awayRuns)
        val homeRun = early.relieve().hit(Outcome.homeRun)
        assertEquals(1, homeRun.er(early.pitcher.id))
        assertEquals(1, homeRun.er())
        assertEquals(2, homeRun.awayRuns)
        assertEquals(1, homeRun.batting.getValue(early.batter.id).runsBattedIn)
        roundTrip(homeRun)
        val walks = (1..3).fold(early) { g, _ -> g.submit(Command("intentionalWalk")) }
        assertEquals(1, walks.awayRuns)
        assertEquals(1, walks.er())
        roundTrip(walks)
    }

    @Test
    fun originalPitcherRetainsHisInheritedLiabilityAfterPinchRunnerAndChoice() {
        val g = start().hit(Outcome.single).relieve()
        val runner = g.away.players.last().id
        val replacement = g.submit(Command("pinchRunner", playerID = runner, position = 1))
        val hr = replacement.hit(Outcome.homeRun)
        assertEquals(1, hr.er(g.home.players.first().id))
        assertEquals(1, hr.er())
        assertEquals(1, hr.batting.getValue(runner).runs)
        roundTrip(hr)

        // OBR 9.16(g), example 3. The inherited runner is forced out at home.
        // The starter owns the surviving lead runner, not the newest batter.
        val first = start().hit(Outcome.single)
        val second = first.relieve()
        val joined = second.submit(Command("play", outcome = Outcome.single, decisions = listOf(
            Decision(second.bases[0]!!, 1, 3), Decision(second.batter.id, 0, 1),
        )))
        val choice = joined.submit(Command("play", outcome = Outcome.fieldersChoice, decisions = listOf(
            Decision(joined.bases[2]!!, 3, -1), Decision(joined.bases[0]!!, 1, 2), Decision(joined.batter.id, 0, 1),
        )))
        assertEquals(first.pitcher.id, choice.runnerPitcherIDs[choice.bases[1]!!])
        assertEquals(second.pitcher.id, choice.runnerPitcherIDs[choice.bases[0]!!])
        val result = choice.submit(Command("play", outcome = Outcome.single, decisions = listOf(
            Decision(choice.bases[1]!!, 2, 4), Decision(choice.bases[0]!!, 1, 2), Decision(choice.batter.id, 0, 1),
        )))
        assertEquals(1, result.er(first.pitcher.id))
        assertEquals(0, result.er())
        roundTrip(result)
    }

    @Test
    fun inheritedChargesFollowTheOrderOfSurvivingRunnersAcrossSuccessiveForces() {
        val first = start().submit(Command("intentionalWalk"))
        val second = first.relieve()
        val starter = first.pitcher.id
        val reliever = second.pitcher.id
        // 9.16(g) examples 1 and 2. The second case replaces the inherited runner.
        for (g in listOf(second, second.hit(Outcome.fieldersChoice))) {
            val result = g.play(Outcome.groundOut, 1 to 2, 0 to -1)
                .play(Outcome.single, 2 to 4, 0 to 1)
            assertEquals(1, result.er(starter))
            assertEquals(0, result.er(reliever))
            roundTrip(result)
        }

        val pair = second.submit(Command("intentionalWalk"))
        // Example 4. The pickoff is independent of the batter.
        val picked = pair.hit(Outcome.flyOut).submit(Command("runner", runnerKind = "pickoff", decisions = listOf(
            Decision(pair.bases[1]!!, 2, -1), Decision(pair.bases[0]!!, 1, 0),
        ))).play(Outcome.double, 1 to 4, 0 to 2)
        assertEquals(0, picked.er(starter))
        assertEquals(1, picked.er(reliever))
        roundTrip(picked)
        // Example 5. The original two liabilities survive two force plays at third.
        val third = pair.submit(Command("pitcher", playerID = pair.home.players[10].id))
        val chain = third.forcedAtThird().forcedAtThird().hit(Outcome.homeRun)
        for (id in listOf(starter, reliever, chain.pitcher.id)) {
            assertEquals(1, chain.er(id))
            assertEquals(1, chain.pitching.getValue(id).runs)
        }
        roundTrip(chain)
        // Example 6. A runner forced out at the plate leaves two different owners.
        val loaded = pair.hit(Outcome.single)
            .play(Outcome.fieldersChoice, 3 to -1, 2 to 3, 1 to 2, 0 to 1)
            .play(Outcome.single, 3 to 4, 2 to 4, 1 to 2, 0 to 1)
        assertEquals(1, loaded.er(starter))
        assertEquals(1, loaded.er(reliever))
        roundTrip(loaded)
        // Example 7. A hit with an out on the throw is not a fielder's choice.
        val tagged = second.play(Outcome.single, 1 to -1, 0 to 2)
            .play(Outcome.single, 2 to 4, 0 to 1)
        assertEquals(0, tagged.er(starter))
        assertEquals(1, tagged.er(reliever))
        roundTrip(tagged)
    }

    @Test
    fun pitcherChangingDuringAnAppearanceTransfersOnlyQualifyingWalkCounts() {
        for (balls in 0..3) for (strikes in 0..2) {
            val before = start()
            val count = (1..balls).fold(before) { g, _ -> g.submit(Command("pitch", pitch = PitchAction.ball)) }
            val changed = (1..strikes).fold(count) { g, _ ->
                g.submit(Command("pitch", pitch = PitchAction.calledStrike))
            }.relieve()
            val starterOwns = balls == 3 || balls == 2 && strikes < 2
            val walk = (balls until 4).fold(changed) { g, _ -> g.submit(Command("pitch", pitch = PitchAction.ball)) }
            val game = walk.hit(Outcome.homeRun)
            val starter = game.pitching[before.pitcher.id] ?: PitchingLine()
            assertEquals(if (starterOwns) 1 else 0, starter.walks)
            assertEquals(starter.walks, starter.earnedRuns)
            assertEquals(2 - starter.earnedRuns, game.er())
            val instead = changed.hit(Outcome.single, Outcome.homeRun)
            assertEquals(2, instead.er())
            roundTrip(game)
        }
    }

    @Test
    fun manualBalkChargesThePitcherWhoAllowedTheInheritedRunner() {
        val first = start().hit(Outcome.triple)
        val changed = first.relieve()
        val ruling = Command("adjudication", runnerKind = "balk",
            decisions = listOf(Decision(first.bases[2]!!, 3, 4)), adjudication = Ruling(earnedRuns = 1))
        val game = changed.submit(ruling)
        assertEquals(1, game.awayRuns)
        assertEquals(1, game.pitching.getValue(first.pitcher.id).runs)
        assertEquals(1, game.er(first.pitcher.id))
        val reliever = game.pitching[changed.pitcher.id] ?: PitchingLine()
        assertEquals(0, reliever.runs)
        assertEquals(0, reliever.earnedRuns)
        roundTrip(game)
        val legacy = MatchEngine.apply(changed, ruling, preserveVersion = true)
        assertEquals(0, legacy.er(first.pitcher.id))
        assertEquals(1, legacy.er(changed.pitcher.id))
        roundTrip(legacy)
    }

    @Test
    fun manualAwardsKeepBothOwnersAndSkipAutomaticRunners() {
        val first = start().hit(Outcome.triple)
        val both = first.relieve().play(Outcome.single, 3 to 0, 0 to 1)
        fun ruling(count: Int) = Command("adjudication", runnerKind = "obstruction",
            decisions = listOf(Decision(both.bases[0]!!, 1, 4), Decision(both.bases[2]!!, 3, 4)),
            adjudication = Ruling(earnedRuns = count))
        for (count in 0..2) {
            val game = both.submit(ruling(count)).reopen()
            assertEquals(2, game.awayRuns)
            for (owner in listOf(first.pitcher.id, both.pitcher.id)) {
                assertEquals(1, game.pitching.getValue(owner).runs)
                assertEquals(if (count == 2) 1 else 0, game.er(owner))
            }
            assertEquals(count == 1, game.entries.last().needsReview)
            assertEquals(count, game.journal.last().command.adjudication?.earnedRuns)
            roundTrip(game)
        }
        val legacy = MatchEngine.apply(both, ruling(1), preserveVersion = true)
        assertFalse(legacy.entries.last().needsReview)
        assertEquals(0, legacy.er(first.pitcher.id))
        assertEquals(1, legacy.er(both.pitcher.id))
        roundTrip(legacy)

        val automatic = start().automaticRunner()
        val after = automatic.relieve().play(Outcome.single, 2 to 3, 0 to 1)
        fun award(earned: Int) = Command("adjudication", runnerKind = "obstruction",
            decisions = listOf(Decision(after.bases[2]!!, 3, 4), Decision(after.bases[0]!!, 1, 4)),
            adjudication = Ruling(earnedRuns = earned))
        assertFailsWith<IllegalArgumentException> { after.submit(award(2)) }
        val game = after.submit(award(1))
        assertEquals(2, game.awayRuns)
        assertEquals(mapOf(automatic.pitcher.id to 0, after.pitcher.id to 1), game.entries.last().earnedReviewLimits)
        assertFalse(game.entries.last().needsReview)
        assertEquals(0, game.er(automatic.pitcher.id))
        assertEquals(1, game.er(after.pitcher.id))
        val draft = History.draft(game)
        val invalid = draft.records.last().copy(edited = true, statisticsRuling = StatisticsRuling(
            0, mapOf(automatic.pitcher.id to 1, after.pitcher.id to 0),
        ))
        assertFalse(History.preview(game, draft.copy(records = draft.records.dropLast(1) + invalid)).canSave)
        roundTrip(game)
    }

    @Test
    fun manualTotalIsCappedAgainAfterTheHalfInningRunLimitSelectsTheActualScorers() {
        for (automatic in listOf(false, true)) {
            val limited = start().copy(rules = Rules(halfRunLimit = 1))
            val first = if (automatic) limited.automaticRunner() else limited.hit(Outcome.double)
            val both = first.relieve().submit(Command("intentionalWalk"))
            val total = if (automatic) 1 else 2
            val game = both.submit(Command("adjudication", runnerKind = "obstruction",
                decisions = listOf(Decision(both.bases[1]!!, 2, 4), Decision(both.bases[0]!!, 1, 4)),
                adjudication = Ruling(earnedRuns = total)))
            assertEquals("runLimit", game.pendingDecision)
            assertEquals(1, game.awayRuns)
            assertEquals(total, game.journal.last().command.adjudication?.earnedRuns)
            assertEquals(1, game.pitching.getValue(first.pitcher.id).runs)
            assertEquals(if (automatic) 0 else 1, game.er(first.pitcher.id))
            assertEquals(0, game.pitching.getValue(both.pitcher.id).runs)
            assertEquals(0, game.er(both.pitcher.id))
            assertFalse(game.entries.last().needsReview)
            roundTrip(game)
        }
    }

    @Test
    fun manualDoubleKeepsPartialTotalPendingUntilPitcherReviewAndRestoresItOnRevert() {
        checkManualDoubleReview(cancelHomer = false, isFinal = true)
    }

    @Test
    fun replacingHomerUsesRestoredBatterAndPitchersButRetainsOriginalJournalContext() {
        checkManualDoubleReview(cancelHomer = true, isFinal = true)
    }

    @Test
    fun reviewingPitcherChargesStillLeavesAnUnconfirmedRulingOpen() {
        checkManualDoubleReview(cancelHomer = true, isFinal = false)
    }

    private fun checkManualDoubleReview(cancelHomer: Boolean, isFinal: Boolean) {
        val first = start().submit(Command("intentionalWalk"))
        val pair = first.relieve().submit(Command("intentionalWalk"))
        val starter = first.pitcher.id
        val reliever = pair.pitcher.id
        val before = if (cancelHomer) pair.hit(Outcome.homeRun) else pair
        val pending = before.submit(Command("adjudication", runnerKind = "catcherInterference",
            decisions = listOf(Decision(pair.bases[1]!!, 2, 4), Decision(pair.bases[0]!!, 1, 4),
                Decision(pair.batter.id, 0, 2)),
            adjudication = Ruling(previousPlay = if (cancelHomer) "cancel" else "notApplicable",
                isFinal = isFinal, plateAppearance = "batterFirst", countsAsAtBat = true,
                battingCredit = "double", runsBattedIn = 2, earnedRuns = 1))).reopen()
        val original = pending.journal.last()
        val event = pending.entries.last()
        assertEquals(1, original.command.earnedRunVersion)
        assertEquals(1, original.command.adjudication?.earnedRuns)
        assertNull(original.statisticsRuling)
        assertEquals(HistoryContext.capture(before), original.context)
        assertEquals(before.batter.id, original.batterID)
        assertEquals(before.bases, original.bases)
        assertEquals(pair.batter.id, event.batterID)
        assertEquals(pair.bases, event.before?.bases)
        if (cancelHomer) {
            assertEquals(3, before.awayRuns)
            assertEquals(before.journal, pending.journal.dropLast(1))
            assertFalse(pending.entries.any { it.id == before.entries.last().id })
            val undone = MatchEngine.undo(pending)
            assertEquals(before.pitching, undone.pitching)
            assertEquals(before.batting, undone.batting)
            assertEquals(3, undone.awayRuns)
        }
        assertTrue(event.needsSplitEarnedReview)
        assertEquals(2, pending.awayRuns)
        assertEquals(1, pending.batting.getValue(pair.batter.id).doubles)
        assertEquals(2, pending.batting.getValue(pair.batter.id).runsBattedIn)
        assertEquals(mapOf(starter to 1, reliever to 1), event.earnedReviewLimits)
        assertTrue(event.needsReview)
        assertTrue(event.reviewNote.orEmpty().contains("自责分"))
        assertEquals(0, pending.er(starter))
        assertEquals(0, pending.er(reliever))
        assertFailsWith<IllegalArgumentException> {
            pending.submit(Command("review", eventID = event.id, text = "未分配"))
        }
        roundTrip(pending)

        val later = pending.submit(Command("pitch", pitch = PitchAction.ball)).reopen()
        val draft = History.draft(later)
        fun split(earned: Map<String, Int>) = draft.copy(reason = "逐投手复核自责分", records = draft.records.map {
            if (it.id != original.id) it else it.copy(edited = true, statisticsRuling = StatisticsRuling(2, earned))
        })
        for (n in 0..1) {
            assertFalse(History.preview(later, split(mapOf(starter to n, reliever to n))).canSave)
        }
        for (earned in listOf(mapOf(starter to 1, reliever to 0), mapOf(reliever to 1))) {
            val allocation = split(earned)
            val preview = History.preview(later, allocation)
            assertTrue(preview.canSave, preview.conflict)
            val saved = History.commit(later, allocation).reopen()
            assertEquals(later.journal, saved.historyRevisions.last().previousRecords)
            for (game in listOf(preview.game!!, saved)) {
                val record = game.journal.single { it.id == original.id }
                assertEquals(original.copy(edited = true, statisticsRuling = StatisticsRuling(2, earned)), record)
                val reviewed = game.entries.single { it.id == event.id }
                assertFalse(reviewed.needsEarnedRunReview)
                assertEquals(!isFinal, reviewed.needsReview)
                if (!isFinal) assertTrue(reviewed.reviewNote.orEmpty().contains("裁判宣判待确认"))
                assertEquals(2, game.awayRuns)
                assertEquals(pending.batting, game.batting)
                assertEquals(1, game.pitching.getValue(starter).runs)
                assertEquals(1, game.pitching.getValue(reliever).runs)
                assertEquals(1, game.balls)
                assertEquals(earned[starter] ?: 0, game.er(starter))
                assertEquals(earned[reliever] ?: 0, game.er(reliever))
            }
            val continued = saved.submit(Command("pitch", pitch = PitchAction.calledStrike))
            assertEquals(!isFinal, continued.entries.single { it.id == event.id }.needsReview)
            roundTrip(continued)
            val reverted = History.commit(continued, History.revertingDraft(continued)).reopen()
            assertEquals(original, reverted.journal.single { it.id == original.id })
            assertEquals(event, reverted.entries.single { it.id == event.id })
            assertEquals(2, reverted.awayRuns)
            assertEquals(pending.batting, reverted.batting)
            assertEquals(0, reverted.er(starter))
            assertEquals(0, reverted.er(reliever))
            assertEquals(1, reverted.balls)
            assertEquals(1, reverted.strikes)
        }
    }

    @Test
    fun manualHomeRunDecisionOnlyOverridesItsOwnRunAndCannotEarnTheAutomaticRunner() {
        val game = start().hit(Outcome.triple).submit(Command("runner", runnerKind = "passedBall"))
            .hit(Outcome.homeRun)
        for (count in 0..1) {
            val revised = History.commit(game, game.withManualEarned(count)).reopen()
            assertEquals(2, revised.awayRuns)
            assertEquals(1 + count, revised.er())
            val later = revised.hit(Outcome.homeRun)
            assertEquals(2 + count, later.er())
            roundTrip(later)
        }
        val tb = start().automaticRunner().hit(Outcome.homeRun)
        assertEquals(mapOf(tb.pitcher.id to 2), tb.entries.last().earnedReviewPitchers)
        assertEquals(mapOf(tb.pitcher.id to 1), tb.entries.last().earnedReviewLimits)
        assertFalse(History.preview(tb, tb.withManualEarned(2)).canSave)
        assertEquals(1, History.commit(tb, tb.withManualEarned(1)).er())
    }

    @Test
    fun revisingTheMisplayAndRevertingItRebuildsLaterRunsAndPitcherCharges() {
        val before = start().hit(Outcome.single, Outcome.double)
        val original = Command("play", outcome = Outcome.single, decisions = MatchEngine.suggested(before, Outcome.single),
            followUps = listOf(PlayAction(ActionKind.fieldingError,
                listOf(AdvanceLeg(2, 3, 4), AdvanceLeg(0, 1, 2)), errorPosition = 9)))
        val play = before.submit(original)
        val next = play.relieve().hit(Outcome.homeRun)
        val corrected = MatchEngine.correct(next, before.cursor, original.copy(followUps = emptyList()), "正常处理").reopen()
        assertEquals(0, corrected.homeErrors)
        assertEquals(4, corrected.awayRuns)
        assertEquals(3, corrected.er(before.pitcher.id))
        assertEquals(1, corrected.er())
        assertEquals(3, corrected.batting.getValue(next.entries.last().batterID!!).runsBattedIn)
        val reverted = History.commit(corrected, History.revertingDraft(corrected))
        assertEquals(next.pitching, reverted.pitching)
        assertEquals(next.batting, reverted.batting)
        assertEquals(next.fielding, reverted.fielding)
        assertEquals(1, reverted.homeErrors)
    }

    @Test
    fun missedStrikeoutAndInterferenceAreDifferentWithTwoOuts() {
        val two = start().hit(Outcome.groundOut, Outcome.flyOut)
        val strikes = (1..2).fold(two) { state, _ -> state.submit(Command("pitch", pitch = PitchAction.calledStrike)) }
        for ((pitch, earned) in mapOf("thirdStrikeWP" to 2, "thirdStrikePB" to 0,
            "thirdStrikeThrowError" to 0, "thirdStrikeCatchError" to 0)) {
            val error = when (pitch) { "thirdStrikeThrowError" -> 2; "thirdStrikeCatchError" -> 3; else -> null }
            val route = when (error) { 2 -> listOf(2); 3 -> listOf(2, 3); else -> null }
            val result = strikes.submit(Command("droppedThirdStrike", decisions = listOf(Decision(strikes.batter.id, 0, 1)),
                playRuling = PlayRuling(pitchCase = pitch, pitchRoute = route, pitchErrorPosition = error))).hit(Outcome.homeRun)
            assertEquals(2, result.awayRuns)
            assertEquals(earned, result.er(), pitch)
            roundTrip(result)
        }
        val interference = two.submit(Command("play", outcome = Outcome.flyOut,
            playRuling = PlayRuling(battingCall = "interferenceAward"))).hit(Outcome.homeRun)
        assertEquals(2, interference.awayRuns)
        assertEquals(1, interference.er())
        roundTrip(interference)
    }

    @Test
    fun c12AutomaticPlayAndRetainedHitStayEarnedInPreviewCommitAndReopen() {
        val g = start()
        val batter = g.batter.id
        val first = listOf(Decision(batter, 0, 1))
        val original = g.submit(Command("violation", runnerKind = "catcherInterference")).hit(Outcome.homeRun)
        for (hit in listOf(
            Command("play", outcome = Outcome.single, decisions = first,
                playRuling = PlayRuling(battingCall = "interferenceAward", battingError = 2)),
            Command("adjudication", runnerKind = "catcherInterference", decisions = first,
                adjudication = Ruling(plateAppearance = "batterFirst", countsAsAtBat = true, battingCredit = "single")),
        )) {
            val accepted = g.submit(hit)
            assertFalse(batter in accepted.unearnedRunnerIDs)
            if (hit.kind == "play") {
                assertEquals("interferencePlay", accepted.journal.first().command.playRuling?.battingCall)
                assertNull(accepted.entries.first().playRuling?.battingError)
            }
            val draft = History.draft(original)
            val revised = draft.copy(records = listOf(draft.records.first().copy(
                command = hit.copy(at = draft.records.first().command.at), edited = true,
            )) + draft.records.drop(1), reason = "全员合法推进，保留一垒安打")
            val preview = History.preview(original, revised)
            assertTrue(preview.canSave, preview.conflict)
            val committed = History.commit(original, revised)
            for (game in listOf(accepted.hit(Outcome.homeRun), preview.game!!, committed, committed.reopen())) {
                assertEquals(2, game.awayRuns)
                assertEquals(2, game.er())
                assertEquals(1, game.batting.getValue(batter).hits)
                assertEquals(0, game.homeErrors)
            }
            roundTrip(committed.reopen().submit(Command("pitch", pitch = PitchAction.ball)))
        }
    }

    @Test
    fun c12AwardedFirstStaysUnearnedWithOrWithoutAnEntireHalfOfHistory() {
        for (incomplete in listOf(false, true)) {
            val g = start().copy(outs = if (incomplete) 1 else 0, incompletePrefix = incomplete)
            for (cmd in listOf(
                Command("violation", runnerKind = "catcherInterference"),
                Command("adjudication", runnerKind = "catcherInterference",
                    decisions = listOf(Decision(g.batter.id, 0, 1)), adjudication = Ruling(plateAppearance = "batterFirst")),
                Command("play", outcome = Outcome.flyOut, playRuling = PlayRuling(battingCall = "interferenceAward")),
            )) {
                val awarded = g.submit(cmd)
                assertTrue(g.batter.id in awarded.unearnedRunnerIDs)
                val scored = awarded.reopen().hit(Outcome.homeRun)
                assertEquals(2, scored.awayRuns)
                assertEquals(1, scored.er())
                assertEquals(incomplete, scored.entries.last().needsEarnedRunReview)
                roundTrip(scored)
            }
        }
    }

    @Test
    fun droppedDoublePlayAndSacrificeErrorSupplyOnlyTheMissedOut() {
        val one = start().hit(Outcome.flyOut, Outcome.single)
        for (drop in listOf(false, true)) {
            val result = one.submit(Command("play", outcome = Outcome.fieldersChoice,
                playRuling = PlayRuling(battingCall = if (drop) "doublePlayDrop" else "doublePlayWide",
                    battingRoute = listOf(6, 4, 3), battingError = if (drop) 3 else null))).hit(Outcome.homeRun)
            assertEquals(2, result.outs)
            assertEquals(if (drop) 0 else 2, result.er())
            roundTrip(result)
        }
        val sacrifice = one.submit(Command("play", outcome = Outcome.sacrificeBunt, decisions = listOf(
            Decision(one.bases[0]!!, 1, 2), Decision(one.batter.id, 0, 1),
        ), playRuling = PlayRuling(battingCall = "sacrificeError", battingError = 1))).hit(Outcome.homeRun)
        assertEquals(3, sacrifice.awayRuns)
        assertEquals(2, sacrifice.er())
        roundTrip(sacrifice)
    }

    @Test
    fun automaticRunnerAndExplicitStatisticsStayExcludedAfterLaterHomeRun() {
        val tb = start().automaticRunner().hit(Outcome.homeRun)
        assertEquals(2, tb.awayRuns)
        assertEquals(1, tb.er())
        roundTrip(tb)
        val early = start().misplay(4)
        val draft = History.draft(early)
        val record = draft.records.single().copy(edited = true,
            statisticsRuling = StatisticsRuling(0, mapOf(early.pitcher.id to 0)))
        val revised = History.commit(early, draft.copy(records = listOf(record), reason = "确认非自责"))
        val later = revised.hit(Outcome.homeRun)
        assertEquals(2, later.awayRuns)
        assertEquals(1, later.er())
        roundTrip(later)
    }

    @Test
    fun aBalkIsEarnedAndInterferenceDoesNotCountAsAMissedOut() {
        val g = start().hit(Outcome.triple)
        for (kind in listOf("violation", "runner")) {
            val balk = g.submit(Command(kind, runnerKind = "balk"))
            assertEquals(1, balk.awayRuns)
            assertEquals(1, balk.er())
            roundTrip(balk)
        }
        val twoOuts = start().hit(Outcome.flyOut, Outcome.flyOut)
        val allowed = twoOuts.submit(Command("violation", runnerKind = "catcherInterference"))
            .hit(Outcome.homeRun)
        assertEquals(2, allowed.awayRuns)
        assertEquals(1, allowed.er())
        roundTrip(allowed)
        val old = MatchEngine.apply(g, Command("violation", runnerKind = "balk"), preserveVersion = true)
        assertEquals(0, old.er())
        roundTrip(old)
        val corrected = MatchEngine.correct(old, old.cursor - 1,
            Command("runner", runnerKind = "balk"), "核对投手犯规").submit(Command("pitch", pitch = PitchAction.ball))
        assertEquals(1, corrected.er())
        val restored = History.commit(corrected, History.revertingDraft(corrected)).reopen()
        assertEquals(0, restored.er())
        assertEquals(1, restored.balls)
        assertEquals(old.journal.last().command, restored.journal[old.cursor - 1].command)
        roundTrip(restored.submit(Command("pitch", pitch = PitchAction.calledStrike)))
    }

    @Test
    fun legacyHalfKeepsItsScoresAndRequestsReviewRatherThanChangingTheRecord() {
        val old = MatchEngine.apply(start(), Command("play", outcome = Outcome.error), preserveVersion = true)
        assertNull(old.entries.last().earnedRunVersion)
        val g = old.hit(Outcome.homeRun)
        assertEquals(1, g.er())
        assertTrue(g.entries.last().needsReview)
        assertTrue(g.entries.last().needsEarnedRunReview)
        roundTrip(g)
        val draft = g.withManualEarned(1)
        val rbiOnly = draft.copy(records = draft.records.dropLast(1) + draft.records.last().copy(
            statisticsRuling = StatisticsRuling(2, emptyMap()),
        ))
        assertTrue(History.commit(g, rbiOnly).entries.last().needsEarnedRunReview)
        val confirmed = History.commit(g, draft)
        assertFalse(confirmed.entries.last().needsReview)
        assertNull(confirmed.entries.last().reviewNote)
        assertEquals(1, confirmed.er())
        roundTrip(confirmed.submit(Command("pitch", pitch = PitchAction.ball)))
    }
}
