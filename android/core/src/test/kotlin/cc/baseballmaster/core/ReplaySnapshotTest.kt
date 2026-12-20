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
}
