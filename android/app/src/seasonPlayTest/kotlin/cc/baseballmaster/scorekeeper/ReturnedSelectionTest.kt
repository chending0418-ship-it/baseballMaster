package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.io.File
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

/** A new Apple operation returned to the *original*, still populated Android library. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ReturnedSelectionTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val returns = File(requireNotNull(System.getenv("BM_G_OUTPUT")),"returns")
    private val apple = File(requireNotNull(System.getenv("BM_G_APPLE")))
    private val native = File(requireNotNull(System.getenv("BM_CALLED_PACKET")))

    private suspend fun <T> open(name: String, block: suspend GameRepository.() -> T): T {
        val db = LocalDatabase.open(context,name)
        try { return block(GameRepository(db)) } finally { db.close() }
    }

    private suspend fun resume(device: String, source: String, kind: String) {
        val label = "$device/$source/$kind"
        val name = "linked-${UUID.randomUUID()}.db"
        val local = if (source == "native") native else File(returns,"$source/whole.bmandroid")
        val incoming = File(apple,"$device/after-$source-$kind.bmbackup").readBytes()
        val selected = AppleSourceBackup.prepare(incoming).games().single { !it.isFinal && !it.isScheduled }.id
        val ids = setOf(selected)
        val dir = createTempDirectory("reopen").toFile()
        suspend fun GameRepository.game() = GameRepository.decode(requireNotNull(db.dao().game(selected)))
        suspend fun GameRepository.others() = db.dao().allGames().filterNot { it.id == selected }.associateBy { it.id }
        try {
            val team = open(name) { restoreDeviceBackup(local.readBytes()) }
            val split = source == "ios-seasons" || source == "ipad-seasons"
            val (previous,untouched,priorSources) = open(name) {
                val previous = game()
                val others = others()
                val sources = if (split) {
                    val key = requireNotNull(previous.appleSourceID)
                    assertEquals(key, GameRepository.decode(others.values.single()).appleSourceID)
                    listOf(exportAppleBackup(key,original=true),exportAppleBackup(key))
                } else emptyList()
                val original = exportDeviceBackup(team)
                val plan = previewDeviceMerge(incoming,team)
                val row = plan.rows.single { it.id == selected }
                assertEquals("$label ${row.reason}",MergeStatus.CONTINUATION,row.status)
                assertTrue(plan.additions.isEmpty())
                assertEquals(1,mergeDeviceBackup(incoming,team,plan,ids,dir,confirmed=ids))
                assertArrayEquals(original,MergeRecovery.files(dir).single().readBytes())
                Triple(previous,others,sources)
            }
            val next = open(name) {
                val restored = game()
                assertEquals(label,previous.journal.map { it.id },restored.journal.dropLast(1).map { it.id })
                assertEquals(label,previous.historyRevisions.map { it.id },restored.historyRevisions.map { it.id })
                assertEquals(label,previous.balls+1,restored.balls)
                assertEquals(label,previous.strikes,restored.strikes)
                assertEquals(label,previous.bases,restored.bases)
                assertEquals(label,previous.runnerPitcherIDs,restored.runnerPitcherIDs)
                assertEquals(label,previous.totalPitches+1,restored.totalPitches)
                val result = command(selected,Command("pitch",pitch=PitchAction.foul,at=restored.updatedAt+60_000),
                    restored.revision,UUID.nameUUIDFromBytes("G03/$label".encodeToByteArray()).toString())
                assertEquals(label,restored.totalPitches+1,result.totalPitches)
                result
            }
            open(name) {
                assertEquals(label,next,game())
                val retained = others()
                if (split) {
                    // AppleMerge.advanceLinked splits a two-game source when a returning native writer
                    // has added its own IDs. Prove both halves of the retained game's lineage.
                    val before = untouched.values.single()
                    val after = retained.values.single()
                    val digest = requireNotNull(GameRepository.decode(after).appleSourceID)
                    assertNotEquals(previous.appleSourceID,digest)
                    assertNotEquals(next.appleSourceID,digest)
                    val linked = GameRepository.decode(before).copy(appleSourceID=digest)
                    assertEquals(label,before.copy(payload=GameJson.encodeToString(linked)),after)
                    val original = exportAppleBackup(digest,original=true)
                    val current = exportAppleBackup(digest)
                    assertEquals(label,original.mergeDigest(),digest)
                    assertEquals(label,linked,AppleSourceBackup.validateLineage(original,current).games(digest).single())
                    fun records(bytes: ByteArray) = AppleBackupEnvelope.inspect(bytes).snapshot.getValue("games").jsonArray
                    for ((old,new) in priorSources.zip(listOf(original,current))) {
                        assertEquals(2,records(old).size)
                        val sibling = records(old).single { it.jsonObject.getValue("id").jsonPrimitive.content.equals(before.id,true) }
                        assertEquals(label,sibling,records(new).single())
                    }
                } else assertEquals(label,untouched,retained)
                assertEquals(label,MergeStatus.DUPLICATE,previewDeviceMerge(incoming,team).rows.single { it.id == selected }.status)
                assertEquals(label,untouched.size+1,AndroidDeviceBackup.decode(exportDeviceBackup(team)).games.size)
            }
            println("BM_RETURN $label id=$selected journal=${next.journal.size} duplicate=ignored others=${untouched.size} split=$split")
        } finally { context.deleteDatabase(name); dir.deleteRecursively() }
    }

    @Test fun phoneAndPadBothFormatsResumeAndIgnoreDuplicates() = runBlocking {
        for (device in listOf("phone","pad"))
            for (source in listOf("native","ios-resumed","ios-e9","ios-e9-corrected","ios-seasons","ipad-seasons","apple-return"))
                for (kind in listOf("current","whole")) resume(device,source,kind)
    }
}
