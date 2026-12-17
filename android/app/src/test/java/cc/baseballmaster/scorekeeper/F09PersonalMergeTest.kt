package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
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
class F09PersonalMergeTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val name = "personal-${UUID.randomUUID()}.db"
    private val fixture by lazy {
        File(System.getProperty("parity.fixtures"), "backup/ios-correction-reference.bmbackup").readBytes()
    }
    private val input by lazy { AppleSourceBackup.prepare(fixture) }
    private val team by lazy { input.teams().single { !it.isOpponent } }
    private val game by lazy { input.games().single() }
    private val season = buildJsonObject { put("id", "2025"); put("name", "2025 年") }
    private val recordID = "f0900000-0000-0000-0000-000000000001"
    private val otherID = "f0900000-0000-0000-0000-000000000002"

    private fun exercise(block: suspend (File) -> Unit) {
        val root = createTempDirectory("personal-merge").toFile()
        try {
            runBlocking { block(root) }
        } finally {
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    private suspend fun <T> open(block: suspend (GameRepository) -> T): T {
        val db = LocalDatabase.open(context, name)
        try {
            return block(GameRepository(db))
        } finally {
            db.close()
        }
    }

    // Swift PlayerGameRecord uses Foundation seconds and a complete BattingLine.
    private fun record(id: String, hits: Int = 2) = buildJsonObject {
        put("id", id.uppercase())
        put("playerID", team.players.first().id.uppercase())
        put("seasonID", "2025")
        put("date", 770_000_000.125)
        put("opponent", "合成山猫")
        put("result", "胜")
        put("batting", GameJson.encodeToJsonElement(BattingLine(
            plateAppearances = 4, atBats = 3, hits = hits, doubles = 1, runs = 1,
            runsBattedIn = 1, walks = 1, stolenBases = 1,
        )))
    }

    private fun source(hits: Int = 2): ByteArray {
        val raw = AppleBackupEnvelope.inspect(fixture).snapshot
        val payload = JsonObject(raw + mapOf(
            "seasons" to JsonArray(raw.getValue("seasons").jsonArray + season),
            // Two legitimate entries can have identical data and differ only by their own IDs.
            "playerGameRecords" to JsonArray(listOf(record(recordID, hits), record(otherID))),
        )).toString().encodeToByteArray()
        return JsonObject(AppleWireJson.parse(fixture).jsonObject + mapOf(
            "checksum" to JsonPrimitive(payload.mergeDigest()),
            "payload" to JsonPrimitive(Base64.getEncoder().encodeToString(payload)),
        )).toString().encodeToByteArray()
    }

    private fun DeviceMergePreview.personal(id: String) = rows.single { it.personal && it.id.endsWith(id, true) }

    @Test fun independentRecordAloneSurvivesReopenAndAConflictingVersionCannotReplaceIt() = exercise { root ->
        val file = source()
        val sourceID = open { repo ->
            val plan = repo.previewDeviceMerge(file, null)
            assertEquals(2, plan.rows.count { it.personal })
            assertEquals(MergeStatus.NEW, plan.personal(recordID).status)
            assertEquals(MergeStatus.NEW, plan.personal(otherID).status)
            val selected = setOf(plan.personal(recordID).id)
            assertTrue(plan.gameIDs(selected).isEmpty())
            assertEquals("新增 1 条个人记录", plan.selectionLabel(selected))
            assertEquals(1, repo.mergeDeviceBackup(file, null, plan, selected, root))
            val dao = repo.db.dao()
            assertTrue(dao.allGames().isEmpty())
            assertTrue(dao.allOperations().isEmpty())
            assertTrue(dao.allAppleGameSources().isEmpty())
            val importedTeam = GameJson.decodeFromString<Team>(dao.allTeams().single().payload)
            assertEquals(team.id, importedTeam.id)
            assertEquals(team.players.first(), importedTeam.players.single { it.id == team.players.first().id })
            val backup = dao.allAppleBackups().single()
            assertEquals(0, backup.gameCount)
            assertArrayEquals(backup.original, backup.current)
            val snapshot = AppleBackupEnvelope.inspect(backup.original).snapshot
            assertTrue(snapshot.getValue("games").jsonArray.isEmpty())
            assertEquals(season, snapshot.getValue("seasons").jsonArray.single())
            assertEquals(record(recordID), snapshot.getValue("playerGameRecords").jsonArray.single())
            backup.id
        }
        open { repo ->
            val current = repo.exportAppleBackup(sourceID)
            assertArrayEquals(current, repo.exportAppleBackup(sourceID, original = true))
            val whole = repo.exportDeviceBackup(team.id)
            System.getenv("BM_F09_MERGE_OUTPUT")?.takeIf { it.isNotBlank() }?.let { path ->
                val folder = java.io.File(path, "personal")
                check(folder.isDirectory || folder.mkdirs())
                java.io.File(folder, "current.bmbackup").writeBytes(current)
                java.io.File(folder, "whole.bmandroid").writeBytes(whole)
                java.io.File(folder, "sha256.txt").writeText(
                    "${current.mergeDigest()}  current.bmbackup\n${whole.mergeDigest()}  whole.bmandroid\n")
            }
            val snapshot = AndroidDeviceBackup.decode(whole)
            assertEquals(0, snapshot.appleBackups.single().gameCount)
            assertArrayEquals(current, Base64.getDecoder().decode(snapshot.appleBackups.single().current))
            val repeated = repo.previewDeviceMerge(file, team.id)
            assertEquals(MergeStatus.DUPLICATE, repeated.personal(recordID).status)
            assertEquals(MergeStatus.NEW, repeated.personal(otherID).status)
            assertEquals(MergeStatus.NEW, repeated.rows.single { !it.personal }.status)
            val changed = source(hits = 1)
            val conflict = repo.previewDeviceMerge(changed, team.id)
            assertEquals(MergeStatus.CONFLICT, conflict.personal(recordID).status)
            assertEquals(MergeStatus.NEW, conflict.personal(otherID).status)
            for ((bytes, plan) in listOf(file to repeated, changed to conflict)) {
                val selected = setOf(plan.personal(recordID).id)
                assertTrue((selected intersect plan.additions).isEmpty())
                val failure = runCatching { repo.mergeDeviceBackup(bytes, team.id, plan, selected, root) }.exceptionOrNull()
                assertTrue(failure is MergeBlocked)
            }
            assertArrayEquals(whole, repo.exportDeviceBackup(team.id))
        }
    }

    @Test fun selectingOnlyTheGameOmitsBothIndependentRecordsOfTheSamePlayer() = exercise { root ->
        val file = source()
        open { repo ->
            val plan = repo.previewDeviceMerge(file, null)
            assertEquals(1, repo.mergeDeviceBackup(file, null, plan, setOf(game.id), root))
            val backup = repo.db.dao().allAppleBackups().single()
            assertEquals(1, backup.gameCount)
            val snapshot = AppleBackupEnvelope.inspect(backup.original).snapshot
            assertTrue(snapshot.getValue("playerGameRecords").jsonArray.isEmpty())
            val retry = repo.previewDeviceMerge(file, team.id)
            assertEquals(MergeStatus.DUPLICATE, retry.rows.single { !it.personal }.status)
            assertEquals(setOf(retry.personal(recordID).id, retry.personal(otherID).id), retry.additions)
        }
    }

    @Test fun teamSameNameAndPlayersSameOrChangedNumberRequireAndRememberExplicitChoices() = exercise { root ->
        val first = team.players[0]
        val second = team.players[1]
        val same = first.copy(id = "f0900000-0000-0000-0000-000000000011")
        val changed = second.copy(id = "f0900000-0000-0000-0000-000000000012", number = "88", jerseyNumbers = listOf("88"))
        val local = team.copy(id = "f0900000-0000-0000-0000-000000000010", players = listOf(same, changed) + team.players.drop(2))
        val teamChoice = mapOf(team.id to local.id)
        val choices = teamChoice + mapOf(first.id to same.id, second.id to changed.id)
        open { repo ->
            repo.importRosters(listOf(local))
            val before = repo.exportDeviceBackup(local.id)
            val unresolved = repo.previewDeviceMerge(fixture, local.id)
            assertTrue(unresolved.additions.isEmpty())
            assertTrue(local.id in unresolved.identities.single { it.id == team.id }.candidates)
            val people = repo.previewDeviceMerge(fixture, local.id, choices = teamChoice)
            assertTrue(people.additions.isEmpty())
            assertTrue(same.id in people.identities.single { it.id == first.id }.candidates)
            assertTrue(changed.id in people.identities.single { it.id == second.id }.candidates)
            assertArrayEquals(before, repo.exportDeviceBackup(local.id))
            val confirmed = repo.previewDeviceMerge(fixture, local.id, choices = choices)
            assertEquals(setOf(game.id), confirmed.additions)
            assertEquals(1, repo.mergeDeviceBackup(fixture, local.id, confirmed, confirmed.additions, root))
        }
        open { repo ->
            val dao = repo.db.dao()
            assertNull(dao.team(team.id))
            val saved = GameJson.decodeFromString<Team>(requireNotNull(dao.team(local.id)).payload)
            assertEquals(choices, saved.backupLinks)
            assertEquals(local.players, saved.players)
            val match = GameRepository.decode(dao.allGames().single())
            assertEquals(local.id, match.ourTeamID)
            assertEquals(local.id, match.away.id)
            assertEquals(same.id, match.journal.first().batterID)
            assertEquals(same.id, match.historyRevisions.single().previousRecords.first().batterID)
            assertEquals(listOf(same.id, changed.id), match.awayOrder.orEmpty().take(2))
            assertEquals(second.number, match.away.players.single { it.id == changed.id }.number)
            assertEquals("88", saved.players.single { it.id == changed.id }.number)
            val retry = repo.previewDeviceMerge(fixture, local.id)
            assertTrue(retry.identities.isEmpty())
            assertEquals(MergeStatus.DUPLICATE, retry.rows.single().status)
            assertTrue(retry.additions.isEmpty())
            val whole = AndroidDeviceBackup.decode(repo.exportDeviceBackup(local.id))
            assertEquals(choices, GameJson.decodeFromString<Team>(whole.teams.single { it.id == local.id }.payload).backupLinks)
        }
    }
}
