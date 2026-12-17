package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.io.File
import java.math.BigDecimal
import java.util.Base64
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Non-empty Room merges from the synthetic v7 fixtures in BM_IOS_FIXTURES. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class F09AppleMergeTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val fixtures get() = System.getenv("BM_IOS_FIXTURES")
    private val dbName = "merge-apple-${UUID.randomUUID()}.db"
    private fun bytes(label: String) = File(fixtures, "$label.bmbackup").readBytes()

    private fun exercise(block: suspend (File) -> Unit) {
        assumeTrue("Set BM_IOS_FIXTURES to run F09 merge tests", !fixtures.isNullOrBlank())
        val root = createTempDirectory("apple-merge").toFile()
        try {
            runBlocking { block(root) }
        } finally {
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    private suspend fun <T> reopen(block: suspend (GameRepository) -> T): T {
        val db = LocalDatabase.open(context, dbName)
        try {
            return block(GameRepository(db))
        } finally {
            db.close()
        }
    }

    private suspend fun GameRepository.games() =
        db.dao().allGames().associate { it.id to GameRepository.decode(it) }

    private fun id(label: String) = UUID.nameUUIDFromBytes("F09/v7/$label".encodeToByteArray()).toString()

    // Generate one shared roster and a separate game, journal, appearance, event and log namespace
    // for each day. The same day on both devices always describes the same original opening.
    private fun schedule(days: List<Int>): ByteArray {
        val input = bytes("ios-e9")
        val envelope = AppleWireJson.parse(input).jsonObject
        val snapshot = AppleBackupEnvelope.inspect(input).snapshot
        val template = snapshot.getValue("games").jsonArray.single().jsonObject
        val rosters = AppleSourceBackup.prepare(input).teams()
        val rosterIDs = rosters.flatMap { team -> listOf(team.id) + team.players.map { it.id } }.toSet()
        val dates = setOf("updatedAt", "scheduledAt", "playedAt", "startedAt", "createdAt", "timestamp", "clockRunningSince")
        val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        fun remapID(value: String, day: Int): String {
            if (!uuid.matches(value)) return value
            val key = value.lowercase()
            val scope = if (key in rosterIDs) "roster" else "game-$day"
            return id("$scope/$key").uppercase()
        }
        fun rewrite(value: JsonElement, day: Int, field: String = ""): JsonElement = when (value) {
            is JsonArray -> JsonArray(value.map { rewrite(it, day, field) })
            is JsonObject -> JsonObject(value.entries.associate { (key, child) ->
                remapID(key, day) to rewrite(child, day, key)
            })
            is JsonPrimitive -> when {
                value == JsonNull -> value
                field == "checkpoint" -> {
                    val checkpoint = AppleWireJson.parse(Base64.getDecoder().decode(value.content))
                    val data = rewrite(checkpoint, day).toString().encodeToByteArray()
                    JsonPrimitive(Base64.getEncoder().encodeToString(data))
                }
                field == "seasonID" -> JsonPrimitive("2025")
                field in dates -> JsonPrimitive(BigDecimal(value.content) - BigDecimal.valueOf((390L - day) * 86400))
                value.isString -> JsonPrimitive(remapID(value.content, day))
                else -> value
            }
        }
        val transformed = rewrite(JsonObject(snapshot - "games"), 0).jsonObject
        val games = JsonArray(days.map { rewrite(template, it) })
        val season = buildJsonObject { put("id", "2025"); put("name", "2025 年") }
        val payload = JsonObject(transformed + mapOf(
            "games" to games, "seasons" to JsonArray(listOf(season)),
        )).toString().encodeToByteArray()
        return JsonObject(envelope + mapOf(
            "payload" to JsonPrimitive(Base64.getEncoder().encodeToString(payload)),
            "checksum" to JsonPrimitive(payload.mergeDigest()),
        )).toString().encodeToByteArray()
    }

    private fun append(source: AppleSourceBackup, game: Game, action: PitchAction): ByteArray =
        source.appendPitch(game.id, action, id("${game.id}/$action"), game.updatedAt + 1000).export()

    @Test fun twentyPlusEightKeepsTheLocalBranchAndAddsOnlyFiveEvenAfterRenameAndRestart() = exercise { root ->
        val local = AppleSourceBackup.prepare(schedule((1..20).toList()))
        val incoming = AppleSourceBackup.prepare(schedule(listOf(1, 2, 3, 21, 22, 23, 24, 25)))
        val team = local.currentTeamID
        val existing = local.games()
        val conflict = existing[2]
        val duplicate = existing.take(2).map { it.id }.toSet()
        val new = incoming.games().drop(3).map { it.id }.toSet()
        val twenty = append(local, conflict, PitchAction.ball)
        val eight = append(incoming, incoming.games()[2], PitchAction.calledStrike)
        val transmitted = File(root, "incoming.bmbackup").apply { writeBytes(eight) }
        val (unchanged, exported) = reopen { repo ->
            val dao = repo.db.dao()
            assertEquals(20, repo.importAppleBackup(twenty).gameCount)
            val rows = dao.allGames().associateBy { it.id }
            val before = repo.exportDeviceBackup(team)
            val plan = repo.previewDeviceMerge(transmitted.readBytes(), team)
            assertEquals(8, plan.rows.size)
            assertEquals(new, plan.additions)
            assertEquals(5, plan.additions.size)
            assertEquals(duplicate, plan.rows.filter { it.status == MergeStatus.DUPLICATE }.map { it.id }.toSet())
            assertEquals(conflict.id, plan.rows.single { it.status == MergeStatus.CONFLICT }.id)
            assertTrue(plan.confirmations.isEmpty())
            assertTrue(MergeRecovery.files(root).isEmpty())
            assertArrayEquals(before, repo.exportDeviceBackup(team))
            val failure = IllegalStateException("F09 rollback after source and game insertion")
            val failing = GameRepository(repo.db, beforeCommit = { throw failure })
            val blocked = runCatching { failing.mergeDeviceBackup(eight, team, plan, new, root) }.exceptionOrNull()
            assertEquals(failure.message, blocked?.message)
            assertArrayEquals(before, MergeRecovery.files(root).single().readBytes())
            assertArrayEquals(before, repo.exportDeviceBackup(team))
            assertEquals(rows, dao.allGames().associateBy { it.id })
            assertEquals(20, dao.allAppleGameSources().size)
            assertEquals(1, dao.allAppleBackups().size)
            val firstNew = incoming.games().first { it.id in new }
            assertNull(dao.appleOriginalOperation(firstNew.journal.first().id))

            assertEquals(5, repo.mergeDeviceBackup(eight, team, plan, plan.additions, root))
            assertEquals(25, dao.allAppleGameSources().size)
            assertEquals(25, dao.allGames().size)
            rows.forEach { (gameID, row) -> assertEquals(row, dao.game(gameID)) }
            val merged = repo.games()
            assertEquals(25, merged.values.map { MatchDates.localPlayedAt(it)?.toLocalDate() }.distinct().size)
            assertTrue(merged.values.all { MatchDates.year(it) == 2025 })
            assertEquals(1, merged.getValue(conflict.id).balls)
            assertEquals(0, merged.getValue(conflict.id).strikes)
            assertEquals(listOf(5, 20), dao.allAppleBackups().map { it.gameCount }.sorted())
            val selected = requireNotNull(merged.getValue(firstNew.id).appleSourceID)
            assertEquals(new, AppleSourceBackup.prepare(repo.exportAppleBackup(selected)).games().map { it.id }.toSet())
            rows to repo.exportDeviceBackup(team)
        }
        val renamed = File(root, "另一台设备.bmbackup")
        check(transmitted.renameTo(renamed))
        reopen { repo ->
            val retry = repo.previewDeviceMerge(renamed.readBytes(), team)
            assertTrue(retry.additions.isEmpty())
            assertTrue(retry.confirmations.isEmpty())
            assertEquals(7, retry.rows.count { it.status == MergeStatus.DUPLICATE })
            assertEquals(conflict.id, retry.rows.single { it.status == MergeStatus.CONFLICT }.id)
            assertTrue(runCatching { repo.mergeDeviceBackup(eight, team, retry, new, root) }.exceptionOrNull() is MergeBlocked)
            assertEquals(25, repo.games().size)
            unchanged.forEach { (gameID, row) -> assertEquals(row, repo.db.dao().game(gameID)) }
            assertArrayEquals(exported, repo.exportDeviceBackup(team))
        }
        System.getenv("BM_F09_MERGE_OUTPUT")?.takeIf { it.isNotBlank() }?.let { path ->
            val folder = File(path)
            check(folder.isDirectory || folder.mkdirs())
            val files = mapOf(
                "before-20.bmbackup" to twenty,
                "incoming-8.bmbackup" to eight,
                "merged-25.bmandroid" to exported,
            )
            files.forEach { (name, bytes) -> File(folder, name).writeBytes(bytes) }
            File(folder, "sha256.txt").writeText(files.entries.joinToString("\n", postfix = "\n") {
                "${it.value.mergeDigest()}  ${it.key}"
            })
        }
    }

    @Test fun iphoneOnlyImportsTheSelectedSeasonAndCanResume() = oneSeason("ios-seasons")
    @Test fun ipadOnlyImportsTheSelectedSeasonAndCanResume() = oneSeason("ipad-seasons")

    private fun oneSeason(label: String) = exercise { root ->
        val file = bytes(label)
        val input = AppleSourceBackup.prepare(file)
        val selected = input.games().single { !it.isFinal }
        val omitted = input.games().single { it.isFinal }
        val (team, source) = reopen { repo ->
            val team = repo.createTeam("本机保留队", "原球员,1").id
            val plan = repo.previewDeviceMerge(file, team)
            assertEquals(setOf(omitted.id, selected.id), plan.additions)
            assertEquals(1, repo.mergeDeviceBackup(file, team, plan, setOf(selected.id), root))
            val dao = repo.db.dao()
            assertNull(dao.game(omitted.id))
            omitted.journal.forEach { assertNull(dao.appleOriginalOperation(it.id)) }
            val subset = dao.allAppleBackups().single()
            assertEquals(1, subset.gameCount)
            assertEquals(subset.original.mergeDigest(), subset.id)
            assertFalse(file.contentEquals(subset.original))
            val snapshot = AppleBackupEnvelope.inspect(subset.original).snapshot
            assertEquals(listOf("2026"), snapshot.getValue("seasons").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
            assertEquals(selected.id, AppleSourceBackup.prepare(subset.original).games().single().id)
            team to subset.id
        }
        reopen { repo ->
            val old = repo.games().values.single()
            assertEquals(selected.copy(appleSourceID = source), old)
            val next = repo.command(old.id, Command("pitch", pitch = PitchAction.calledStrike, at = old.updatedAt + 1000),
                old.revision, id("$label/pitch"))
            assertEquals(old.strikes + 1, next.strikes)
            val original = repo.exportAppleBackup(source, original = true)
            assertEquals(next, AppleSourceBackup.validateLineage(original, repo.exportAppleBackup(source)).games(source).single())
            val whole = AndroidDeviceBackup.decode(repo.exportDeviceBackup(team))
            assertEquals(team, whole.currentTeamID)
            assertEquals(selected.id, whole.games.single().id)
            assertEquals(selected.id, whole.appleSources.single().gameID)
            val again = repo.previewDeviceMerge(file, team)
            assertEquals(setOf(omitted.id), again.additions)
            assertEquals(MergeStatus.DUPLICATE, again.rows.single { it.id == selected.id }.status)
        }
    }

    @Test fun continueOneOfTwoLinkedGamesThenScoreTheUnselectedGameAfterReopen() = resumeLinked(false)
    @Test fun nativeIdentityLinksAreKeptWhenOneUpdatedGameNeedsASeparateSource() = resumeLinked(true)

    private fun resumeLinked(separateSource: Boolean) = exercise { root ->
        val original = schedule(listOf(1, 2))
        val source = AppleSourceBackup.prepare(original)
        val (selected, other) = source.games()
        val pitch = append(source, selected, PitchAction.ball)
        val incoming = if (!separateSource) pitch else {
            val envelope = AppleWireJson.parse(pitch).jsonObject
            val snapshot = AppleBackupEnvelope.inspect(pitch).snapshot
            val games = snapshot.getValue("games").jsonArray.toMutableList()
            val link = buildJsonObject {
                put("sourceID", id("observed").uppercase())
                put("localID", selected.home.id.uppercase())
            }
            games[0] = JsonObject(games[0].jsonObject + ("backupLinks" to JsonArray(listOf(link))))
            val data = JsonObject(snapshot + ("games" to JsonArray(games))).toString().toByteArray()
            JsonObject(envelope + mapOf("payload" to JsonPrimitive(Base64.getEncoder().encodeToString(data)),
                "checksum" to JsonPrimitive(data.mergeDigest()))).toString().toByteArray()
        }
        val team = source.currentTeamID
        reopen { repo ->
            repo.importAppleBackup(original)
            val plan = repo.previewDeviceMerge(incoming, team)
            assertEquals(setOf(selected.id), plan.confirmations)
            assertTrue(plan.additions.isEmpty())
            assertEquals(MergeStatus.DUPLICATE, plan.rows.single { it.id == other.id }.status)
            val before = repo.exportDeviceBackup(team)
            assertEquals(1, repo.mergeDeviceBackup(incoming, team, plan, plan.confirmations, root, confirmed = plan.confirmations))
            assertArrayEquals(before, MergeRecovery.files(root).single().readBytes())
        }
        val exported = reopen { repo ->
            val saved = repo.games()
            assertEquals(setOf(selected.id, other.id), saved.keys)
            val continued = saved.getValue(selected.id)
            assertEquals(selected.journal, continued.journal.dropLast(1))
            assertEquals(1, continued.balls)
            val retained = saved.getValue(other.id)
            if (separateSource) {
                assertNotEquals(continued.appleSourceID, retained.appleSourceID)
                val current = repo.exportAppleBackup(requireNotNull(continued.appleSourceID))
                val record = AppleBackupEnvelope.inspect(current).snapshot.getValue("games").jsonArray.single()
                val link = record.jsonObject.getValue("backupLinks").jsonArray.single().jsonObject
                assertEquals(id("observed").uppercase(), link.getValue("sourceID").jsonPrimitive.content)
                assertTrue(repo.db.dao().allTeams().all { GameJson.decodeFromString<Team>(it.payload).backupLinks.isEmpty() })
            } else assertEquals(source.digest, retained.appleSourceID)
            // A split may assign a different digest, but may not change the other game's facts.
            assertEquals(other.copy(appleSourceID = retained.appleSourceID), retained)
            val next = repo.command(other.id, Command("pitch", pitch = PitchAction.calledStrike, at = other.updatedAt + 1000),
                other.revision, id("second/strike"))
            assertEquals(1, next.strikes)
            assertEquals(continued, repo.games().getValue(continued.id))
            assertTrue(repo.previewDeviceMerge(incoming, team).rows.all { it.status == MergeStatus.DUPLICATE })
            repo.exportDeviceBackup(team)
        }
        val snapshot = AndroidDeviceBackup.decode(exported)
        assertEquals(setOf(selected.id, other.id), snapshot.appleSources.map { it.gameID }.toSet())
        assertEquals(2, snapshot.appleBackups.sumOf { it.gameCount })
        for (backup in snapshot.appleBackups) {
            val baseline = Base64.getDecoder().decode(backup.original)
            val latest = Base64.getDecoder().decode(backup.current)
            val restored = AppleSourceBackup.validateLineage(baseline, latest).games(backup.id)
            assertEquals(snapshot.appleSources.filter { it.backupID == backup.id }.map { it.gameID }.toSet(),
                restored.map { it.id }.toSet())
        }
    }
}
