package cc.baseballmaster.scorekeeper

import androidx.room.Room
import cc.baseballmaster.core.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
class DeviceMergeTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val home = team("合并测试主队")
    private val away = team("合并测试客队", true)
    private fun id() = UUID.randomUUID().toString()
    private fun team(name: String, opponent: Boolean = false) = Team(id(), name,
        (1..10).map { Player(id(), "球员$it", "$it", position = it) }, isOpponent = opponent)
    private fun game(against: Team = away) = MatchFactory.create(id(), home, against, Rules(), home.id)
    private fun pitch(game: Game, action: PitchAction = PitchAction.ball) =
        MatchEngine.apply(game, Command("pitch", pitch = action))

    private fun backup(games: List<Game>, extras: List<Team> = emptyList()): ByteArray {
        val teams = (games.flatMap { listOf(it.home, it.away) } + extras).distinctBy { it.id }
        return AndroidDeviceBackup.encode(DeviceSnapshot(home.id,
            teams.map { DeviceTeam(it.id, it.name, GameJson.encodeToString(it), it.isOpponent) },
            games.map { DeviceGame(it.id, GameJson.encodeToString(it), it.revision, it.updatedAt, 4) },
            games.flatMap { game -> game.journal.mapIndexed { i, r ->
                DeviceOperation(r.id, game.id, GameJson.encodeToString(r.command), i.toLong(), r.command.at)
            } }, emptyList()))
    }

    private fun exercise(block: suspend (GameRepository, File) -> Unit) = runBlocking {
        val root = kotlin.io.path.createTempDirectory("merge").toFile()
        val db = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try { block(GameRepository(db), root) } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun twentyPlusEightPreservesAllOriginalRowsAndOnlyAddsFiveOnce() = exercise { repo, root ->
        val local = List(20) { pitch(game()) }
        val new = List(5) { pitch(game()) }
        val incoming = backup(new + local.take(2) + local[2].copy(playedAt = 1_799_000_000_000L), listOf(team("无关名单")))
        repo.restoreDeviceBackup(backup(local))
        val dao = repo.db.dao()
        val rows = dao.allGames()
        val prior = repo.exportDeviceBackup(home.id)
        val plan = repo.previewDeviceMerge(incoming, home.id)
        assertEquals(5, plan.additions.size)
        assertEquals(2, plan.rows.count { it.status == MergeStatus.DUPLICATE })
        assertEquals(1, plan.rows.count { it.status == MergeStatus.CONFLICT })
        assertArrayEquals(prior, repo.exportDeviceBackup(home.id))
        assertTrue(MergeRecovery.files(root).isEmpty())
        assertEquals(5, repo.mergeDeviceBackup(incoming, home.id, plan, plan.additions, root))
        assertEquals(25, dao.allGames().size)
        assertEquals(2, dao.allTeams().size)
        assertEquals(25, dao.allOperations().size)
        rows.forEach { assertEquals(it, dao.game(it.id)) }
        assertArrayEquals(prior, MergeRecovery.files(root).single().readBytes())
        val restored = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try {
            val reopened = GameRepository(restored)
            reopened.restoreDeviceBackup(MergeRecovery.files(root).single().readBytes())
            assertEquals(rows, restored.dao().allGames())
        } finally { restored.close() }
        assertTrue(repo.previewDeviceMerge(incoming, home.id).additions.isEmpty())
        val continued = repo.pitch(new.first().id, PitchAction.calledStrike, new.first().revision)
        assertEquals(1, continued.balls)
        assertEquals(1, continued.strikes)
        assertEquals(MergeStatus.DUPLICATE, repo.previewDeviceMerge(incoming, home.id).rows.first().status)
    }

    @Test fun inconsistentTeamTotalsCannotBeAdded() = exercise { repo, _ ->
        repo.restoreDeviceBackup(backup(listOf(pitch(game()))))
        val tampered = pitch(game()).copy(homeErrors = 99)
        val plan = repo.previewDeviceMerge(backup(listOf(tampered)), home.id)
        assertEquals(MergeStatus.UNSUPPORTED, plan.rows.single().status)
        assertTrue(plan.additions.isEmpty())
    }

    @Test fun changedLibrarySourceOrSelectionCannotWrite() = exercise { repo, root ->
        val first = pitch(game())
        val second = pitch(game())
        repo.restoreDeviceBackup(backup(listOf(first)))
        val incoming = backup(listOf(first, second))
        val preview = repo.previewDeviceMerge(incoming, home.id)
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, preview, setOf(first.id), root) }.isFailure)
        assertTrue(runCatching { repo.mergeDeviceBackup(backup(listOf(second)), home.id, preview, preview.additions, root) }.isFailure)
        assertTrue(runCatching { repo.previewDeviceMerge(incoming.dropLast(5).toByteArray(), home.id) }.isFailure)
        repo.pitch(first.id, PitchAction.ball, first.revision)
        val before = repo.exportDeviceBackup(home.id)
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, preview, preview.additions, root) }.isFailure)
        assertArrayEquals(before, repo.exportDeviceBackup(home.id))
        assertTrue(MergeRecovery.files(root).isEmpty())
    }

    @Test fun writeInterruptionAndFailedProtectionLeaveNoPartialData() = exercise { repo, root ->
        repo.restoreDeviceBackup(backup(listOf(game())))
        val before = repo.exportDeviceBackup(home.id)
        val opponent = team("另一支球队", true)
        val incoming = backup(listOf(pitch(game(opponent)), pitch(game())))
        val plan = repo.previewDeviceMerge(incoming, home.id)
        assertEquals(2, plan.additions.size)
        val blocked = File(root, "blocked").also { it.writeText("no directory") }
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, plan, plan.additions, blocked) }.isFailure)
        assertArrayEquals(before, repo.exportDeviceBackup(home.id))
        val fail = GameRepository(repo.db) { error("interruption") }
        val failure = runCatching { fail.mergeDeviceBackup(incoming, home.id, plan, plan.additions, root) }.exceptionOrNull()
        assertEquals("interruption", failure?.message)
        assertArrayEquals(before, repo.exportDeviceBackup(home.id))
        assertArrayEquals(before, MergeRecovery.files(root).single().readBytes())
        repo.mergeDeviceBackup(incoming, home.id, plan, setOf(plan.rows.first().id), root)
        assertEquals(2, repo.db.dao().allGames().size)
        assertEquals(3, repo.db.dao().allTeams().size)
        assertEquals(1, repo.db.dao().allOperations().size)
    }

    @Test fun continuationDifferentTeamIDsAndSharedSchedulesAreNeverAdded() = exercise { repo, root ->
        val first = pitch(game())
        repo.restoreDeviceBackup(backup(listOf(first)))
        val sameName = game(team(away.name, true))
        val shared = game().copy(publishedScheduleTeamID = id())
        val incoming = backup(listOf(pitch(first), sameName, shared, game()))
        val preview = repo.previewDeviceMerge(incoming, home.id)
        assertEquals(listOf(MergeStatus.CONTINUATION, MergeStatus.CONFLICT, MergeStatus.UNSUPPORTED, MergeStatus.NEW),
            preview.rows.map { it.status })
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, preview, preview.rows.map { it.id }.toSet(), root) }.isFailure)
        assertEquals(1, repo.db.dao().allGames().size)
    }

    @Test fun reservedIDsAreBlockedAndCurrentBroadcastSelectionSurvives() = exercise { repo, root ->
        val active = pitch(game())
        val extra = pitch(game())
        repo.restoreDeviceBackup(backup(listOf(active)))
        val incoming = backup(listOf(extra))
        val plan = repo.previewDeviceMerge(incoming, home.id)
        val oldBinding = LiveBinding(gameID = active.id, token = "a".repeat(64), createdAt = 1L)
        checkNoLiveBinding(listOf(oldBinding), plan.additions)
        assertTrue(runCatching { checkNoLiveBinding(listOf(oldBinding), setOf(active.id.uppercase())) }.isFailure)
        val schedule = GameRepository(repo.db, publishedSchedule = { it.id == extra.id })
        assertTrue(runCatching { schedule.mergeDeviceBackup(incoming, home.id, plan, plan.additions, root) }.isFailure)
        assertTrue(MergeRecovery.files(root).isEmpty())
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val prefs = context.getSharedPreferences("team-fixed-broadcast", 0)
            val session = TeamDirectorySession(TeamDirectoryClient(TeamTransport { _, _, _ -> error("unexpected request") }),
                TeamDirectoryFile(root, { ByteArray(32) }), "安卓")
            fun coordinator(selection: String): TeamBroadcastCoordinator {
                prefs.edit().putString("team", home.id).putString("game", selection).commit()
                return TeamBroadcastCoordinator(context, AndroidTeamSharing(repo, session), scope, { true }, { null })
            }
            val conflict = coordinator(extra.id)
            assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, plan, plan.additions, root,
                protectBroadcasts = conflict::protectMergedGames) }.isFailure)
            assertEquals(1, repo.db.dao().allGames().size)
            val broadcast = coordinator(active.id)
            repo.mergeDeviceBackup(incoming, home.id, plan, plan.additions, root, protectBroadcasts = broadcast::protectMergedGames)
            assertEquals(active.id, prefs.getString("game", null))
            assertEquals(setOf(extra.id), prefs.getStringSet("restored-games", null))
        } finally { scope.cancel() }
    }

    @Test fun doubleHeaderAndConflictingCopiesStayDistinct() = exercise { repo, root ->
        val noon = 1_798_000_000_000L
        val first = game().copy(playedAt = noon)
        val second = game().copy(playedAt = noon + 7_200_000L)
        val overlap = game().copy(playedAt = noon)
        repo.restoreDeviceBackup(backup(listOf(first)))
        val incoming = backup(listOf(second, overlap))
        val plan = repo.previewDeviceMerge(incoming, home.id)
        assertEquals(setOf(second.id), plan.additions)
        assertEquals(MergeStatus.CONFLICT, plan.rows.last().status)
        repo.mergeDeviceBackup(incoming, home.id, plan, plan.additions, root)
        assertEquals(setOf(first.id, second.id), repo.db.dao().allGames().map { it.id }.toSet())
    }

    @Test fun appleSourceIsNeverConvertedAndRecoveryKeepsOriginalBytes() = exercise { repo, root ->
        val original = File(System.getProperty("parity.fixtures"), "backup/ios-correction-reference.bmbackup").readBytes()
        val receipt = repo.importAppleBackup(original)
        val prior = repo.exportDeviceBackup(receipt.currentTeamID)
        val other = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try {
            val target = GameRepository(other)
            val restricted = target.previewDeviceMerge(prior, null)
            assertTrue(restricted.rows.isNotEmpty())
            assertTrue(restricted.rows.all { it.status == MergeStatus.UNSUPPORTED })
            val incoming = backup(listOf(pitch(game())))
            val plan = repo.previewDeviceMerge(incoming, receipt.currentTeamID)
            assertEquals(1, plan.additions.size)
            repo.mergeDeviceBackup(incoming, receipt.currentTeamID, plan, plan.additions, root)
            assertArrayEquals(original, repo.exportAppleBackup(receipt.id, original = true))
            target.restoreDeviceBackup(MergeRecovery.files(root).single().readBytes())
            assertArrayEquals(original, target.exportAppleBackup(receipt.id, original = true))
        } finally { other.close() }
    }
}
