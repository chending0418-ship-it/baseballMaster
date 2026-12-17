package cc.baseballmaster.scorekeeper

import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Set BM_IOS_FIXTURES when building the instrumentation APK, or supply inputs under files/f09-input
 * or the app’s external files/f09-input directory.
 * Run #mergeOriginalFour and #resumeAfterRestart separately with -e f09 true, force-stopping
 * the app between runs. Neither test clears the app database or substitutes a picker result.
 */
@RunWith(AndroidJUnit4::class)
class F09NativeFlowTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device by lazy { UiDevice.getInstance(instrumentation) }
    private val external get() = requireNotNull(context.getExternalFilesDir(null))
    private val output get() = File(external, "f09-output")
    private val stage get() = File(context.filesDir, "f09-merged.txt")
    private val gameID = "6673a046-0d66-48f9-87ba-efe93e3e0e55"
    private val originalID = "b6004d375a01b720b9eb205a0f352d5c983932b58618cdcdf7e15b8fc0fdd8b1"
    private val input by lazy {
        File(context.filesDir, "f09-input").takeIf { it.isDirectory } ?: File(external, "f09-input")
    }
    private fun fixture(name: String) = File(input, name).takeIf { it.isFile }?.readBytes()
        ?: instrumentation.context.assets.open(name).use { it.readBytes() }
    private val native by lazy { fixture("native-games.bmandroid") }
    private val original by lazy { fixture("ios-resumed.bmbackup") }
    private val initial by lazy { AndroidDeviceBackup.decode(native) }
    private val process get() = "${Process.myPid()}-${Process.getStartElapsedRealtime()}"

    private fun sha(data: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    @Before fun isolatedEmulator() {
        assumeTrue("Use -e f09 true on a dedicated emulator", InstrumentationRegistry.getArguments().getString("f09") == "true")
        check(Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_gphone"))
        check(context.packageName == "cc.baseballmaster.scorekeeper.preview")
        assertEquals("96e95326ee724cf8e285beffc1e52287faed229e94f625d57e2f70d8295cf6fc", sha(native))
        assertEquals(originalID, sha(original))
        check(output.isDirectory || output.mkdirs())
        Configurator.getInstance().setWaitForIdleTimeout(500)
    }

    private fun runPhase(phase: String, block: suspend (GameRepository) -> Unit) {
        val db = LocalDatabase.open(context)
        try {
            runBlocking { block(GameRepository(db)) }
        } catch (error: Throwable) {
            runCatching { device.takeScreenshot(File(output, "$phase-failure.png")) }
            runCatching { device.dumpWindowHierarchy(File(output, "$phase-failure.xml")) }
            throw error
        } finally {
            db.close()
        }
    }

    private fun launch(tab: String) {
        context.startActivity(requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.res(tab)), 30_000))
        click(tab)
    }

    private fun click(tag: String) {
        NativeUi.find(device, By.res(tag)).click()
        device.waitForIdle(500)
    }

    private fun shot(name: String) {
        device.waitForIdle(1000)
        assertTrue(device.takeScreenshot(File(output, "$name.png")))
    }

    private fun visible(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 25_000)) {
        "未找到 $selector"
    }

    private fun chooseDocument(stem: String) {
        val file = By.textContains(stem)
        if (!device.wait(Until.hasObject(file), 5_000)) {
            val roots = device.findObject(By.descContains("roots")) ?: device.findObject(By.descContains("根目录"))
                ?: device.findObject(By.clazz("android.widget.ImageButton"))
            requireNotNull(roots).click()
            val downloads = device.wait(Until.findObject(By.text("Downloads")), 2_000)
                ?: visible(By.text("下载"))
            downloads.click()
        }
        visible(file)
        shot("01-picker")
        visible(file).click()
    }

    @Test fun seedBuild36() = runPhase("seed") { repo ->
        check(context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode == 36L)
        check(repo.db.dao().allTeams().isEmpty() && repo.db.dao().allGames().isEmpty())
        assertEquals(initial.currentTeamID, repo.restoreDeviceBackup(native))
        assertArrayEquals(native, repo.exportDeviceBackup(initial.currentTeamID))
    }

    @Test fun mergeOriginalFour() = runPhase("merge") { repo ->
        val dao = repo.db.dao()
        if (dao.allGames().isEmpty() && dao.allTeams().isEmpty() && dao.allOperations().isEmpty()) {
            assertEquals(initial.currentTeamID, repo.restoreDeviceBackup(native))
        } else {
            // A cancelled picker can be retried only against the exact original, synthetic library.
            assertArrayEquals(native, repo.exportDeviceBackup(initial.currentTeamID))
        }
        val before = dao.allGames().associateBy { it.id }
        assertEquals(4, before.size)
        assertEquals(2, GameRepository.decode(before.getValue(gameID)).journal.size)
        val resolver = context.contentResolver
        val stem = "f09-${SystemClock.elapsedRealtime() % 1_000_000}"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$stem.bmbackup")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(original) }
            launch("tab-3")
            click("open-local-data")
            click("device-backup-merge")
            chooseDocument(stem)
            visible(By.text("新增 0 场"))
            visible(By.textContains("可接续"))
            shot("02-preview")
            val row = device.findObject(By.res("device-merge-row-$gameID"))
                ?: NativeUi.find(device, By.textContains("甲队捕逸"))
            row.click()
            visible(By.text("确认接续"))
            shot("03-confirm")
            visible(By.text("确认接续")).click()
            visible(By.text("接续 1 场"))
            shot("04-selected")
            assertEquals(before, dao.allGames().associateBy { it.id })
            visible(By.text("接续 1 场")).click()
            visible(By.textContains("已接续 1 场"))
            shot("05-merged")
            assertEquals(before - gameID, dao.allGames().associateBy { it.id } - gameID)
            val recovery = AndroidDeviceBackup.decode(MergeRecovery.files(context.noBackupFilesDir).single().readBytes())
            assertEquals(initial.games.associateBy { it.id }, recovery.games.associateBy { it.id })
            assertEquals(initial.operations.associateBy { it.id }, recovery.operations.associateBy { it.id })
            val merged = checkLibrary(repo, 0)
            assertEquals(AppleSourceBackup.prepare(original).games().single(), merged)
            assertArrayEquals(original, repo.exportAppleBackup(originalID))
            stage.writeText("$process\n${sha(requireNotNull(dao.game(gameID)).payload.encodeToByteArray())}")
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun resumeAfterRestart() = runPhase("resume") { repo ->
        val saved = stage.readLines()
        assertNotEquals("请在两阶段之间强停应用再启动", saved.first(), process)
        val dao = repo.db.dao()
        assertEquals(saved.last(), sha(requireNotNull(dao.game(gameID)).payload.encodeToByteArray()))
        val merged = checkLibrary(repo, 0)
        assertArrayEquals(original, repo.exportAppleBackup(originalID))
        launch("tab-0")
        NativeUi.find(device, By.res("game-$gameID"))
        shot("06-restarted")
        click("game-$gameID")
        val strike = NativeUi.find(device, By.res("pitch-calledStrike"))
        assertTrue(strike.isEnabled)
        shot("07-before-strike")
        // Tap exactly once and poll only the resulting Room record.
        strike.click()
        val limit = SystemClock.uptimeMillis() + 25_000
        while (requireNotNull(dao.game(gameID)).revision == merged.revision && SystemClock.uptimeMillis() < limit) delay(100)
        val after = checkLibrary(repo, 1)
        assertEquals(merged.revision + 1, after.revision)
        assertEquals(merged.journal, after.journal.dropLast(1))
        assertEquals(merged.historyRevisions, after.historyRevisions)
        assertEquals(merged.bases, after.bases)
        assertEquals(merged.runnerPitcherIDs, after.runnerPitcherIDs)
        assertEquals(merged.reportFielding, after.reportFielding)
        assertEquals(merged.batting, after.batting)
        assertEquals(merged.totalPitches + 1, after.totalPitches)
        assertEquals(PitchAction.calledStrike, after.journal.last().command.pitch)
        assertEquals("1", NativeUi.find(device, By.res("count-好球")).text)
        shot("08-after-strike")

        val current = repo.exportAppleBackup(originalID)
        assertEquals(after, AppleSourceBackup.validateLineage(original, current).games(originalID).single())
        val whole = repo.exportDeviceBackup(initial.currentTeamID)
        val snapshot = AndroidDeviceBackup.decode(whole)
        val link = snapshot.appleSources.single()
        assertEquals(gameID, link.gameID)
        assertEquals(originalID, link.backupID)
        val source = snapshot.appleBackups.single()
        assertEquals(originalID, source.id)
        assertArrayEquals(original, Base64.getDecoder().decode(source.original))
        assertArrayEquals(current, Base64.getDecoder().decode(source.current))
        File(output, "current.bmbackup").writeBytes(current)
        File(output, "whole.bmandroid").writeBytes(whole)
        File(output, "sha256.txt").writeText("${sha(current)}  current.bmbackup\n${sha(whole)}  whole.bmandroid\n")
    }

    private suspend fun checkLibrary(repo: GameRepository, strikes: Int): Game {
        val dao = repo.db.dao()
        val games = dao.allGames().associateBy { it.id }
        assertEquals(4, games.size)
        assertEquals(initial.teams.map { it.id }.toSet(), dao.allTeams().map { it.id }.toSet())
        initial.games.filterNot { it.id == gameID }.forEach {
            assertEquals(GameEntity(it.id, it.payload, it.revision, it.updatedAt, it.payloadVersion), games[it.id])
        }
        assertArrayEquals(original, repo.exportAppleBackup(originalID, original = true))
        val game = GameRepository.decode(games.getValue(gameID))
        assertEquals(originalID, game.appleSourceID)
        assertTrue(game.isTop)
        assertEquals(1, game.inning)
        assertEquals(1, game.awayRuns)
        assertEquals(0, game.homeRuns)
        assertEquals(2, game.awayHits)
        assertEquals(2, game.homeErrors)
        assertEquals(0, game.balls)
        assertEquals(strikes, game.strikes)
        assertEquals(3 + strikes, game.journal.size)
        val single = game.journal[2]
        assertEquals(Outcome.single, single.command.outcome)
        assertEquals(listOf(null, null, single.batterID), game.bases)
        assertEquals(8, single.command.followUps.single().errorPosition)
        assertEquals(9, game.historyRevisions.single().previousRecords.last().command.followUps.single().errorPosition)
        assertEquals(game.pitcher.id, game.runnerPitcherIDs[single.batterID])
        fun defense(position: Int) = game.reportFielding[game.fieldingPositions.getValue(position)]
        assertEquals(1, defense(2)?.passedBalls)
        assertEquals(1, defense(2)?.errors)
        assertEquals(1, defense(8)?.errors)
        assertEquals(0, defense(9)?.errors ?: 0)
        return game
    }
}
