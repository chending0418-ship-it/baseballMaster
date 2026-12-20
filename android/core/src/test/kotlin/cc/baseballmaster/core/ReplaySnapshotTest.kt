package cc.baseballmaster.core

import org.junit.Assert.*
import org.junit.Test

class ReplaySnapshotTest {
    private fun game(): Game {
        fun team(id: String) = Team(id, id, (1..12).map { Player("$id-$it", "球员$it", it.toString()) })
        return MatchFactory.create("replay", team("home"), team("away"), Rules())
    }

    @Test fun stateIsDetachedAcrossCommandsAndCancellationBoundaries() {
        val original = game()
        original.batting["away-1"] = BattingLine(hits = 1)
        original.fielding["home-2"] = FieldingLine(putouts = 1)
        original.pitching["home-1"] = PitchingLine(pitches = 2)
        val snapshot = GameJson.encodeToString(original)
        val next = MatchEngine.apply(original, Command("pitch", pitch = PitchAction.ball))
        next.home.players.first().name = "替换"
        next.away.name = "另队"
        next.fielding.getValue("home-2").putouts++
        next.batting.getValue("away-1").hits++
        next.runnerPitcherIDs["away-1"] = "home-1"
        next.pitcherInnings["home-1"] = setOf(7)
        assertEquals(snapshot, GameJson.encodeToString(original))
    }

    @Test fun replayAndUndoPreserveTheOriginalAfterLongAtBat() {
        var current = game()
        repeat(60) { current = MatchEngine.apply(current, Command("pitch", pitch = PitchAction.foul)) }
        val saved = GameJson.encodeToString(current)
        val restored = GameJson.decodeFromString<Game>(saved)
        val draft = History.draft(restored)
        val replay = History.preview(restored, draft)
        assertTrue(replay.conflict, replay.canSave)
        assertEquals(current.entries, replay.game!!.entries)
        assertEquals(current.pitching, replay.game!!.pitching)
        assertEquals(current.journal, draft.records)
        assertEquals(59, MatchEngine.undo(restored).cursor)
        assertEquals(saved, GameJson.encodeToString(restored))
    }

    @Test fun validationStillRejectsInvalidPlayersBasesOrdersAndFieldingPositions() {
        val seed = game()
        val order = requireNotNull(seed.homeOrder)
        val field = requireNotNull(seed.homePositions)
        val attempts = listOf(
            seed.copy(home = seed.home.copy(players = seed.home.players + seed.away.players.first())),
            seed.copy(homeOrder = emptyList()),
            seed.copy(homeOrder = order + order.first()),
            seed.copy(homeOrder = order.dropLast(1) + "away-1"),
            seed.copy(homePositions = field - 2 + (0 to field.getValue(2))),
            seed.copy(homePositions = field + (2 to field.getValue(1))),
            seed.copy(homePositions = field + (2 to "away-1")),
            seed.copy(bases = listOf("away-1", null, "away-1")),
            seed.copy(bases = listOf("home-1", null, null)),
            seed.copy(appleSourceID = "not-an-id"),
        )
        attempts.forEach { bad -> assertThrows(IllegalArgumentException::class.java) { bad.validate() } }
        seed.validate()
    }

    @Test fun consecutivePitchesMatchObservedReplayAcrossPitcherAndHalfChanges() {
        var g = game()
        fun pitch(action: PitchAction) {
            g = MatchEngine.apply(g, Command("pitch", pitch = action))
        }
        pitch(PitchAction.ball)
        pitch(PitchAction.calledStrike)
        g = MatchEngine.apply(g, Command("pitcher", playerID = "home-12"))
        repeat(8) { pitch(PitchAction.calledStrike) }
        assertFalse(g.isTop)
        pitch(PitchAction.ball)
        pitch(PitchAction.foul)
        val sizes = mutableListOf<List<PitchEntry>>()
        val observed = History.run(g, g.journal, g.cursor, false) { sizes += it.entries }
        val actual = History.run(g, g.journal, g.cursor, false)
        assertTrue(actual.conflict, actual.canSave)
        assertEquals((1..g.cursor).toList(), sizes.map { it.size })
        assertEquals(g.entries, actual.game!!.entries)
        assertEquals(observed.game, actual.game)
        assertEquals("home-12", actual.game!!.entries[3].participants.single { it.position == 1 }.playerID)
        assertEquals("away-1", actual.game!!.entries.last().participants.single { it.position == 1 }.playerID)
    }

    @Test fun savedParticipantMismatchAndRepeatedBenchIdentityRemainConflicts() {
        var g = game()
        repeat(3) { g = MatchEngine.apply(g, Command("pitch", pitch = PitchAction.foul)) }
        val draft = History.draft(g)
        val last = draft.records.last()
        val invalid = last.command.copy(participantSnapshots = listOf(Participant(1, "away-1", "甲", "1")))
        val result = History.preview(g, draft.copy(records = draft.records.dropLast(1) + last.copy(command = invalid)))
        assertFalse(result.canSave)
        assertEquals(last.id, result.conflictID)
        val addition = Player("new", "新球员", "22")
        assertFalse(History.preview(g, draft.copy(addedHomePlayers = listOf(addition),
            addedAwayPlayers = listOf(addition))).canSave)
        assertEquals(3, g.entries.size)
    }

    @Test fun reuseRequiresExactCheckpointAndReturnsIndependentSnapshots() {
        val seed = game().also {
            it.home.players[0].jerseyNumbers = listOf("1", "11")
            it.pitching["home-1"] = PitchingLine(pitches = 3)
            it.pitcherInnings["home-1"] = setOf(1, 2)
        }
        val start = GameJson.encodeToString(seed)
        val one = ReplayStart.read(start)
        one.home.players[0].name = "修改"
        (one.home.players[0].jerseyNumbers as MutableList)[0] = "10"
        (one.homeOrder as MutableList)[0] = "err"
        (one.homePositions as MutableMap)[1] = "err"
        one.pitching.getValue("home-1").pitches = 8
        one.pitcherInnings.clear()
        val two = ReplayStart.read(start)
        assertEquals(seed, two)
        assertNotSame(one.home.players[0], two.home.players[0])
        seed.home.players[0].name = "更正1"
        val changed = GameJson.encodeToString(seed)
        assertEquals(start.length, changed.length)
        assertEquals(seed, ReplayStart.read(changed))
        assertEquals(two, ReplayStart.read(start))
        assertThrows(IllegalArgumentException::class.java) { ReplayStart.read(start.dropLast(1)) }
    }

    @Test fun editsWithUnchangedMatchAndRevisionUseTheNewStartingRoster() {
        var g = game()
        repeat(6) { g = MatchEngine.apply(g, Command("pitch", pitch = PitchAction.foul)) }
        val first = History.draft(g)
        val a = History.preview(g, first).game!!
        val other = first.checkpoint.replace("球员1", "新名1")
        assertNotEquals(first.checkpoint, other)
        assertEquals(first.checkpoint.length, other.length)
        val b = History.preview(g, first.copy(checkpoint = other)).game!!
        assertEquals("新名1", b.entries.first().participants.single { it.position == 1 }.name)
        assertEquals("球员1", a.entries.first().participants.single { it.position == 1 }.name)
        assertEquals(a, History.preview(g, first).game)
    }
}
