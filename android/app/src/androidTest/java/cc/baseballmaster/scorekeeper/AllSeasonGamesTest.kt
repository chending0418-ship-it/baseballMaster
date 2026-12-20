package cc.baseballmaster.scorekeeper

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the actual home list and original data store on a dedicated offline AVD. */
@RunWith(AndroidJUnit4::class)
class AllSeasonGamesTest {
    @get:Rule val activity = ActivityTestRule(MainActivity::class.java, false, false)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val device = UiDevice.getInstance(inst)

    private fun find(tag: String) = NativeUi.find(device, By.res(tag))
    private fun tap(tag: String) {
        find(tag).click()
        device.waitForIdle(500)
    }
    private fun capture(tag: String) {
        inst.waitForIdleSync()
        device.waitForIdle(500)
        SystemClock.sleep(250)
        check(device.takeScreenshot(File(context.cacheDir, "live-$tag.png")))
        device.dumpWindowHierarchy(File(context.cacheDir, "live-$tag.xml"))
    }

    @Test fun pickAcrossYearsThenAppend() {
        check(InstrumentationRegistry.getArguments().getString("isolatedSeasonAvd") == "yes")
        check(android.os.Build.HARDWARE.startsWith("ranchu") && context.packageName == "cc.baseballmaster.scorekeeper.preview")
        Configurator.getInstance().setWaitForIdleTimeout(500).setWaitForSelectorTimeout(3000)
        val db = LocalDatabase.forApplication(context).dao()
        val book = SeasonStore(context)
        val fixture = SeasonRoomFixture(inst.context.assets.open("season.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        })
        fun records() = runBlocking {
            Triple(db.allGames().sortedBy { it.id }, db.allTeams().sortedBy { it.id }, db.allOperations().sortedBy { it.id })
        }
        check(records().let { it.first.isEmpty() && it.second.isEmpty() && it.third.isEmpty() } && book.load() == SeasonBook())
        runBlocking {
            for (team in fixture.teams) db.insertTeam(TeamEntity(team.id, team.name, GameJson.encodeToString(team), team.isOpponent))
            for (game in fixture.local) db.insertGame(GameEntity(game.id, GameJson.encodeToString(game), game.revision, game.updatedAt, 1))
        }
        val before = records()
        try {
            activity.launchActivity(null)
            tap("home-all-games")
            find("season-select-g4")
            assertFalse(find("all-games-add").isEnabled)
            tap("season-select-g4")
            tap("season-select-g2")
            assertTrue(find("all-games-add").isEnabled)
            capture("all-games")
            tap("all-games-add")
            tap("season-destination-close")
            assertEquals(SeasonBook(), book.load())
            tap("all-games-add")
            tap("season-destination-new")
            find("season-edit-name").text = "春季交流赛"
            tap("season-cup-save")
            find("home-all-games")
            val cup = book.load().cups.single()
            assertEquals("春季交流赛", cup.name)
            assertEquals(setOf("g4", "g2"), cup.members)
            tap("home-all-games")
            tap("season-select-g1")
            tap("all-games-add")
            find("season-destination-${cup.id}")
            capture("destination")
            tap("season-destination-${cup.id}")
            tap("season-cup-save")
            find("home-all-games")
            assertEquals(cup.copy(members = cup.members + "g1"), book.load().cups.single())
            assertEquals(before, records())
        } catch (failure: Throwable) {
            runCatching { capture("failure") }
            throw failure
        }
    }
}
