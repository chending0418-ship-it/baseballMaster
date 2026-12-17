package cc.baseballmaster.scorekeeper

import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceMergeFlowTest {
    @Test fun pickerPreviewsThenAddsOneGameWithFollowUps() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val device = UiDevice.getInstance(inst)
        Configurator.getInstance().setWaitForIdleTimeout(500)
        val suffix = System.currentTimeMillis().toString().takeLast(6)
        val name = "bm-$suffix.bmandroid"
        val source = Room.inMemoryDatabaseBuilder(context, LocalDatabase::class.java).build()
        val repo = GameRepository(source)
        val team = repo.createTeam("蓝鲸$suffix", SampleRoster)
        val game = repo.createGame(team, "东风$suffix", SampleRoster, GameMode.standard, true)
        val saved = repo.command(game.id, Command("play", outcome = Outcome.single,
            decisions = MatchEngine.suggested(game, Outcome.single),
            followUps = listOf(PlayAction(ActionKind.fieldingError, listOf(AdvanceLeg(0, 1, 3)), errorPosition = 9))
        ), game.revision)
        val bytes = repo.exportDeviceBackup(team.id)
        source.close()
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        }))
        val target = LocalDatabase.open(context)
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            val rows = target.dao().allGames()
            context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            assertTrue(device.wait(Until.hasObject(By.res("tab-3")), 30_000))
            NativeUi.find(device, By.res("tab-3")).click()
            NativeUi.find(device, By.res("open-local-data")).click()
            NativeUi.find(device, By.res("device-backup-merge")).click()
            val document = device.wait(Until.findObject(By.textContains("bm-$suffix")), 8_000)
            if (document != null) document.click() else {
                device.findObject(By.descContains("roots"))?.click()
                val downloads = device.wait(Until.findObject(By.text("Downloads")), 3_000)
                    ?: device.wait(Until.findObject(By.text("下载")), 3_000)
                requireNotNull(downloads).click()
                requireNotNull(device.wait(Until.findObject(By.textContains("bm-$suffix")), 5_000)).click()
            }
            val confirm = device.wait(Until.findObject(By.text("新增 1 场")), 15_000)
            device.takeScreenshot(File(context.getExternalFilesDir(null), "090-merge.png"))
            assertNull(target.dao().game(saved.id))
            requireNotNull(confirm).click()
            assertTrue(device.wait(Until.hasObject(By.textContains("已新增 1 场")), 20_000))
            assertEquals(rows.toSet(), target.dao().allGames().filterNot { it.id == saved.id }.toSet())
            val restored = GameRepository.decode(requireNotNull(target.dao().game(saved.id)))
            assertEquals(saved, restored)
            assertEquals(game.situation(), MatchEngine.undo(restored).situation())
        } finally {
            target.close()
            resolver.delete(uri, null, null)
        }
    }
}
