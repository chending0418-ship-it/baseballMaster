package cc.baseballmaster.scorekeeper

import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Inject the synthetic iPhone envelope into cache/season-input.bmbackup in a fresh isolated AVD.
 * Run the second test in a new application process to check durable state and the live statistics UI.
 */
@RunWith(AndroidJUnit4::class)
class SeasonBackupFlowTest {
    @get:Rule val activity = ActivityTestRule(MainActivity::class.java, false, false)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private val db by lazy { LocalDatabase.forApplication(context) }
    private val store by lazy { SeasonStore(db) }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        device.waitForIdle(600)
        Thread.sleep(320)
        check(device.takeScreenshot(File(context.cacheDir, "live-$name.png")))
        device.dumpWindowHierarchy(File(context.cacheDir, "live-$name.xml"))
    }

    private fun exercise(block: suspend (ByteArray, SeasonBook) -> Unit) = runBlocking {
        check(InstrumentationRegistry.getArguments().getString("isolatedSeasonAvd") == "yes")
        check(Build.HARDWARE.startsWith("ranchu") && context.packageName == "cc.baseballmaster.scorekeeper.preview")
        Configurator.getInstance().setWaitForIdleTimeout(500).setWaitForSelectorTimeout(3000)
        val bytes = File(context.cacheDir, "season-input.bmbackup").readBytes()
        val book = requireNotNull(AppleBackupEnvelope.inspect(bytes).seasonBook)
        check(book.cups.single().members.size == 2 && book.teamLinks.size == 1 && book.playerLinks.size == 1)
        try { block(bytes, book) } catch (failure: Throwable) {
            runCatching { shot("failure") }
            throw failure
        }
    }

    private fun tap(tag: String) {
        NativeUi.find(device, By.res(tag)).click()
        device.waitForIdle(450)
    }

    @Test fun pickerImportsOnlyReviewedLinks() = exercise { input, book ->
        check(db.dao().allGames().isEmpty() && db.dao().allTeams().isEmpty() && store.load() == SeasonBook())
        val repo = GameRepository(db)
        val plain = input.withSeasonBook(SeasonBook())
        val receipt = repo.importAppleBackup(plain)
        val games = db.dao().allGames()
        val rosters = db.dao().allTeams()
        val operations = db.dao().allOperations()
        val prior = repo.exportDeviceBackup(receipt.currentTeamID)
        check(games.size == 2 && store.load() == SeasonBook())
        val resolver = context.contentResolver
        val name = "season-${System.currentTimeMillis().toString().takeLast(6)}"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.bmbackup")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(input) }
            activity.launchActivity(null)
            assertTrue(device.wait(Until.hasObject(By.res("tab-3")), 30_000))
            tap("tab-3")
            tap("open-local-data")
            tap("device-backup-merge")
            val document = device.wait(Until.findObject(By.textContains(name)), 8_000)
            if (document != null) document.click() else {
                device.findObject(By.descContains("roots"))?.click()
                val downloads = device.wait(Until.findObject(By.text("Downloads")), 3_000)
                    ?: device.wait(Until.findObject(By.text("下载")), 3_000)
                requireNotNull(downloads).click()
                requireNotNull(device.wait(Until.findObject(By.textContains(name)), 5_000)).click()
            }
            val confirm = requireNotNull(device.wait(Until.findObject(By.text("合并赛会与关联")), 20_000))
            assertTrue(device.hasObject(By.textContains("新增 2 条身份关联")))
            assertEquals(SeasonBook(), store.load())
            shot("android-season-preview")
            confirm.click()
            assertTrue(device.wait(Until.hasObject(By.textContains("已合并赛会与关联")), 25_000))
            assertEquals(book, store.load())
            assertEquals(games, db.dao().allGames())
            assertEquals(rosters, db.dao().allTeams())
            assertEquals(operations, db.dao().allOperations())
            assertArrayEquals(plain, repo.exportAppleBackup(receipt.id, original = true))
            assertEquals(book, AppleBackupEnvelope.inspect(repo.exportAppleBackup(receipt.id)).seasonBook)
            val before = MergeRecovery.files(context.noBackupFilesDir).single().readBytes()
            assertEquals(AndroidDeviceBackup.decode(prior).copy(currentTeamID = null),
                AndroidDeviceBackup.decode(before).copy(currentTeamID = null))
            File(context.cacheDir, "device.bmandroid").writeBytes(repo.exportDeviceBackup(receipt.currentTeamID))
            File(context.cacheDir, "device-return.bmbackup").writeBytes(repo.exportAppleBackup(receipt.id))
        } finally { resolver.delete(uri, null, null) }
        Unit
    }

    @Test fun reopenedBookAppearsInOfficialTournament() = exercise { _, book ->
        assertEquals(book, store.load())
        assertEquals(2, db.dao().allGames().size)
        val restored = LocalDatabase.open(context, "restored.db")
        try {
            GameRepository(restored).restoreDeviceBackup(File(context.cacheDir, "device.bmandroid").readBytes())
            assertEquals(book, SeasonStore(restored).load())
            assertEquals(db.dao().allGames().toSet(), restored.dao().allGames().toSet())
            assertEquals(db.dao().allTeams().toSet(), restored.dao().allTeams().toSet())
        } finally { restored.close() }
        activity.launchActivity(null)
        assertTrue(device.wait(Until.hasObject(By.res("tab-2")), 30_000))
        tap("tab-2")
        tap("stats-open-cups")
        tap("season-cup-${book.cups.single().id}")
        assertTrue(device.wait(Until.hasObject(By.res("season-cup-detail")), 12_000))
        assertTrue(device.hasObject(By.text(book.cups.single().name)))
        assertTrue(device.hasObject(By.textContains("2 场比赛")))
        assertTrue(device.hasObject(By.res("season-standings-${book.teamLinks.values.single()}")))
        shot("android-season-restored")
    }
}
