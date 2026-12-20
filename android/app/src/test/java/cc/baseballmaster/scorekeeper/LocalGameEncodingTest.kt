package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import org.junit.Assert.*
import org.junit.Test

class LocalGameEncodingTest {
    private fun game(mode: GameMode): Game {
        fun team(name: String) = Team(name, name, (1..12).map { Player("$name-$it", "球员$it", "$it") })
        val rules = Rules(mode = mode, timeLimitMinutes = null, recordingMethod = "situation")
        var game = MatchFactory.create("local", team("主"), team("客"), rules)
        repeat(3) { game = MatchEngine.apply(game, Command("pitch", pitch = PitchAction.foul)) }
        return MatchEngine.undo(game)
    }

    @Test fun savedRowsAreByteIdenticalWithRedoAndModeDependentDefaults() {
        for (mode in GameMode.entries) {
            val game = game(mode)
            val full = GameJson.encodeToString(game)
            val rows = LocalGameRows()
            val saved = rows.encode(game)
            assertEquals(full, saved)
            assertEquals(game, rows.read(saved))
            assertEquals(full, GameJson.encodeToString(GameJson.decodeFromString<Game>(saved)))
            val row = GameEntity(game.id, saved, game.revision, game.updatedAt, 4)
            val read = GameRepository.decode(row)
            assertEquals(game, read)
            assertEquals(MatchEngine.redo(game).entries, MatchEngine.redo(read).entries)
            assertThrows(IllegalStateException::class.java) {
                GameRepository.decode(row.copy(revision = game.revision + 1))
            }
            assertEquals(game, LocalGameRows().read(saved))
        }
    }

    @Test fun deviceBackupAndHistoryCanReadMixedLocalRowsWithoutChangingTheOriginalJournal() {
        val a = game(GameMode.standard)
        val b = game(GameMode.slowPitch).copy(id = "second")
        val old = DeviceGame(a.id, GameJson.encodeToString(a), a.revision, a.updatedAt, 4)
        val current = DeviceGame(b.id, LocalGameRows().encode(b), b.revision, b.updatedAt, 4)
        val snapshot = DeviceSnapshot(null, emptyList(), listOf(old, current), emptyList(), emptyList())
        val restored = AndroidDeviceBackup.decode(AndroidDeviceBackup.encode(snapshot))
        assertEquals(snapshot, restored)
        val recovered = GameJson.decodeFromString<Game>(restored.games.last().payload)
        assertEquals(b.journal, recovered.journal)
        assertEquals(History.draft(b), History.draft(recovered))
        assertEquals(b.entries, History.preview(recovered, History.draft(recovered)).game!!.entries)
    }

    @Test fun updatedSourceReturnedPlayersAndNestedHistoryCannotAlterTheSavedRow() {
        val g = game(GameMode.standard)
        val profile = g.home.players.first().copy(jerseyNumbers = listOf("1", "11"))
        val event = g.journal.first()
        g.journal = listOf(event.copy(command = event.command.copy(playerUpdates = listOf(profile)))) + g.journal.drop(1)
        val rows = LocalGameRows()
        val expected = GameJson.encodeToString(g)
        val payload = rows.encode(g)
        assertEquals(expected, payload)
        profile.name = "外部修改"
        g.home.players.first().name = "更正"
        val first = rows.read(payload)
        assertEquals(expected, GameJson.encodeToString(first))
        first.home.players.first().name = "更正"
        first.journal.first().command.playerUpdates!!.first().number = "22"
        (first.journal.first().context!!.homeOrder as MutableList).clear()
        (first.entries.first().participants as MutableList).clear()
        first.pitching.clear()
        assertEquals(expected, GameJson.encodeToString(rows.read(payload)))
    }

    @Test fun exactPayloadEvenAtTheSameRevisionIsRequiredAndAnEvictedRowStillDecodes() {
        val g = game(GameMode.standard)
        val rows = LocalGameRows()
        val payload = rows.encode(g)
        val changed = payload.replace("球员1", "新名1")
        assertNotEquals(payload, changed)
        assertEquals(payload.length, changed.length)
        assertEquals("新名1", rows.read(changed).home.players.first().name)
        assertThrows(IllegalArgumentException::class.java) { rows.read(payload.dropLast(1)) }
        val other = game(GameMode.slowPitch)
        val second = rows.encode(other)
        assertEquals(g, rows.read(payload))
        assertEquals(other, rows.read(second))
        assertEquals(g, LocalGameRows().read(payload))
    }
}
