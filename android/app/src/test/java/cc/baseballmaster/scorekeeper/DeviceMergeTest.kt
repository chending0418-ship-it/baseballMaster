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
    private var day = 0L
    private fun game(against: Team = away) = MatchFactory.create(id(), home, against, Rules(), home.id)
        .copy(playedAt = 1_790_000_000_000L + day++ * 86_400_000L)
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
        val opening = List(20) { game() }
        val local = opening.map { pitch(it) }
        val new = List(5) { pitch(game()) }
        val incoming = backup(new + local.take(2) + pitch(opening[2], PitchAction.calledStrike), listOf(team("无关名单")))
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
        System.getenv("BM_F09_MERGE_OUTPUT")?.takeIf { it.isNotBlank() }?.let { path ->
            val folder = File(path, "native")
            check(folder.isDirectory || folder.mkdirs())
            val files = mapOf("before-20.bmandroid" to prior, "incoming-8.bmandroid" to incoming,
                "merged-25.bmandroid" to repo.exportDeviceBackup(home.id))
            files.forEach { (name, bytes) -> File(folder, name).writeBytes(bytes) }
            File(folder, "sha256.txt").writeText(files.entries.joinToString("\n", postfix = "\n") {
                "${it.value.mergeDigest()}  ${it.key}"
            })
        }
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
        assertTrue(plan.additions.isEmpty())
        assertTrue(plan.rows.all { it.status == MergeStatus.SAME_DAY })
        val selected = setOf(second.id)
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, plan, selected, root) }.isFailure)
        assertTrue(MergeRecovery.files(root).isEmpty())
        repo.mergeDeviceBackup(incoming, home.id, plan, selected, root, confirmed = selected)
        assertEquals(setOf(first.id, second.id), repo.db.dao().allGames().map { it.id }.toSet())
    }

    @Test fun onlyConfirmedContinuationIsWrittenAndCanBeScoredAfterReopening() = exercise { repo, root ->
        val first = pitch(game())
        val untouched = pitch(game())
        val later = pitch(first, PitchAction.calledStrike)
        val before = backup(listOf(first, untouched))
        repo.restoreDeviceBackup(before)
        val prior = repo.exportDeviceBackup(home.id)
        val incoming = backup(listOf(later, game()))
        val plan = repo.previewDeviceMerge(incoming, home.id)
        val chosen = setOf(first.id)
        assertEquals(MergeStatus.CONTINUATION, plan.rows.first().status)
        assertFalse(first.id in plan.additions)
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, home.id, plan, chosen, root) }.isFailure)
        assertTrue(runCatching {
            repo.mergeDeviceBackup(incoming, home.id, plan, chosen, root, confirmed = chosen,
                activeGameID = { first.id.uppercase() })
        }.isFailure)
        assertEquals(MergeStatus.CONFLICT, repo.previewDeviceMerge(incoming, home.id, first.id).rows.first().status)
        assertTrue(MergeRecovery.files(root).isEmpty())
        assertEquals(1, repo.mergeDeviceBackup(incoming, home.id, plan, chosen, root, confirmed = chosen,
            activeGameID = { untouched.id }))
        assertArrayEquals(prior, MergeRecovery.files(root).single().readBytes())
        assertEquals(2, repo.db.dao().allGames().size)
        assertEquals(3, repo.db.dao().allOperations().size)
        assertEquals(later, GameRepository.decode(requireNotNull(repo.db.dao().game(first.id))))
        assertEquals(untouched, GameRepository.decode(requireNotNull(repo.db.dao().game(untouched.id))))
        val oldAgain = repo.previewDeviceMerge(before, home.id)
        assertTrue(oldAgain.rows.all { it.status == MergeStatus.DUPLICATE })
        val db = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try {
            val reopened = GameRepository(db)
            reopened.restoreDeviceBackup(repo.exportDeviceBackup(home.id))
            val next = reopened.pitch(first.id, PitchAction.ball, later.revision)
            assertEquals(2, next.balls)
            assertEquals(1, next.strikes)
            assertEquals(3, db.dao().operationCount(first.id))
        } finally { db.close() }
    }

    @Test fun correctionRequiresTheExactPreviousHistoryAndOperationLog() = exercise { repo, root ->
        val first = pitch(game())
        val before = backup(listOf(first))
        repo.restoreDeviceBackup(before)
        val db = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try {
            val remote = GameRepository(db)
            remote.restoreDeviceBackup(before)
            val second = remote.pitch(first.id, PitchAction.ball, first.revision)
            val corrected = remote.correct(first.id, 1, Command("pitch", pitch = PitchAction.calledStrike),
                "第二球是好球", second.revision)
            val bytes = remote.exportDeviceBackup(home.id)
            val plan = repo.previewDeviceMerge(bytes, home.id)
            assertEquals(MergeStatus.CONTINUATION, plan.rows.single().status)
            val source = AndroidDeviceBackup.decode(bytes)
            fun altered(game: Game) = AndroidDeviceBackup.encode(source.copy(
                games = listOf(source.games.single().copy(payload = GameJson.encodeToString(game)))))
            val audit = corrected.historyRevisions.single()
            val changedPrefix = audit.previousRecords.first().copy(id = id())
            val forged = corrected.copy(historyRevisions = listOf(audit.copy(
                previousRecords = listOf(changedPrefix) + audit.previousRecords.drop(1))))
            val changedCommand = source.operations.first { it.baseRevision == 0L }.copy(action = "different")
            val changedLog = AndroidDeviceBackup.encode(source.copy(
                operations = source.operations.map { if (it.id == changedCommand.id) changedCommand else it }))
            val reordered = altered(corrected.copy(historyRevisions = listOf(
                audit.copy(appliedOperationIDs = audit.appliedOperationIDs.toList().reversed().toSet()))))
            val changedNewPitch = AndroidDeviceBackup.encode(source.copy(operations = source.operations.map {
                if (it.baseRevision == 1L) it.copy(action = PitchAction.foul.name) else it
            }))
            for (bad in listOf(altered(forged), altered(corrected.copy(historyRevisions = listOf(
                audit.copy(appliedOperationIDs = setOf(id()))))), changedLog, reordered, changedNewPitch)) {
                assertEquals(MergeStatus.CONFLICT, repo.previewDeviceMerge(bad, home.id).rows.single().status)
            }
            val selected = setOf(first.id)
            val stopped = GameRepository(repo.db) { throw kotlinx.coroutines.CancellationException("stop") }
            assertTrue(runCatching { stopped.mergeDeviceBackup(bytes, home.id, plan, selected, root, selected) }.isFailure)
            assertEquals(1, repo.db.dao().operationCount(first.id))
            assertEquals(first, GameRepository.decode(requireNotNull(repo.db.dao().game(first.id))))
            repo.mergeDeviceBackup(bytes, home.id, plan, selected, root, confirmed = selected)
            assertEquals(corrected, GameRepository.decode(requireNotNull(repo.db.dao().game(first.id))))
            assertEquals(MergeStatus.DUPLICATE, repo.previewDeviceMerge(before, home.id).rows.single().status)
            assertEquals(MergeStatus.DUPLICATE, repo.previewDeviceMerge(bytes, home.id).rows.single().status)
            // Both devices correct a ball independently, so neither version is an ancestor.
            repo.correct(first.id, 0, Command("pitch", pitch = PitchAction.calledStrike), "本机更正", corrected.revision)
            remote.correct(first.id, 1, Command("pitch", pitch = PitchAction.ball), "另一台更正", corrected.revision)
            assertEquals(MergeStatus.CONFLICT, repo.previewDeviceMerge(remote.exportDeviceBackup(home.id), home.id).rows.single().status)
        } finally { db.close() }
    }

    @Test fun openingTheMatchDuringCommitRollsBackTheEntireBatch() = exercise { repo, root ->
        val first = pitch(game())
        repo.restoreDeviceBackup(backup(listOf(first)))
        val fresh = pitch(game(team("另一场比赛", true)))
        val input = backup(listOf(pitch(first), fresh))
        val before = repo.exportDeviceBackup(home.id)
        val plan = repo.previewDeviceMerge(input, home.id)
        var active: String? = null
        val opened = GameRepository(repo.db) { active = first.id }
        val failure = runCatching {
            opened.mergeDeviceBackup(input, home.id, plan, setOf(first.id, fresh.id), root,
                confirmed = setOf(first.id), activeGameID = { active })
        }.exceptionOrNull()
        assertTrue(failure is MergeBlocked)
        assertEquals(first.id, active)
        assertArrayEquals(before, repo.exportDeviceBackup(home.id))
        assertArrayEquals(before, MergeRecovery.files(root).single().readBytes())
    }

    @Test fun pendingDraftOrABranchWithOnlyAHigherRevisionCannotReplaceLocalHistory() = exercise { repo, root ->
        val opening = game()
        val first = pitch(opening)
        val divergent = pitch(pitch(opening, PitchAction.calledStrike))
        repo.restoreDeviceBackup(backup(listOf(first)))
        val branch = repo.previewDeviceMerge(backup(listOf(divergent)), home.id)
        assertEquals(MergeStatus.CONFLICT, branch.rows.single().status)
        val input = backup(listOf(pitch(first)))
        val plan = repo.previewDeviceMerge(input, home.id)
        val draft = History.draft(first).copy(reason = "仍在核对")
        repo.saveCorrectionDraft(draft)
        assertEquals(MergeStatus.CONFLICT, repo.previewDeviceMerge(input, home.id).rows.single().status)
        val ids = setOf(first.id)
        assertTrue(runCatching { repo.mergeDeviceBackup(input, home.id, plan, ids, root, confirmed = ids) }.isFailure)
        assertEquals(draft, repo.loadCorrectionDraft(first.id))
        assertTrue(MergeRecovery.files(root).isEmpty())
    }

    @Test fun confirmedTeamAndPlayerLinksSurviveRepeatImportWithoutChangingActiveRoster() = exercise { repo, root ->
        val first = pitch(game())
        repo.restoreDeviceBackup(backup(listOf(first)))
        val player = away.players.first()
        val sourcePlayer = player.copy(id = id(), number = "00", jerseyNumbers = listOf("00"))
        val other = away.copy(id = id(), players = listOf(sourcePlayer) + away.players.drop(1))
        val later = pitch(game(other))
        val input = backup(listOf(later))
        val initial = repo.previewDeviceMerge(input, home.id)
        assertTrue(initial.additions.isEmpty())
        assertTrue(initial.identities.any { it.id == other.id && away.id in it.candidates })
        val teamChoice = mapOf(other.id to away.id)
        val next = repo.previewDeviceMerge(input, home.id, choices = teamChoice)
        assertTrue(next.additions.isEmpty())
        assertTrue(next.identities.any { it.id == sourcePlayer.id && player.id in it.candidates })
        val ready = repo.previewDeviceMerge(input, home.id, choices = teamChoice + (sourcePlayer.id to player.id))
        assertEquals(setOf(later.id), ready.additions)
        repo.mergeDeviceBackup(input, home.id, ready, ready.additions, root)
        val result = GameRepository.decode(requireNotNull(repo.db.dao().game(later.id)))
        assertEquals(away.id, result.away.id)
        assertEquals(player.id, result.away.players.first().id)
        assertEquals("00", result.away.players.first().number)
        assertEquals(away.players, GameJson.decodeFromString<Team>(requireNotNull(repo.db.dao().team(away.id)).payload).players)
        assertEquals(MergeStatus.DUPLICATE, repo.previewDeviceMerge(input, home.id).rows.single().status)
        assertEquals(2, repo.db.dao().allTeams().size)
    }

    @Test fun appleSourceIsNeverConvertedAndRecoveryKeepsOriginalBytes() = exercise { repo, root ->
        val original = File(System.getProperty("parity.fixtures"), "backup/ios-correction-reference.bmbackup").readBytes()
        val receipt = repo.importAppleBackup(original)
        val prior = repo.exportDeviceBackup(receipt.currentTeamID)
        val other = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        try {
            val target = GameRepository(other)
            // A preview of the original Android package must not turn a linked game into
            // a detached local snapshot, or mutate the empty target used to verify recovery.
            val linked = target.previewDeviceMerge(prior, null)
            assertTrue(linked.rows.isNotEmpty())
            assertTrue(other.dao().allGames().isEmpty())
            assertTrue(other.dao().allAppleBackups().isEmpty())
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
