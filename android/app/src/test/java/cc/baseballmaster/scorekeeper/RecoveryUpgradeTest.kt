package cc.baseballmaster.scorekeeper

import androidx.room.Room
import cc.baseballmaster.core.*
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecoveryUpgradeTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun closingTheArchiveScreenDoesNotCloseTheScoringDatabase() = runBlocking {
        RecoveryArchive.prepare(context)
        val database = LocalDatabase.forApplication(context)
        val repository = GameRepository(database)
        val team = repository.createTeam("换页保留", SampleRoster)
        val game = repository.createGame(team, "对手", SampleRoster, GameMode.standard, true)
        var current = game
        repeat(3) {
            TeamArchiveRoomStore(context, LocalDatabase.forApplication(context)).use { it.list() }
            assertSame(database, LocalDatabase.forApplication(context))
            assertTrue(database.isOpen)
            current = repository.pitch(current.id, PitchAction.ball, current.revision)
        }
        assertEquals(3, GameRepository.decode(requireNotNull(database.dao().game(game.id))).balls)
    }

    @Test fun preserveRawFilesEvenIfSqliteOrJsonCannotBeOpened() {
        val dir = kotlin.io.path.createTempDirectory("recovery").toFile()
        try {
            val db = File(dir, "baseballmaster.db")
            val archive = File(dir, "first.zip")
            val files = listOf("", "-wal", "-shm", "-journal").associate {
                db.name + it to ("unreadable" + it).toByteArray()
            }
            files.forEach { (path, data) -> File(dir, path).writeBytes(data) }
            RecoveryArchive.capture(db, archive)
            db.writeText("new content")
            RecoveryArchive.capture(db, archive)
            ZipFile(archive).use { zip ->
                assertEquals(4, zip.size())
                files.forEach { (path, data) ->
                    assertArrayEquals(data, zip.getInputStream(zip.getEntry(path)).use { it.readBytes() })
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun oversizedRowsAndMalformedNeighborsAreReadIndependently() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try {
            val repo = GameRepository(db)
            val team = repo.createTeam("测试", (1..12).joinToString("\n") { "球员$it,$it" })
            repo.createGame(team, "对方", (1..12).joinToString("\n") { "对手$it,$it" }, GameMode.standard, false)
            val dao = db.dao()
            val game = dao.allGames().single()
            val oversized = game.copy(payload = " ".repeat(3000000) + game.payload)
            dao.updateGame(oversized)
            val teamRow = dao.allTeams().first()
            val huge = teamRow.copy(payload = " ".repeat(262143) + teamRow.payload)
            dao.updateTeam(huge)
            val badTeam = TeamEntity("bad", "bad", "{", false)
            val badGame = game.copy(id = "bad", payload = "{")
            val unknown = game.copy(id = "later", payloadVersion = 99)
            val wrongId = game.copy(id = "mismatch")
            dao.insertTeam(badTeam)
            listOf(badGame, unknown, wrongId).forEach { dao.insertGame(it) }
            assertEquals(oversized, dao.game(game.id))
            assertEquals(oversized, dao.gamesMatchingScheduleID(game.id).single())
            assertEquals(huge, dao.team(huge.id))
            val view = GameSnapshotDecoder().snapshot(repo.teams.first(), repo.games.first())
            assertEquals(1, view.skippedTeams)
            assertEquals(3, view.skippedGames)
            assertEquals(game.id, view.games.single().id)
            assertEquals(badTeam, dao.team("bad"))
            assertEquals(badGame, dao.game("bad"))
            assertEquals(unknown, dao.game("later"))
            assertTrue(runCatching { repo.exportDeviceBackup(null) }.isFailure)
        } finally { db.close() }
    }
}
