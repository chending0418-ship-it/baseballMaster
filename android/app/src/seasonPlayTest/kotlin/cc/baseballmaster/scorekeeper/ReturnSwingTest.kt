package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Third leg of a real four-game synthetic archive. The other three rows must be byte-identical. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ReturnSwingTest {
    private val game = "6673a046-0d66-48f9-87ba-efe93e3e0e55"
    private val name = "swing-${UUID.randomUUID()}.db"
    private val context get() = RuntimeEnvironment.getApplication()
    private suspend fun <T> reopen(block: suspend GameRepository.() -> T): T {
        val db = LocalDatabase.open(context,name)
        try { return block(GameRepository(db)) } finally { db.close() }
    }

    @Test fun returnedSwingRemainsDistinctFromCalledStrikeAndCanContinueAfterRestart() = runBlocking {
        val swing = File(requireNotNull(System.getenv("BM_SWING_PACKET"))).readBytes()
        val called = File(requireNotNull(System.getenv("BM_CALLED_PACKET"))).readBytes()
        val input = File(requireNotNull(System.getenv("BM_038_IOS")), "swing-plus-ball.bmbackup").readBytes()
        val output = File(requireNotNull(System.getenv("BM_038_OUTPUT")))
        val backups = createTempDirectory("return-swing").toFile()
        suspend fun GameRepository.others() = db.dao().allGames().filterNot { it.id == game }.associateBy { it.id }
        suspend fun GameRepository.current() = GameRepository.decode(requireNotNull(db.dao().game(game)))
        try {
            val team = reopen { restoreDeviceBackup(swing) }
            val original = reopen {
                val before = current()
                assertEquals(3, others().size)
                assertEquals(4,before.journal.size)
                assertEquals(PitchAction.swingingStrike,before.journal.last().command.pitch)
                assertEquals(MergeStatus.CONFLICT, previewDeviceMerge(called,team).rows.single { it.id == game }.status)
                val local = exportDeviceBackup(team)
                val plan = previewDeviceMerge(input,team)
                assertEquals(MergeStatus.CONTINUATION,plan.rows.single().status)
                val choice = setOf(game)
                assertTrue(runCatching { mergeDeviceBackup(input,team,plan,choice,backups) }.isFailure)
                assertArrayEquals(local, exportDeviceBackup(team))
                val untouched = others()
                assertEquals(1,mergeDeviceBackup(input,team,plan,choice,backups,confirmed=choice))
                assertArrayEquals(local,MergeRecovery.files(backups).single().readBytes())
                untouched
            }
            val after = reopen {
                val received = current()
                assertEquals(5,received.journal.size)
                assertEquals(1,received.historyRevisions.size)
                assertEquals(PitchAction.swingingStrike,received.journal[3].command.pitch)
                assertEquals(1,received.balls)
                assertEquals(1,received.strikes)
                val next = command(game,Command("pitch",pitch=PitchAction.ball,at=received.updatedAt+60_000),
                    received.revision,UUID.nameUUIDFromBytes("G03/swing-plus-ball".encodeToByteArray()).toString())
                assertEquals(2,next.balls)
                assertEquals(1,next.strikes)
                assertEquals(1,next.awayRuns)
                assertEquals(1,next.historyRevisions.size)
                assertEquals(6,next.journal.size)
                assertNotNull(next.bases[2])
                next
            }
            reopen {
                assertEquals(original,others())
                assertEquals(after,current())
                assertEquals(MergeStatus.DUPLICATE,previewDeviceMerge(input,team).rows.single().status)
                val archive = exportDeviceBackup(team)
                assertEquals(4,AndroidDeviceBackup.decode(archive).games.size)
                output.mkdirs()
                File(output,"swing-replied.bmandroid").writeBytes(archive)
                File(output,"swing-replied.bmbackup").writeBytes(exportAppleBackup(requireNotNull(after.appleSourceID)))
            }
            println("BM_SWING rows=4 unchanged=3 fork=conflict corrections=1 operations=6 balls=2 strikes=1 duplicate=ignored")
        } finally { context.deleteDatabase(name); backups.deleteRecursively() }
        Unit
    }
}
