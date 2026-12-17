package cc.baseballmaster.scorekeeper

import androidx.room.Room
import cc.baseballmaster.core.*
import java.io.File
import java.security.MessageDigest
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

/**
 * BM_IOS_FIXTURES points to contracts/fixtures/ios-320-android-090 in the iOS checkout.
 * BM_F09_OUTPUT optionally captures the verified returns for Swift. Room is closed and
 * reopened on disk between import and continuation. No Activity or Swift code runs here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class F09ExchangeTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val reportJson = Json { prettyPrint = true }
    private val gameA = "6673a046-0d66-48f9-87ba-efe93e3e0e55"
    private val at = 1_797_508_000_000L
    private val fixtures get() = System.getenv("BM_IOS_FIXTURES")

    private fun source(name: String): ByteArray {
        val input = File(fixtures, name).readBytes()
        val manifest = File(fixtures, "backup-sha256.txt")
        if (manifest.isFile) {
            val expected = manifest.readLines().single { it.endsWith("  $name") }.substringBefore(' ')
            assertEquals(name, expected, sha(input))
        }
        return input
    }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun exercise(block: suspend (String) -> Unit) {
        assumeTrue("Set BM_IOS_FIXTURES to run F09 exchange tests", !fixtures.isNullOrBlank())
        val name = "f09-${UUID.randomUUID()}.db"
        try {
            runBlocking { block(name) }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun <T> open(name: String, block: suspend (GameRepository) -> T): T {
        val database = Room.databaseBuilder(context, LocalDatabase::class.java, name).build()
        try {
            return block(GameRepository(database))
        } finally {
            database.close()
        }
    }

    private suspend fun GameRepository.games() =
        db.dao().allGames().associate { it.id to GameRepository.decode(it) }.toSortedMap()

    private fun operation(game: Game, kind: String) =
        UUID.nameUUIDFromBytes("F09/${game.id}/${game.revision}/$kind".encodeToByteArray()).toString()

    private suspend fun GameRepository.append(game: Game, command: Command): Game {
        val id = operation(game, command.kind)
        val expected = MatchEngine.apply(game, command, id)
        val next = this.command(game.id, command, game.revision, id)
        assertEquals(next, this.command(game.id, command, game.revision, id))
        assertEquals(game.journal, next.journal.dropLast(1))
        assertEquals(id, next.journal.last().id)
        assertEquals(game.historyRevisions, next.historyRevisions)
        assertEquals(game.revision + 1, next.revision)
        assertEquals(expected.situation(), next.situation())
        assertEquals(expected.totalPitches, next.totalPitches)
        assertEquals(expected.homeOrder, next.homeOrder)
        assertEquals(expected.awayOrder, next.awayOrder)
        assertEquals(expected.homePositions, next.homePositions)
        assertEquals(expected.awayPositions, next.awayPositions)
        assertEquals(expected.homeDesignatedHitterID, next.homeDesignatedHitterID)
        assertEquals(expected.awayDesignatedHitterID, next.awayDesignatedHitterID)
        assertEquals(expected.runnerPitcherIDs, next.runnerPitcherIDs)
        assertEquals(expected.walkResponsiblePitcherID, next.walkResponsiblePitcherID)
        assertEquals(expected.strikeoutResponsibleBatterID, next.strikeoutResponsibleBatterID)
        assertEquals(expected.batting, next.batting)
        assertEquals(expected.pitching, next.pitching)
        assertEquals(expected.reportFielding, next.reportFielding)
        return next
    }

    @Test fun nativeFourGamesReceiveOnlyCorrectedTeamAAndResumeAfterReopen() = exercise { name ->
        val native = source("native-games.bmandroid")
        val original = source("ios-resumed.bmbackup")
        val root = createTempDirectory("f09-recovery").toFile()
        try {
            val team = open(name) { repo ->
                val nativePreview = repo.previewDeviceMerge(native, null)
                assertEquals(nativePreview.rows.toString(), 4, nativePreview.additions.size)
                repo.restoreDeviceBackup(native)
            }
            val before = open(name) { repo ->
                val dao = repo.db.dao()
                val initial = repo.games()
                assertEquals(4, initial.size)
                assertEquals(2, initial.getValue(gameA).journal.size)
                val others = dao.allGames().filterNot { it.id == gameA }.associateBy { it.id }
                val teams = dao.allTeams().associateBy { it.id }
                val local = repo.exportDeviceBackup(team)
                val preview = repo.previewDeviceMerge(original, team)
                assertEquals(gameA, preview.rows.single().id)
                assertEquals(MergeStatus.CONTINUATION, preview.rows.single().status)
                assertTrue(preview.additions.isEmpty())
                val selected = setOf(gameA)
                assertTrue(runCatching { repo.mergeDeviceBackup(original, team, preview, selected, root) }.isFailure)
                assertArrayEquals(local, repo.exportDeviceBackup(team))
                assertEquals(1, repo.mergeDeviceBackup(original, team, preview, selected, root, confirmed = selected))
                assertArrayEquals(local, MergeRecovery.files(root).single().readBytes())
                assertEquals(teams, dao.allTeams().associateBy { it.id })
                assertEquals(others, dao.allGames().filterNot { it.id == gameA }.associateBy { it.id })
                assertEquals(initial.keys, repo.games().keys)
                assertEquals(MergeStatus.DUPLICATE, repo.previewDeviceMerge(original, team).rows.single().status)
                initial
            }
            open(name) { repo ->
                val resumed = repo.games().getValue(gameA)
                assertEquals(sha(original), resumed.appleSourceID)
                assertEquals(3, resumed.journal.size)
                assertEquals(1, resumed.inning)
                assertTrue(resumed.isTop)
                assertEquals(1, resumed.awayRuns)
                assertEquals(0, resumed.homeRuns)
                assertEquals(2, resumed.awayHits)
                assertEquals(2, resumed.homeErrors)
                val catcher = resumed.fieldingPositions.getValue(2)
                assertEquals(1, resumed.reportFielding.getValue(catcher).passedBalls)
                assertEquals(1, resumed.reportFielding.getValue(catcher).errors)
                assertEquals(1, resumed.pitching.getValue(resumed.pitcher.id).runs)
                assertEquals(0, resumed.pitching.getValue(resumed.pitcher.id).earnedRuns)
                assertSingleWithError(resumed, 8)
                assertEquals(9, resumed.historyRevisions.single().previousRecords.last().command.followUps.single().errorPosition)
                val after = repo.append(resumed, Command("pitch", pitch = PitchAction.calledStrike, at = at))
                assertEquals(1, after.strikes)
                assertSingleWithError(after, 8)
                assertEquals(before - gameA, repo.games() - gameA)
                repo.export("ios-resumed", original, team, before, resumed, after, native)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun assertSingleWithError(game: Game, position: Int) {
        val single = game.journal.last { it.command.kind == "play" }
        assertEquals(Outcome.single, single.command.outcome)
        assertEquals(position, single.command.followUps.single().errorPosition)
        assertEquals(listOf(null, null, single.batterID), game.bases)
        assertEquals(game.pitcher.id, game.runnerPitcherIDs[single.batterID])
        for (p in listOf(8, 9)) {
            val errors = game.reportFielding[game.fieldingPositions.getValue(p)]?.errors ?: 0
            assertEquals(if (p == position) 1 else 0, errors)
        }
    }

    private fun appleCase(label: String, count: Int, block: suspend GameRepository.(ByteArray, String?, Map<String, Game>, Game) -> Unit) =
        exercise { name ->
            val bytes = source("$label.bmbackup")
            val (team, initial) = open(name) { repo ->
                val receipt = repo.importAppleBackup(bytes)
                assertFalse(receipt.alreadyPresent)
                assertEquals(count, receipt.gameCount)
                assertEquals(sha(bytes), receipt.id)
                assertArrayEquals(bytes, repo.exportAppleBackup(receipt.id))
                receipt.currentTeamID to repo.games()
            }
            open(name) { repo ->
                assertTrue(repo.importAppleBackup(bytes).alreadyPresent)
                assertEquals(initial, repo.games())
                assertEquals(count, initial.size)
                repo.block(bytes, team, initial, initial.values.single { !it.isFinal })
            }
        }

    @Test fun e9ContinuesAndReturnsOriginalThenCorrectedFieldingCredit() = appleCase("ios-e9", 1) { bytes, team, initial, game ->
        assertSingleWithError(game, 9)
        assertEquals(1, game.awayHits)
        assertEquals(1, game.homeErrors)
        val after = append(game, Command("pitch", pitch = PitchAction.calledStrike, at = at))
        assertSingleWithError(after, 9)
        export("ios-e9", bytes, team, initial, game, after)

        val play = after.journal.first().command
        val replacement = play.copy(followUps = listOf(play.followUps.single().copy(errorPosition = 8)))
        val reason = "守备责任由右外野手改为中外野手"
        val id = operation(after, "correct")
        suspend fun edit() = correct(after.id, 0, replacement, reason, after.revision, operationID = id)
        val corrected = edit()
        assertEquals(corrected, edit())
        assertSingleWithError(corrected, 8)
        assertEquals(1, corrected.homeErrors)
        assertEquals(1, corrected.awayHits)
        assertEquals(after.journal.last(), corrected.journal.last())
        assertEquals(after.situation(), corrected.situation())
        assertEquals(after.pitching, corrected.pitching)
        assertEquals(after.batting, corrected.batting)
        assertEquals(after.runnerPitcherIDs, corrected.runnerPitcherIDs)
        val audit = corrected.historyRevisions.single()
        assertEquals(reason, audit.reason)
        assertEquals(after.journal, audit.previousRecords)
        assertEquals(corrected.journal.map { it.id }.toSet(), audit.appliedOperationIDs)
        export("ios-e9-corrected", bytes, team, initial, after, corrected)
    }

    @Test fun iphoneSeasons() = seasons("ios-seasons")
    @Test fun ipadSeasons() = seasons("ipad-seasons")

    private fun seasons(label: String) = appleCase(label, 2) { bytes, team, initial, game ->
        val final = initial.values.single { it.isFinal }
        assertEquals(2025, MatchDates.year(final))
        assertEquals(2026, MatchDates.year(game))
        assertTrue(game.isTop)
        assertEquals(1, game.balls)
        assertEquals(game.awayDesignatedHitterID, game.batter.id)
        val relief = game.home.players.first { it.id !in game.fieldingPositions.values && it.id !in game.homeOrder.orEmpty() }
        val dh = game.away.players.first { it.id !in game.awayPositions.orEmpty().values && it.id !in game.battingOrder }
        val changed = append(game, Command("pitcher", playerID = relief.id, at = at))
        assertEquals(relief.id, changed.pitcher.id)
        assertEquals(game.homeDesignatedHitterID, changed.homeDesignatedHitterID)
        val replaced = append(changed, Command("batter", playerID = dh.id, at = at + 1000))
        assertEquals(dh.id, replaced.awayDesignatedHitterID)
        assertEquals(dh.id, replaced.batter.id)
        assertEquals(game.battingOrder.map { if (it == game.batter.id) dh.id else it }, replaced.battingOrder)
        val after = append(replaced, Command("pitch", pitch = PitchAction.calledStrike, at = at + 2000))
        assertEquals(1, after.strikes)
        assertEquals(1, after.balls)
        assertEquals(2, after.totalPitches)
        assertEquals(game.pitching.getValue(game.pitcher.id), after.pitching.getValue(game.pitcher.id))
        assertEquals(1, after.pitching.getValue(relief.id).pitches)
        assertEquals(1, after.pitching.getValue(relief.id).strikes)
        assertEquals(final, games().getValue(final.id))
        export(label, bytes, team, initial, game, after)
    }

    @Test fun appleReturnRestoresTheExistingStrikeAndContinuesOnce() = exercise { name ->
        val input = source("apple-return.bmandroid")
        val embedded = AndroidDeviceBackup.decode(input).appleBackups.single()
        val original = Base64.getDecoder().decode(embedded.original)
        val team = open(name) { it.restoreDeviceBackup(input) }
        open(name) { repo ->
            assertArrayEquals(Base64.getDecoder().decode(embedded.current), repo.exportAppleBackup(embedded.id))
            val initial = repo.games()
            val game = initial.values.single()
            assertEquals(1, game.balls)
            assertEquals(1, game.strikes)
            val after = repo.append(game, Command("pitch", pitch = PitchAction.ball, at = at))
            assertEquals(2, after.balls)
            assertEquals(1, after.strikes)
            assertEquals(3, after.totalPitches)
            repo.export("apple-return", original, team, initial, game, after, input)
        }
    }

    @Test fun recomputingTheDigestCannotAuthorizeAChangedAndroidProjection() = exercise { name ->
        val input = source("apple-return.bmandroid")
        val envelope = AppleWireJson.parse(input).jsonObject
        val snapshot = AppleWireJson.parse(Base64.getDecoder().decode(envelope.getValue("payload").jsonPrimitive.content)).jsonObject
        val row = snapshot.getValue("games").jsonArray.single().jsonObject
        val game = GameJson.parseToJsonElement(row.getValue("payload").jsonPrimitive.content).jsonObject
        assertEquals(1, game.getValue("balls").jsonPrimitive.int)
        val forged = JsonObject(game + ("balls" to JsonPrimitive(2)))
        val altered = JsonObject(row + ("payload" to JsonPrimitive(forged.toString())))
        val payload = JsonObject(snapshot + ("games" to JsonArray(listOf(altered)))).toString().encodeToByteArray()
        val tampered = JsonObject(envelope + mapOf(
            "payload" to JsonPrimitive(Base64.getEncoder().encodeToString(payload)),
            "checksum" to JsonPrimitive(sha(payload)),
        )).toString().encodeToByteArray()
        open(name) { repo ->
            assertTrue(runCatching { repo.restoreDeviceBackup(tampered) }.isFailure)
            val preview = runCatching { repo.previewDeviceMerge(tampered, null) }
            assertTrue(preview.isFailure || preview.getOrThrow().rows.single().status == MergeStatus.UNSUPPORTED)
            assertTrue(repo.games().isEmpty())
            assertTrue(repo.db.dao().allTeams().isEmpty())
            assertTrue(repo.db.dao().allOperations().isEmpty())
            assertTrue(repo.db.dao().allAppleBackups().isEmpty())
            repo.restoreDeviceBackup(input)
            assertEquals(1, repo.games().values.single().balls)
        }
    }

    private suspend fun GameRepository.export(
        label: String, original: ByteArray, team: String?, before: Map<String, Game>,
        resumed: Game, after: Game, deviceInput: ByteArray? = null,
    ) {
        val id = sha(original)
        val final = games()
        val current = exportAppleBackup(id)
        val whole = exportDeviceBackup(team)
        assertEquals(before.keys, final.keys)
        assertEquals(after, final.getValue(after.id))
        assertFalse(original.contentEquals(current))
        assertArrayEquals(original, exportAppleBackup(id, original = true))
        assertTrue(importAppleBackup(original).alreadyPresent)
        assertArrayEquals(current, exportAppleBackup(id))
        assertEquals(final, games())
        val snapshot = AndroidDeviceBackup.decode(whole)
        assertEquals(team, snapshot.currentTeamID)
        assertEquals(final.keys, snapshot.games.map { it.id }.toSet())
        verifySource(snapshot, original, current)
        val name = "return-${UUID.randomUUID()}.db"
        try {
            open(name) { restored ->
                assertEquals(team, restored.restoreDeviceBackup(whole))
                assertEquals(final, restored.games())
                assertArrayEquals(original, restored.exportAppleBackup(id, original = true))
                assertArrayEquals(current, restored.exportAppleBackup(id))
            }
        } finally {
            context.deleteDatabase(name)
        }

        val output = System.getenv("BM_F09_OUTPUT")?.takeIf { it.isNotBlank() } ?: return
        val directory = File(output, label)
        check(directory.isDirectory || directory.mkdirs())
        val report = buildJsonObject {
            put("case", label)
            put("gameID", after.id)
            put("originalSHA256", id)
            if (deviceInput != null) put("deviceInputSHA256", sha(deviceInput))
            put("currentSHA256", sha(current))
            put("wholeSHA256", sha(whole))
            put("appleSources", GameJson.encodeToJsonElement(snapshot.appleSources))
            put("before", JsonArray(before.values.map { summary(it) }))
            put("beforeAndroidAction", summary(resumed))
            put("after", JsonArray(final.values.map { summary(it) }))
        }
        val files = mapOf(
            "current.bmbackup" to current,
            "whole.bmandroid" to whole,
            "report.json" to reportJson.encodeToString(JsonObject.serializer(), report).encodeToByteArray(),
        )
        files.forEach { (file, data) -> File(directory, file).writeBytes(data) }
        File(directory, "sha256.txt").writeText(files.entries.joinToString("\n", postfix = "\n") {
            "${sha(it.value)}  ${it.key}"
        })
    }

    // Mirror the wire invariants checked by Swift AndroidSourceReturn.recover and verifySource.
    private fun verifySource(device: DeviceSnapshot, original: ByteArray, current: ByteArray) {
        val source = device.appleBackups.single()
        assertEquals(sha(original), source.id)
        assertArrayEquals(original, Base64.getDecoder().decode(source.original))
        assertArrayEquals(current, Base64.getDecoder().decode(source.current))
        val initial = AppleBackupEnvelope.inspect(original).snapshot
        val latest = AppleBackupEnvelope.inspect(current).snapshot
        assertEquals(initial - "games", latest - "games")
        val oldGames = initial.getValue("games").jsonArray.map { it.jsonObject }
        val newGames = latest.getValue("games").jsonArray.map { it.jsonObject }
        assertEquals(oldGames.map { it["id"] }, newGames.map { it["id"] })
        val projection = AppleSourceBackup.validateLineage(original, current).games(source.id).associateBy { it.id }
        assertEquals(source.gameCount, projection.size)
        assertEquals(projection.keys.associateWith { source.id }, device.appleSources.associate { it.gameID to it.backupID })
        assertTrue(device.drafts.none { it.gameID in projection })
        for ((old, stored) in oldGames.zip(newGames)) {
            val id = stored.getValue("id").jsonPrimitive.content.lowercase()
            val row = device.games.single { it.id == id }
            assertTrue(row.payloadVersion in 4..5)
            assertEquals(stored.getValue("revision").jsonPrimitive.long, row.revision)
            val game = GameJson.decodeFromString<Game>(row.payload)
            assertEquals(source.id, game.appleSourceID)
            assertEquals(projection.getValue(id), game)
            assertEquals(stored.getValue("ourTeamID").jsonPrimitive.content.lowercase(), game.ourTeamID)
            assertNull(game.postgameSharingChoice?.teamID)
            assertNull(game.postgameSharingChoice?.teamName)
            assertEquals(game.journal.size, game.cursor)
            assertEquals(game.journal.map { it.id }, game.entries.map { it.id })
            for ((record, event) in game.journal.zip(game.entries)) {
                assertEquals(record.command.at, event.at)
                assertEquals(record.command.kind, event.kind)
                assertEquals(record.command.pitch, event.action)
                assertEquals(record.command.followUps, event.followUps)
            }
            val oldState = old.getValue("state").jsonObject
            val state = stored.getValue("state").jsonObject
            fun JsonObject.operations() = getValue("historyJournal").jsonObject.getValue("operations").jsonArray
            val prior = oldState.operations()
            val operations = state.operations()
            assertEquals(game.journal.map { it.id }, operations.map { it.jsonObject.getValue("id").jsonPrimitive.content.lowercase() })
            val revisions = state["correctionRevisions"]?.jsonArray.orEmpty()
            val oldRevisions = oldState["correctionRevisions"]?.jsonArray.orEmpty()
            assertEquals(oldRevisions, revisions.take(oldRevisions.size))
            assertEquals(game.historyRevisions.size, revisions.size)
            // A corrected play keeps the unmodified source operations, eventIDs and logIDs in previousJournal.
            val preserved = revisions.getOrNull(oldRevisions.size)?.jsonObject?.get("previousJournal")
                ?.jsonObject?.getValue("operations")?.jsonArray ?: operations
            assertEquals(prior, preserved.take(prior.size))
            if (game.isFinal) assertEquals(old, stored)
        }
    }

    private fun summary(game: Game): JsonObject {
        val fields = setOf(
            "id", "revision", "appleSourceID", "ourTeamID", "isFinal", "isScheduled", "playedAt", "scheduledAt",
            "home", "away", "homeOrder", "awayOrder", "homeBatterIndex", "awayBatterIndex", "homePositions", "awayPositions",
            "homeDesignatedHitterID", "awayDesignatedHitterID", "homePitcherID", "awayPitcherID", "exitedPlayers",
            "balls", "strikes", "outs", "inning", "isTop", "appearancePitches", "totalPitches", "bases",
            "homeRuns", "awayRuns", "homeHits", "awayHits", "homeErrors", "awayErrors", "homeRunsByInning", "awayRunsByInning",
            "runnerPitcherIDs", "unearnedRunnerIDs", "automaticRunnerIDs", "walkResponsiblePitcherID",
            "strikeoutResponsibleBatterID", "batting", "pitching", "pitcherInnings", "statisticsIncomplete",
        )
        fun records(items: List<RecordedCommand>) = buildJsonArray {
            for (record in items) addJsonObject {
                put("id", record.id)
                put("kind", record.command.kind)
                put("batterID", record.batterID)
                put("at", record.command.at)
                put("followUps", GameJson.encodeToJsonElement(record.command.followUps))
                record.command.pitch?.let { put("pitch", it.name) }
                record.command.playerID?.let { put("playerID", it) }
                record.command.outcome?.let { put("outcome", it.name) }
            }
        }
        return buildJsonObject {
            GameJson.encodeToJsonElement(game).jsonObject.filterKeys { it in fields }.forEach { (key, value) -> put(key, value) }
            put("seasonYear", MatchDates.year(game))
            put("fielding", GameJson.encodeToJsonElement(game.reportFielding))
            put("operationCount", game.journal.size)
            put("operations", records(game.journal))
            put("correctionCount", game.historyRevisions.size)
            putJsonArray("corrections") {
                for (revision in game.historyRevisions) addJsonObject {
                    put("id", revision.id)
                    put("at", revision.at)
                    put("reason", revision.reason)
                    put("appliedOperationIDs", GameJson.encodeToJsonElement(revision.appliedOperationIDs))
                    put("previousOperations", records(revision.previousRecords))
                }
            }
        }
    }
}
