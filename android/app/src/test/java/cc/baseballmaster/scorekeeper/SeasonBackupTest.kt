package cc.baseballmaster.scorekeeper

import android.database.sqlite.SQLiteDatabase
import cc.baseballmaster.core.*
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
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
class SeasonBackupTest {
    private val source = SeasonFixture
    private val book = source.book
    private val cup = book.cups.single()
    private fun backup(snapshot: DeviceSnapshot) = AndroidDeviceBackup.encode(snapshot)
    private fun wire(bytes: ByteArray, change: (JsonObject) -> JsonObject): ByteArray {
        val envelope = AppleWireJson.parse(bytes).jsonObject
        val payload = AppleWireJson.parse(Base64.getDecoder().decode(envelope.getValue("payload").jsonPrimitive.content)).jsonObject
        val next = change(payload).toString().toByteArray()
        return JsonObject(envelope + mapOf("payload" to JsonPrimitive(Base64.getEncoder().encodeToString(next)),
            "checksum" to JsonPrimitive(next.mergeDigest()))).toString().toByteArray()
    }
    private fun apple(): ByteArray {
        val bytes = File(System.getProperty("parity.fixtures"), "backup/ios-reference-v7.bmbackup").readBytes()
        val inspected = AppleBackupEnvelope.inspect(bytes)
        val games = SeasonSubjects.apple(inspected.snapshot).games
        check(games.isNotEmpty())
        return bytes.withSeasonBook(SeasonBook(listOf(cup.copy(members = games.keys))))
    }

    @Test fun strictVersionAndGraphValidationBeforeWritingAnything() = source.exercise { repo, _ ->
        val raw = source.snapshot()
        val bytes = backup(raw)
        assertEquals(4, AppleWireJson.parse(bytes).jsonObject["version"]?.jsonPrimitive?.int)
        val legacy = backup(raw.copy(seasonBook = null))
        assertEquals(1, AppleWireJson.parse(legacy).jsonObject["version"]?.jsonPrimitive?.int)
        assertNull(AndroidDeviceBackup.decode(legacy).seasonBook)
        fun malformed(vararg parts: Pair<String,JsonElement>) = wire(bytes) {
            JsonObject(it + ("seasonBook" to JsonObject(it.getValue("seasonBook").jsonObject + parts)))
        }
        val damaged = listOf(
            wire(legacy) { JsonObject(it + ("seasonBook" to SeasonBackup.encode(book))) },
            wire(bytes) { JsonObject(it - "seasonBook") },
            wire(bytes) { JsonObject(it + ("seasonBook" to JsonNull)) },
            malformed("writer" to JsonPrimitive(true)),
            malformed("version" to JsonPrimitive(2)),
            malformed("playerLinks" to JsonNull),
            malformed("teamLinks" to buildJsonObject { put(source.c.id, source.b.id) }),
            malformed("teamLinks" to buildJsonObject { put(source.c.id, source.d.id) }),
            malformed("teamLinks" to buildJsonObject { put("shared:private", source.a.id) }),
            malformed("teamLinks" to buildJsonObject { put("foreign", source.a.id) }),
            malformed("cups" to buildJsonArray { addJsonObject {
                put("id", "bad")
                put("name", "损坏")
                putJsonArray("members") { add(source.first); add(source.first.uppercase()) }
            } }),
            malformed("cups" to buildJsonArray { addJsonObject {
                put("id", "bad")
                put("name", "越权")
                putJsonArray("members") { add(source.first); add("not-in-file") }
            } }),
        )
        for ((i, test) in damaged.withIndex()) {
            assertTrue("accepted damaged file $i", runCatching { repo.restoreDeviceBackup(test) }.isFailure)
            assertTrue(repo.db.dao().allGames().isEmpty())
            assertEquals(SeasonBook(), SeasonStore(repo.db).load())
        }
        repo.restoreDeviceBackup(legacy)
        assertEquals(SeasonBook(), SeasonStore(repo.db).load())
    }

    @Test fun relationOnlyMergeDoesNotRewriteGamesAndRepeatIsNoOp() = source.exercise { repo, root ->
        val snapshot = source.snapshot()
        val original = backup(snapshot.copy(seasonBook = null))
        val incoming = backup(snapshot)
        repo.restoreDeviceBackup(original)
        val prior = repo.exportDeviceBackup(source.a.id)
        val before = repo.db.dao().allGames()
        val plan = repo.previewDeviceMerge(incoming, source.a.id)
        assertTrue(plan.additions.isEmpty())
        assertEquals("合并赛会与关联", plan.selectionLabel(emptySet()))
        assertEquals(book, plan.relations(emptySet())?.book)
        assertEquals(0, repo.mergeDeviceBackup(incoming, source.a.id, plan, emptySet(), root))
        assertArrayEquals(prior, MergeRecovery.files(root).single().readBytes())
        assertEquals(before, repo.db.dao().allGames())
        assertEquals(book, SeasonStore(repo.db).load())
        val again = repo.previewDeviceMerge(incoming, source.a.id)
        assertFalse(requireNotNull(again.relations(emptySet())).changed)
        assertTrue(runCatching { repo.mergeDeviceBackup(incoming, source.a.id, again, emptySet(), root) }.isFailure)
        assertEquals(1, MergeRecovery.files(root).size)
    }

    @Test fun staleDuplicateCannotBringBackDiscardedGrouping() = source.exercise { repo, _ ->
        val snapshot = source.snapshot()
        val old = backup(snapshot)
        repo.restoreDeviceBackup(backup(snapshot.copy(seasonBook = null)))
        val first = snapshot.games.first().readGame()
        repo.pitch(first.id, PitchAction.ball, first.revision)
        val preview = repo.previewDeviceMerge(old, null)
        assertTrue(preview.rows.all { it.status == MergeStatus.DUPLICATE })
        assertEquals(SeasonBook(listOf(cup.copy(members = setOf(source.second)))), preview.relations(emptySet())?.book)
        val active = repo.previewDeviceMerge(old, null, activeGameID = source.second)
        assertFalse(requireNotNull(active.relations(emptySet())).changed)
    }

    @Test fun partialSelectionProjectsOnlyAcceptedGamesAndRejoinsAfterConfirmation() = source.exercise { repo, root ->
        val bytes = backup(source.snapshot())
        val plan = repo.previewDeviceMerge(bytes, null)
        assertEquals(plan.rows.toString(), cup.members, plan.additions)
        val only = setOf(source.first)
        val partial = SeasonBook(listOf(cup.copy(members = only)))
        assertEquals(partial, plan.relations(only)?.book)
        repo.mergeDeviceBackup(bytes, null, plan, only, root)
        assertEquals(2, repo.db.dao().allTeams().size)
        assertEquals(partial, SeasonStore(repo.db).load())
        val second = repo.previewDeviceMerge(bytes, null)
        assertEquals(setOf(source.second), second.additions)
        assertFalse(requireNotNull(second.relations(emptySet())).changed)
        repo.mergeDeviceBackup(bytes, null, second, second.additions, root)
        assertEquals(book, SeasonStore(repo.db).load())
        assertEquals(2, repo.db.dao().allGames().size)
        assertTrue(MergeRecovery.files(root).any { AndroidDeviceBackup.decode(it.readBytes()).seasonBook == partial })
    }

    @Test fun collisionKeepsLocalCupAndIdentityWhileAcceptingIndependentGames() = source.exercise { repo, root ->
        val snapshot = source.snapshot()
        val games = snapshot.games.map { it.readGame() }
        val old = SeasonBook(listOf(cup.copy(name = "同号不同名", members = setOf(source.first))))
        repo.restoreDeviceBackup(backup(source.snapshot(games.take(1), old)))
        val bytes = backup(snapshot)
        val plan = repo.previewDeviceMerge(bytes, null)
        assertTrue(requireNotNull(plan.relations(plan.additions)).summary.contains("冲突保留本机"))
        repo.mergeDeviceBackup(bytes, null, plan, plan.additions, root)
        assertEquals(book.copy(cups = old.cups), SeasonStore(repo.db).load())
        val ours = SeasonBook(listOf(SeasonCup("our-id", "本地", setOf(source.first))),
            mapOf(source.c.id to source.b.id))
        SeasonStore(repo.db).save(ours)
        val split = repo.previewDeviceMerge(bytes, null)
        val result = requireNotNull(split.relations(emptySet()))
        assertEquals(ours.teamLinks, result.book.teamLinks)
        assertTrue(result.book.playerLinks.isEmpty())
        assertEquals(ours.cups + cup.copy(members = setOf(source.second)), result.book.cups)
        repo.mergeDeviceBackup(bytes, null, split, emptySet(), root)
        assertEquals(result.book, SeasonStore(repo.db).load())
    }

    @Test fun stalePreviewAndLateFailureLeaveAllRowsAndLocalBookIntact() = source.exercise { repo, root ->
        val bytes = backup(source.snapshot())
        val failing = GameRepository(repo.db, beforeCommit = { error("injected after writes") })
        assertEquals("injected after writes", runCatching { failing.restoreDeviceBackup(bytes) }.exceptionOrNull()?.message)
        assertEquals(SeasonBook(), SeasonStore(repo.db).load())
        assertTrue(repo.db.dao().allGames().isEmpty())
        val stale = repo.previewDeviceMerge(bytes, null)
        val bookBefore = SeasonBook(listOf(SeasonCup("old", "本机空赛会", emptySet())))
        SeasonStore(repo.db).save(bookBefore)
        assertTrue(runCatching { repo.restoreDeviceBackup(bytes) }.isFailure)
        assertTrue(runCatching { repo.mergeDeviceBackup(bytes, null, stale, stale.additions, root) }.exceptionOrNull() is MergeBlocked)
        assertTrue(MergeRecovery.files(root).isEmpty())
        val fresh = repo.previewDeviceMerge(bytes, null)
        assertEquals("injected after writes", runCatching {
            failing.mergeDeviceBackup(bytes, null, fresh, fresh.additions, root)
        }.exceptionOrNull()?.message)
        assertTrue(repo.db.dao().allGames().isEmpty())
        assertTrue(repo.db.dao().allTeams().isEmpty())
        assertTrue(repo.db.dao().allOperations().isEmpty())
        assertEquals(bookBefore, SeasonStore(repo.db).load())
        assertEquals(bookBefore, AndroidDeviceBackup.decode(MergeRecovery.files(root).single().readBytes()).seasonBook)
    }

    @Test fun invalidAppleAssociationsAreRejectedBeforeAnyPreviewOrImport() = source.exercise { repo, _ ->
        val valid = apple()
        val envelope = AppleWireJson.parse(valid).jsonObject
        val bad = listOf(
            JsonObject(envelope + ("version" to JsonPrimitive(6))).toString().toByteArray(),
            wire(valid) { JsonObject(it + ("seasonBook" to JsonNull)) },
            wire(valid) { raw ->
                val games = raw.getValue("games").jsonArray.map { JsonObject(it.jsonObject + ("sharedTeamID" to JsonPrimitive(source.a.id))) }
                JsonObject(raw + ("games" to JsonArray(games)))
            },
            wire(valid) { raw ->
                val altered = JsonObject(raw.getValue("seasonBook").jsonObject + ("writer" to JsonPrimitive(true)))
                JsonObject(raw + ("seasonBook" to altered))
            },
            wire(valid) { raw ->
                val rows = JsonArray(listOf(SeasonBackup.encode(book).getValue("cups").jsonArray.first()))
                val altered = JsonObject(raw.getValue("seasonBook").jsonObject + ("cups" to rows))
                JsonObject(raw + ("seasonBook" to altered))
            },
        )
        for ((index, input) in bad.withIndex()) {
            assertTrue("preview $index", runCatching { repo.previewDeviceMerge(input, null) }.isFailure)
            assertTrue("import $index", runCatching { repo.importAppleBackup(input) }.isFailure)
        }
        assertEquals(SeasonBook(), SeasonStore(repo.db).load())
        assertTrue(repo.db.dao().allGames().isEmpty())
        assertTrue(repo.db.dao().allAppleBackups().isEmpty())
    }

    @Test fun appleOriginalIsImmutableEvenWhenRelationsAreRemoved() = source.exercise { repo, root ->
        val bytes = apple()
        val failing = GameRepository(repo.db, beforeCommit = { error("injected after writes") })
        assertEquals("injected after writes", runCatching { failing.importAppleBackup(bytes) }.exceptionOrNull()?.message)
        assertFalse(SeasonStore(repo.db).load().hasRelations)
        assertTrue(repo.db.dao().allAppleBackups().isEmpty())
        val id = repo.importAppleBackup(bytes).id
        val store = SeasonStore(repo.db)
        val loaded = store.load()
        assertTrue(loaded.hasRelations)
        assertArrayEquals(bytes, repo.exportAppleBackup(id))
        store.save(SeasonBook(), loaded)
        assertNull(AppleBackupEnvelope.inspect(repo.exportAppleBackup(id)).seasonBook)
        assertArrayEquals(bytes, repo.exportAppleBackup(id, true))
        assertTrue(repo.importAppleBackup(bytes).alreadyPresent)
        assertEquals(SeasonBook(), store.load())
        val removed = repo.exportDeviceBackup(null)
        assertNull(AndroidDeviceBackup.decode(removed).seasonBook)
        val fromDevice = repo.previewDeviceMerge(removed, null)
        assertNull(fromDevice.relations(emptySet()))
        val plan = repo.previewDeviceMerge(bytes, null)
        assertTrue(plan.rows.toString(), requireNotNull(plan.relations(emptySet())).changed)
        repo.mergeDeviceBackup(bytes, null, plan, emptySet(), root)
        assertEquals(loaded, store.load())
        assertArrayEquals(bytes, repo.exportAppleBackup(id))
    }

    @Test fun manualRosterAndPlayerChoicesAreAppliedToAliasTargetsExactlyOnce() = source.exercise { repo, root ->
        val original = source.a
        val player = original.players.first()
        val target = player.copy(id = source.id("local-player"))
        val local = original.copy(id = source.id("local-team"), players = listOf(target) + original.players.drop(1))
        repo.importRosters(listOf(local))
        val input = backup(source.snapshot())
        val review = repo.previewDeviceMerge(input, local.id)
        assertTrue(review.identities.any { it.id == original.id && local.id in it.candidates })
        assertTrue(requireNotNull(review.relations(review.additions)).book.teamLinks.isEmpty())
        val team = mapOf(original.id to local.id)
        val players = repo.previewDeviceMerge(input, local.id, choices = team)
        assertTrue(players.identities.any { it.id == player.id && target.id in it.candidates })
        val ready = repo.previewDeviceMerge(input, local.id, choices = team + (player.id to target.id))
        assertEquals(ready.rows.toString(), cup.members, ready.additions)
        val expected = book.copy(teamLinks = mapOf(source.c.id to local.id),
            playerLinks = listOf(SeasonLink(local.id, source.c.players.first().id, target.id)))
        assertEquals(expected, ready.relations(ready.additions)?.book)
        repo.mergeDeviceBackup(input, local.id, ready, ready.additions, root)
        assertEquals(expected, SeasonStore(repo.db).load())
        assertEquals(expected, AndroidDeviceBackup.decode(repo.exportDeviceBackup(local.id)).seasonBook)
        val repeated = repo.previewDeviceMerge(input, local.id)
        assertTrue(repeated.rows.toString(), repeated.rows.all { it.status == MergeStatus.DUPLICATE })
        assertFalse(requireNotNull(repeated.relations(emptySet())).changed)
    }

    @Test fun unauthorizedBindingsAndOverlappingTeamsCannotSilentlyChangeLocalGrouping() = source.exercise { repo, root ->
        val incoming = source.snapshot()
        val bytes = backup(incoming)
        val local = MatchFactory.create(source.id("other"), source.a, source.c, Rules(), source.a.id)
        repo.restoreDeviceBackup(backup(source.snapshot(listOf(local))))
        val preview = repo.previewDeviceMerge(bytes, source.a.id)
        val result = requireNotNull(preview.relations(preview.additions))
        assertTrue(result.summary, result.summary.contains("2 项冲突保留本机"))
        assertEquals(SeasonBook(cups = listOf(cup)), result.book)
        repo.mergeDeviceBackup(bytes, source.a.id, preview, preview.additions, root)
        assertEquals(result.book, SeasonStore(repo.db).load())
        val exported = AndroidDeviceBackup.decode(repo.exportDeviceBackup(source.a.id))
        val duplicate = repo.previewDeviceMerge(bytes, source.a.id)
        val changed = duplicate.protect(exported, null, listOf(source.first), SeasonBook())
        assertEquals(setOf(source.second), changed.relations(emptySet())?.book?.cups?.single()?.members)
        assertTrue(requireNotNull(changed.relations(emptySet())).book.teamLinks.isEmpty())
    }

    @Test fun oversizedBookAndPartialLargeRowReadsAreLossless() = source.exercise { repo, _ ->
        val large = SeasonBook(cups = List(5_000) { SeasonCup("local-$it", "赛会名称".repeat(16) + it, emptySet()) })
        val store = SeasonStore(repo.db)
        store.save(large)
        assertEquals(large, store.load())
        assertEquals(large, AndroidDeviceBackup.decode(repo.exportDeviceBackup(null)).seasonBook)
    }

    private suspend fun onDisk(block: suspend (LocalDatabase) -> Unit) {
        val db = LocalDatabase.open(RuntimeEnvironment.getApplication())
        try { block(db) } finally { db.close() }
    }

    @Test fun identityOnlyFileRequiresReceivableRostersAndSurvivesRoundTrip() = source.exercise { repo, root ->
        val rosters = listOf(source.a, source.c)
        val raw = AppleRosterBackup.encode(rosters, emptyList(), source.a.id, 1_790_000_000_000L)
        val links = book.copy(cups = emptyList())
        val bytes = raw.withSeasonBook(links)
        val receipt = repo.importAppleBackup(bytes)
        assertEquals(links, SeasonStore(repo.db).load())
        assertArrayEquals(bytes, repo.exportAppleBackup(receipt.id, true))
        SeasonStore(repo.db).save(SeasonBook())
        val preview = repo.previewDeviceMerge(bytes, source.a.id)
        assertTrue(preview.rows.isEmpty())
        assertEquals(links, preview.relations(emptySet())?.book)
        repo.mergeDeviceBackup(bytes, source.a.id, preview, emptySet(), root)
        assertEquals(links, SeasonStore(repo.db).load())
        assertEquals(links, AndroidDeviceBackup.decode(repo.exportDeviceBackup(source.a.id)).seasonBook)
    }

    @Test fun migrateSixPreservesOriginalFileAndDoesNotReimportAfterDeletion() = runBlocking(Dispatchers.IO) {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.noBackupFilesDir, "statistics-c.json")
        val expected = source.snapshot()
        onDisk { db -> GameRepository(db).restoreDeviceBackup(backup(expected.copy(seasonBook = null))) }
        SQLiteDatabase.openDatabase(app.getDatabasePath("baseballmaster.db").path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE season_book")
            it.execSQL("PRAGMA user_version = 6")
        }
        val raw = Json.encodeToString(book).toByteArray()
        file.writeBytes(raw)
        onDisk { db ->
            val store = SeasonStore(db)
            assertEquals(book, store.load())
            assertEquals(2, db.dao().allGames().size)
            store.save(SeasonBook(), book)
            assertTrue(runCatching { store.save(book, book) }.isFailure)
        }
        onDisk { assertEquals(SeasonBook(), SeasonStore(it).load()) }
        assertArrayEquals(raw, file.readBytes())
    }

    @Test fun malformedLegacyFileCannotBeSilentlyReplacedWhileScoringStillOpens() = runBlocking(Dispatchers.IO) {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.noBackupFilesDir, "statistics-c.json")
        val raw = byteArrayOf(-1, -3, 0)
        file.writeBytes(raw)
        onDisk { db ->
            assertTrue(db.dao().allTeams().isEmpty())
            assertTrue(runCatching { SeasonStore(db).load() }.isFailure)
            assertTrue(runCatching { GameRepository(db).exportDeviceBackup(null) }.isFailure)
        }
        assertArrayEquals(raw, file.readBytes())
    }
}
