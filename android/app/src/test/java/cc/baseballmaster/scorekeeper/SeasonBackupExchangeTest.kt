package cc.baseballmaster.scorekeeper

import androidx.room.Room
import cc.baseballmaster.core.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

internal object SeasonFixture {
    fun id(tag: String) = UUID.nameUUIDFromBytes("season-backup/$tag".toByteArray()).toString()
    fun team(name: String, opponent: Boolean = false) = Team(id(name), name,
        (1..10).map { Player(id("$name-$it"), "队员$it", "$it", position = it) }, isOpponent = opponent)
    val a = team("北岸")
    val b = team("海鹰", true)
    val c = team("北岸旧队")
    val d = team("流星", true)
    val first = id("first")
    val second = id("second")
    val book = SeasonBook(listOf(SeasonCup(id("cup"), "跨年杯", setOf(first, second))),
        mapOf(c.id to a.id), listOf(SeasonLink(a.id, c.players.first().id, a.players.first().id)))
    private fun game(id: String, home: Team, away: Team, at: Long): Game {
        val opening = MatchFactory.create(id, home, away, Rules(), home.id).copy(playedAt = at)
        return MatchEngine.apply(opening, Command("pitch", pitch = PitchAction.ball))
    }
    fun snapshot() = snapshot(listOf(game(first, a, b, 1_790_000_000_000L), game(second, c, d, 1_791_000_000_000L)), book)
    fun snapshot(games: List<Game>, book: SeasonBook? = null): DeviceSnapshot {
        val teams = games.flatMap { listOf(it.home, it.away) }.distinctBy { it.id }
        return DeviceSnapshot(teams.firstOrNull()?.id,
            teams.map { DeviceTeam(it.id, it.name, GameJson.encodeToString(it), it.isOpponent) },
            games.map { DeviceGame(it.id, GameJson.encodeToString(it), it.revision, it.updatedAt, 4) },
            games.flatMap { g -> g.journal.mapIndexed { i, r ->
                DeviceOperation(r.id, g.id, GameJson.encodeToString(r.command), i.toLong(), r.command.at)
            } }, emptyList(), seasonBook = book)
    }
    fun db() = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LocalDatabase::class.java).build()
    fun exercise(block: suspend (GameRepository, File) -> Unit) = runBlocking(Dispatchers.IO) {
        val root = kotlin.io.path.createTempDirectory("season-merge").toFile()
        val db = db()
        try { block(GameRepository(db), root) } finally { db.close(); root.deleteRecursively() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SeasonBackupExchangeTest {
    private fun file(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }?.let(::File)
    private fun appleSample(): ByteArray {
        file("BM_SEASON_BACKUP_INPUT")?.let { return it.readBytes() }
        // Ordinary CI runs the same tests with the frozen two-game Apple fixture, in memory.
        val root = File(requireNotNull(System.getProperty("parity.fixtures"))).parentFile
        val bytes = File(root, "ios-320-android-090/ios-seasons.bmbackup").readBytes()
        val ids = AppleSourceBackup.prepare(bytes).games().mapTo(linkedSetOf()) { it.id }
        return bytes.withSeasonBook(SeasonBook(cups = listOf(SeasonCup("cross-year", "跨年赛", ids))))
    }
    private fun write(name: String, bytes: ByteArray) {
        val root = file("BM_SEASON_BACKUP_OUTPUT") ?: return
        check(root.isDirectory || root.mkdirs())
        File(root, name).writeBytes(bytes)
    }

    @Test fun nativeDevice() = SeasonFixture.exercise { repo, _ ->
        val snapshot = SeasonFixture.snapshot()
        val input = AndroidDeviceBackup.encode(snapshot)
        assertEquals(snapshot.currentTeamID, repo.restoreDeviceBackup(input))
        assertEquals(snapshot.seasonBook, SeasonStore(repo.db).load())
        val output = repo.exportDeviceBackup(snapshot.currentTeamID)
        val wire = AndroidDeviceBackup.decode(output)
        assertEquals(snapshot.seasonBook, wire.seasonBook)
        assertEquals(snapshot.games.toSet(), wire.games.toSet())
        assertEquals(snapshot.operations.toSet(), wire.operations.toSet())
        write("native-device.bmandroid", output)
        file("BM_SEASON_NATIVE_RETURN")?.let { file ->
            val receiving = SeasonFixture.db()
            try { nativeAfterSwift(GameRepository(receiving), file.readBytes()) }
            finally { receiving.close() }
        }
    }

    @Test fun appleReturn() = SeasonFixture.exercise { repo, root ->
        val input = appleSample()
        val source = AppleSourceBackup.prepare(input)
        val book = requireNotNull(source.seasonBook)
        val id = repo.importAppleBackup(input).id
        assertEquals(source.digest, id)
        val store = SeasonStore(repo.db)
        assertEquals(book, store.load())
        assertArrayEquals(input, repo.exportAppleBackup(id))
        val original = repo.exportAppleBackup(id, original = true)
        assertArrayEquals(input, original)
        write("apple-original.bmbackup", original)
        val updated = book.copy(cups = listOf(book.cups.first().copy(name = "安卓联调杯")) + book.cups.drop(1))
        store.save(updated, book)
        val returned = repo.exportAppleBackup(id)
        assertEquals(updated, AppleSourceBackup.prepare(returned).seasonBook)
        assertEquals(AppleBackupEnvelope.inspect(input).snapshot - "seasonBook", AppleBackupEnvelope.inspect(returned).snapshot - "seasonBook")
        assertArrayEquals(input, repo.exportAppleBackup(id, original = true))
        write("apple-return.bmbackup", returned)
        val device = repo.exportDeviceBackup(source.currentTeamID)
        assertEquals(updated, AndroidDeviceBackup.decode(device).seasonBook)
        write("apple-device.bmandroid", device)
        val db2 = SeasonFixture.db()
        try {
            val next = GameRepository(db2)
            next.restoreDeviceBackup(device)
            assertEquals(updated, SeasonStore(db2).load())
            assertArrayEquals(input, next.exportAppleBackup(id, original = true))
            assertArrayEquals(returned, next.exportAppleBackup(id))
            val same = next.previewDeviceMerge(device, source.currentTeamID)
            assertFalse(requireNotNull(same.relations(emptySet())).changed)
            SeasonStore(db2).save(SeasonBook(), updated)
            val plan = next.previewDeviceMerge(input, source.currentTeamID)
            assertTrue(plan.rows.toString(), plan.rows.all { it.status == MergeStatus.DUPLICATE })
            next.mergeDeviceBackup(input, source.currentTeamID, plan, emptySet(), root)
            assertEquals(book, SeasonStore(db2).load())
            assertArrayEquals(input, next.exportAppleBackup(id))
        } finally { db2.close() }
        source.games().firstOrNull { !it.isFinal }?.let { game ->
            val continued = repo.pitch(game.id, PitchAction.ball, game.revision)
            val returnedAfterScoring = repo.exportAppleBackup(id)
            val current = AppleSourceBackup.prepare(returnedAfterScoring)
            assertEquals(updated, current.seasonBook)
            assertEquals(continued.balls, current.games().single { it.id == game.id }.balls)
            assertEquals(game.totalPitches + 1, continued.totalPitches)
            assertArrayEquals(input, repo.exportAppleBackup(id, original = true))
            val backup = repo.exportDeviceBackup(source.currentTeamID)
            assertEquals(updated, AndroidDeviceBackup.decode(backup).seasonBook)
            write("apple-return-continued.bmbackup", returnedAfterScoring)
        }
    }

    @Test fun partialAppleImportCannotLeakOtherGamesOrUnconfirmedPeopleIntoTheReturnedSource() = SeasonFixture.exercise { repo, root ->
        val input = appleSample()
        val original = requireNotNull(AppleBackupEnvelope.inspect(input).seasonBook)
        val plan = repo.previewDeviceMerge(input, null)
        assertEquals(plan.rows.toString(), 2, plan.additions.size)
        val selected = plan.additions.take(1).toSet()
        repo.mergeDeviceBackup(input, null, plan, selected, root)
        val partial = SeasonBook(original.cups.map { it.copy(members = it.members.intersect(selected)) })
        assertEquals(partial, SeasonStore(repo.db).load())
        val first = repo.appleBackupSummaries().single()
        val returned = AppleSourceBackup.prepare(repo.exportAppleBackup(first.id))
        assertEquals(selected, returned.games().map { it.id }.toSet())
        assertEquals(partial, returned.seasonBook)
        val more = repo.previewDeviceMerge(input, null)
        assertEquals(plan.additions - selected, more.additions)
        repo.mergeDeviceBackup(input, null, more, more.additions, root)
        assertEquals(original, SeasonStore(repo.db).load())
        assertEquals(original, AndroidDeviceBackup.decode(repo.exportDeviceBackup(null)).seasonBook)
        assertEquals(partial, AppleSourceBackup.prepare(repo.exportAppleBackup(first.id)).seasonBook)
    }

    private suspend fun nativeAfterSwift(repo: GameRepository, input: ByteArray) {
        val plan = AppleSourceBackup.prepare(input)
        val book = requireNotNull(plan.seasonBook)
        val id = repo.importAppleBackup(input).id
        assertEquals(2, plan.games().size)
        assertEquals(SeasonFixture.book.cups.single().members, book.cups.single().members)
        assertEquals(SeasonFixture.book.cups.single().id, book.cups.single().id)
        assertTrue(plan.games().all { it.balls == 1 && it.strikes == 0 && it.totalPitches == 1 })
        assertEquals(SeasonFixture.book.teamLinks, book.teamLinks)
        assertEquals(SeasonFixture.book.playerLinks, book.playerLinks)
        assertEquals(book, SeasonStore(repo.db).load())
        assertArrayEquals(input, repo.exportAppleBackup(id))
        write("native-return-received.bmandroid", repo.exportDeviceBackup(plan.currentTeamID))
    }
}
