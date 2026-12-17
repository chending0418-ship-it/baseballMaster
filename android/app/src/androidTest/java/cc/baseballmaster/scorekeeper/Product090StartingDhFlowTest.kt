package cc.baseballmaster.scorekeeper

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class Product090StartingDhFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    private fun <T> db(block: suspend (LocalDatabase) -> T): T = runBlocking {
        val database = LocalDatabase.open(context)
        try { block(database) } finally { database.close() }
    }

    private fun click(tag: String) {
        NativeUi.find(device, By.res(tag)).click()
        device.waitForIdle(500)
    }

    @Test fun swapPitcherAndFourthDhWithTenStarters() {
        Configurator.getInstance().setWaitForIdleTimeout(500).setWaitForSelectorTimeout(3000)
        val game = db { database ->
            val repository = GameRepository(database)
            val roster = "林一,18\n陈二,2\n周三,3\n李四,4\n王五,5\n吴六,6\n刘七,7\n何八,8\n赵九,9\n郑十,10"
            val team = repository.createTeam("东岸主队", roster)
            repository.createGame(team, "西湾客队", roster, GameMode.standard, true, Rules(designatedHitter = true))
        }
        fun saved() = db { database -> GameRepository.decode(requireNotNull(database.dao().game(game.id))) }
        val seven = game.home.players.single { it.number == "7" }.id
        val eighteen = game.home.players.single { it.number == "18" }.id
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.res("tab-0")), 30000))
        click("tab-0")
        click("game-${game.id}")
        click("open-substitutions")
        click("edit-lineup-home")
        click("starting-dh-home")
        click("starter-option-$seven")
        click("confirm-starter-swap")
        click("starting-dh-slot-home")
        click("starting-dh-slot-home-option-4")
        click("swap-pitcher-dh-home")
        NativeUi.find(device, By.res("confirm-starter-swap"))
        device.takeScreenshot(File(context.getExternalFilesDir(null), "090-dh-preview.png"))
        assertEquals(game.revision, saved().revision)
        click("confirm-starter-swap")
        NativeUi.find(device, By.res("starting-pitcher-home"))
        device.takeScreenshot(File(context.getExternalFilesDir(null), "090-dh-swapped.png"))
        click("save-lineup")
        NativeUi.find(device, By.res("lineup-saved"))
        val result = saved()
        assertEquals(game.revision + 1, result.revision)
        assertEquals(seven, result.homePitcherID)
        assertEquals(eighteen, result.homeDesignatedHitterID)
        assertEquals(eighteen, result.homeOrder!![3])
        assertEquals(game.homeOrder!! - seven, result.homeOrder!! - eighteen)
        assertEquals(game.awayOrder, result.awayOrder)
        assertEquals(game.awayPitcherID, result.awayPitcherID)
        assertEquals(0, result.totalPitches)
        assertTrue(result.isPregame)
    }
}
