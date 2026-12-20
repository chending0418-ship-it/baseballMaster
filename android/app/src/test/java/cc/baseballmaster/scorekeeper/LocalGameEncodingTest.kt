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

    @Test fun oldReaderAndRepositoryRecoverBothEncodingsIncludingRedoAndModeDependentDefaults() {
        for (mode in GameMode.entries) {
            val game = game(mode)
            val full = GameJson.encodeToString(game)
            val compact = GameRepository.localGameJson.encodeToString(game)
            assertTrue(compact.length < full.length)
            for (json in listOf(full, compact)) {
                assertEquals(full, GameJson.encodeToString(GameJson.decodeFromString<Game>(json)))
                val row = GameEntity(game.id, json, game.revision, game.updatedAt, 4)
                val read = GameRepository.decode(row)
                assertEquals(game, read)
                assertEquals(MatchEngine.redo(game).entries, MatchEngine.redo(read).entries)
                assertThrows(IllegalStateException::class.java) {
                    GameRepository.decode(row.copy(revision = game.revision + 1))
                }
            }
        }
    }

    @Test fun deviceBackupAndHistoryCanReadMixedLocalRowsWithoutChangingTheOriginalJournal() {
        val a = game(GameMode.standard)
        val b = game(GameMode.slowPitch).copy(id = "second")
        val old = DeviceGame(a.id, GameJson.encodeToString(a), a.revision, a.updatedAt, 4)
        val current = DeviceGame(b.id, GameRepository.localGameJson.encodeToString(b), b.revision, b.updatedAt, 4)
        val snapshot = DeviceSnapshot(null, emptyList(), listOf(old, current), emptyList(), emptyList())
        val restored = AndroidDeviceBackup.decode(AndroidDeviceBackup.encode(snapshot))
        assertEquals(snapshot, restored)
        val recovered = GameJson.decodeFromString<Game>(restored.games.last().payload)
        assertEquals(b.journal, recovered.journal)
        assertEquals(History.draft(b), History.draft(recovered))
        assertEquals(b.entries, History.preview(recovered, History.draft(recovered)).game!!.entries)
    }
}
