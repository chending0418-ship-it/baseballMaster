package cc.baseballmaster.scorekeeper

import androidx.room.Room
import cc.baseballmaster.core.*
import java.util.UUID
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
class StartingDhStorageTest {
    private val roster = (1..12).joinToString("\n") { "球员$it,$it" }
    private val rules = Rules(designatedHitter = true)
    private fun database() = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LocalDatabase::class.java).build()

    @Test fun exactDraftSurvivesNewGameScheduledSetupAndDeviceBackup(): Unit = runBlocking {
        val db = database()
        val restored = database()
        try {
            val repo = GameRepository(db)
            val home = repo.createTeam("主队", roster)
            val away = repo.createTeam("客队", roster, true)
            for (scheduled in listOf(false, true)) {
                val id = UUID.randomUUID().toString()
                if (scheduled) repo.createPreparedGame(MatchFactory.schedule(id, home, away, Rules(),
                    System.currentTimeMillis() + 86400000, home.id))
                val start = MatchFactory.create(id, home, away, rules, home.id)
                val pitcher = home.players[6].id
                val homeSide = StartingDhLineup.from(start, true).choosePitcher(pitcher).chooseDh(home.players[11].id).moveDhTo(4)
                val awaySide = StartingDhLineup.from(start, false).choosePitcher(away.players[9].id).moveDhTo(9)
                val draft = CompactLineupDraft(
                    home = CompactLineupSide(homeSide.order, homeSide.positions, homeSide.dh),
                    away = CompactLineupSide(awaySide.order, awaySide.positions, awaySide.dh),
                )
                val savedDraft = GameJson.decodeFromString<CompactLineupDraft>(GameJson.encodeToString(draft))
                val prepared = applyCompactLineupDraft(start, savedDraft)
                assertEquals(draft, captureCompactLineupDraft(start, prepared))
                val saved = if (scheduled) repo.configureScheduledGame(prepared, 0) else repo.createPreparedGame(prepared)
                val loaded = GameRepository.decode(db.dao().game(id)!!)
                assertEquals(saved, loaded)
                assertEquals(homeSide.pitcher, loaded.homePitcherID)
                assertEquals(awaySide.pitcher, loaded.awayPitcherID)
                assertEquals(homeSide.dh, loaded.homeDesignatedHitterID)
                assertEquals(awaySide.dh, loaded.awayDesignatedHitterID)
                assertEquals(homeSide.order, loaded.homeOrder)
                assertEquals(awaySide.order, loaded.awayOrder)
                assertEquals(awaySide.order.first(), loaded.batter.id)
                assertEquals(pitcher, loaded.pitcher.id)
            }
            GameRepository(restored).restoreDeviceBackup(repo.exportDeviceBackup(home.id))
            db.dao().allGames().forEach { assertEquals(GameRepository.decode(it), GameRepository.decode(restored.dao().game(it.id)!!)) }
        } finally {
            restored.close()
            db.close()
        }
    }

    @Test fun invalidDhDraftNeverPersistsEvenWhenNineFieldersCouldBat(): Unit = runBlocking {
        val db = database()
        try {
            val repo = GameRepository(db)
            val home = repo.createTeam("主队", roster)
            val away = repo.createTeam("客队", roster, true)
            val start = MatchFactory.create(UUID.randomUUID().toString(), home, away, rules, home.id)
            for (invalid in listOf(
                start.copy(homeDesignatedHitterID = null, homeOrder = start.homePositions!!.values.toList()),
                start.copy(awayPitcherID = start.awayDesignatedHitterID),
            )) {
                try { repo.createPreparedGame(invalid); fail("Invalid participation was saved") }
                catch (_: IllegalArgumentException) { }
                assertNull(db.dao().game(start.id))
            }
            val shortHome = home.copy(players = home.players.take(9))
            val issue = assertThrows(IllegalArgumentException::class.java) {
                MatchFactory.create(start.id, shortHome, away, rules, home.id)
            }
            assertEquals(StartingDhLineup.rosterIssue(9, 12), issue.message)
            assertTrue(issue.message!!.contains("主队 9 人"))
            assertTrue(StartingDhLineup.rosterIssue(10, 9)!!.contains("客队 9 人"))
            assertNull(StartingDhLineup.rosterIssue(10, 10))
        } finally { db.close() }
    }
}
