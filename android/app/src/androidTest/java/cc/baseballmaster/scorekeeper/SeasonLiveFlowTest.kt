package cc.baseballmaster.scorekeeper

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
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

/** Test APK only. Exercise the original statistics screen in the default, offline app. */
@RunWith(AndroidJUnit4::class)
class SeasonLiveFlowTest {
    @get:Rule val activity = ActivityTestRule(MainActivity::class.java, false, false)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private val fold = args.getString("seasonLayout") == "fold"
    private val store = SeasonStore(context)
    private val input by lazy { inst.context.assets.open("season.json").bufferedReader().use {
        Json.parseToJsonElement(it.readText()).jsonObject
    } }
    private val fixture by lazy { SeasonRoomFixture(input) }
    private val initial by lazy { SeasonBook(cups = Json.decodeFromJsonElement(input.getValue("cups"))) }
    private val database by lazy { LocalDatabase.forApplication(context) }

    private fun snapshot() = runBlocking {
        Triple(database.dao().allGames().sortedBy { it.id }, database.dao().allTeams().sortedBy { it.id },
            database.dao().allOperations().sortedBy { it.id })
    }

    private fun await(label: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        do {
            UiTreeCache.refresh()
            if (condition()) return
            Thread.sleep(160)
        } while (SystemClock.elapsedRealtime() < until)
        error("Timed out waiting for $label")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        device.waitForIdle(500)
        Thread.sleep(280)
        check(device.takeScreenshot(File(context.cacheDir, "live-$name.png")))
        device.dumpWindowHierarchy(File(context.cacheDir, "live-$name.xml"))
        Log.i("BMSeason", "captured $name")
    }

    private fun node(tag: String): UiObject2 {
        UiTreeCache.refresh()
        return device.wait(Until.findObject(By.res(tag)), 10_000) ?: error("Missing $tag")
    }
    private fun click(tag: String) {
        node(tag).click()
        device.waitForIdle(450)
    }
    private fun scrollClick(tag: String) {
        NativeUi.find(device, By.res(tag)).click()
        device.waitForIdle(450)
    }
    private fun text(value: String) =
        device.wait(Until.findObject(By.text(value)), 8_000) ?: error("Missing $value")

    /** Host confirms a physical hinge angle and committed state before acknowledging. */
    private fun hinge(stage: String) {
        File(context.cacheDir, "live-request").writeText(stage)
        val ack = File(context.cacheDir, "live-$stage-ok")
        val deadline = SystemClock.elapsedRealtime() + 50_000
        while (!ack.exists() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(180)
        check(ack.exists()) { stage }
        device.waitForIdle(500)
        UiTreeCache.refresh()
    }

    private fun capture(label: String, verify: () -> Unit) {
        verify()
        shot(if (fold) "fold-open-$label" else "android-$label")
        if (fold) {
            hinge("close-$label")
            verify()
            shot("fold-cover-$label")
            hinge("open-$label")
            verify()
        }
    }

    private fun checkReports(remote: TeamDirectoryState) {
        val data = snapshot()
        val decoded = GameSnapshotDecoder().snapshot(data.second, data.first)
        assertEquals(0, decoded.skippedGames + decoded.skippedTeams)
        val facts = SeasonFacts.read(decoded.teams, decoded.games, remote)
        val book = store.load()
        assertEquals(7, facts.overview(book, SeasonQuery()).names.size)
        val view = facts.overview(book, SeasonQuery("B", "cup"))
        val team = facts.teams.getValue("B")
        assertTrue(team.isOpponent)
        assertEquals("跨年杯", view.title)
        val summary = facts.summary(view, book)
        val expected = setOf("g1", "g3")
        assertEquals(expected, summary.games.map { it.id }.toSet())
        assertEquals(7, summary.runs)
        assertEquals(6, summary.runsAllowed)
        val row = summary.players.single { it.player.id == "B7" }
        val player = PlayerStatisticsProjection.calculate(team, row.player, summary.games, year = null)
        assertEquals(2, player.statistics.games)
        assertEquals(2, player.statistics.batting.hits)
        assertEquals(5, player.statistics.batting.atBats)
        val contacts = PlayerContactProjection.calculate("B7", player.selectedGames)
        assertEquals(5, contacts.contacts.size)
        assertEquals(expected, contacts.contacts.map { it.gameID }.toSet())
        assertEquals(2, facts.analysis(view, book).input.games.size)
        val reports = mapOf(
            "team" to ReportExport.team(context, team, 0, null, summary, true, range = view.title),
            "player" to ReportExport.player(context, team, 0, player.statistics, player.selectedGames, range = view.title),
        )
        for ((target, pdf) in reports) {
            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { check(it.pageCount > 0) }
            pdf.copyTo(File(context.cacheDir, "live-$target.pdf"), overwrite = true)
        }
        Log.i("BMSeason", "opponent=B cup=g1,g3 runs=7/6 player=B7 H/AB=2/5 contacts=5 analysis=2 reports=2")
    }

    private fun scenario(seed: Boolean, extraCups: Int = 0, run: () -> Unit) {
        check(args.getString("isolatedSeasonAvd") == "yes")
        check(android.os.Build.HARDWARE.startsWith("ranchu") && context.packageName == "cc.baseballmaster.scorekeeper.preview")
        Configurator.getInstance().setWaitForIdleTimeout(500).setWaitForSelectorTimeout(3000)
        try {
            val remote = fixture.authorized()
            val session = object : TeamDirectoryStorage {
                override val monitor = Any()
                var value = remote
                override fun load() = value
                override fun save(state: TeamDirectoryState) { value = state }
            }
            val offline = TeamTransport { _, path, _ ->
                if (path == "teams") GameJson.encodeToJsonElement(session.value.directory!!).jsonObject
                else throw java.io.IOException("offline fixture")
            }
            androidTeamDirectoryTestOverride = { TeamDirectorySession(TeamDirectoryClient(offline), session, "Season") }
            val extra = (1..extraCups).map { i -> fixture.local.first().copy(id = "extra-$i") }
            val local = fixture.local + extra
            if (seed) {
                val empty = snapshot()
                check(empty.first.isEmpty() && empty.second.isEmpty() && empty.third.isEmpty() && store.load() == SeasonBook())
                runBlocking {
                    for (team in fixture.teams) database.dao().insertTeam(TeamEntity(team.id, team.name, GameJson.encodeToString(team), team.isOpponent))
                    for (game in local) database.dao().insertGame(GameEntity(game.id, GameJson.encodeToString(game), game.revision, game.updatedAt, 1))
                }
                store.save(initial.copy(cups = initial.cups + extra.mapIndexed { n, game ->
                    SeasonCup("long-$n", "第${n + 1}届青少年邀请赛", setOf(game.id))
                }))
                if (extra.isEmpty()) checkReports(remote)
            }
            val before = snapshot()
            assertEquals(local.map { it.id }.sorted(), before.first.map { it.id })
            activity.launchActivity(null)
            assertTrue(device.wait(Until.hasObject(By.res("tab-2")), 30_000))
            click("tab-2")
            node("stats-open-game-filter")
            assertFalse(device.hasObject(By.res("season-enable")))
            run()
            assertEquals(before, snapshot())
            Log.i("BMSeason", "Room unmodified games=${local.size} seed=$seed")
        } catch (failure: Throwable) {
            runCatching { shot("failure") }
            throw failure
        } finally {
            androidTeamDirectoryTestOverride = null
        }
    }

    @Test fun manyCupsAndMergePreview() = scenario(true, extraCups = 23) {
        val original = store.load()
        click("stats-team-picker")
        click("stats-team-picker-option-B")
        text("赛会（24）")
        val top = node("stats-open-game-filter").visibleBounds.top
        assertFalse(device.hasObject(By.res("stats-cup-long-0")))
        shot("many-closed")
        click("stats-cup")
        text("不限赛会")
        node("stats-cup-long-0")
        shot("many-open")
        val menu = device.findObjects(By.scrollable(true)).first { it.hasObject(By.res("stats-cup-long-0")) }.visibleBounds
        val last = By.res("stats-cup-long-22")
        val height = node("stats-cup-long-0").visibleBounds.height()
        // Compose can report the end of a scroll before the popup settles.
        // Swipe within the popup until the entire last row can be tapped.
        for (i in 1..8) {
            UiTreeCache.refresh()
            if ((device.findObject(last)?.visibleBounds?.height() ?: 0) >= height) break
            val gap = menu.height() / 6
            device.swipe(menu.centerX(), menu.bottom - gap, menu.centerX(), menu.top + gap, 28)
            device.waitForIdle(650)
            Thread.sleep(250)
        }
        assertEquals(height, node("stats-cup-long-22").visibleBounds.height())
        shot("many-end")
        click("stats-cup-long-22")
        text("第23届青少年邀请赛")
        text("已选 1 · 计入 1")
        assertEquals(top, node("stats-open-game-filter").visibleBounds.top)
        shot("many-chosen")
        click("tab-1")
        click("stats-links")
        click("season-link-from")
        scrollClick("season-link-from-G")
        click("season-link-to")
        click("season-link-to-C")
        text("预览合并统计").click()
        assertTrue(device.wait(Until.hasObject(By.textContains("南湾 共有 2 场已完赛记录")), 10_000))
        shot("target-preview")
        text("取消").click()
        assertTrue(device.wait(Until.gone(By.text("取消")), 8_000))
        device.wait(Until.findObject(By.res("stats-links-back")), 8_000).click()
        click("tab-2")
        text("第23届青少年邀请赛")
        assertEquals(original, store.load())
    }

    @Test fun statisticsAndTournaments() = scenario(true) {
        click("stats-team-picker")
        node("stats-team-picker-option-B")
        shot(if (fold) "fold-open-teams" else "android-teams")
        click("stats-team-picker-option-B")
        click("stats-season-picker")
        click("stats-season-picker-option-all")
        text("已选 3 · 计入 3")
        click("stats-open-game-filter")
        click("filter-cup")
        click("filter-cup-cup")
        capture("filter") {
            node("stats-save-filter")
            text("已选 2 · 计入 2")
            assertTrue(node("stats-team-game-g3").isChecked)
        }
        click("stats-save-filter")
        capture("cup") {
            node("stats-cup")
            text("跨年杯")
            text("已选 2 · 计入 2")
            text("2 场比赛 · 1胜1负0平")
        }
        click("stats-open-game-filter")
        click("season-none")
        text("已选 0 · 计入 0")
        click("stats-save-filter")
        text("0 场比赛 · 0胜0负0平")
        click("stats-reset-games")
        text("已选 2 · 计入 2")
        click("stats-open-game-filter")
        click("stats-team-game-g3")
        text("已选 1 · 计入 1")
        click("season-cancel")
        text("已选 2 · 计入 2")
        click("stats-open-game-filter")
        click("choice-period-day")
        text("已选 1 · 计入 1")
        click("stats-save-filter")
        text("1 场比赛 · 1胜0负0平")
        shot(if (fold) "fold-open-day" else "android-day")
        click("tab-4")
        click("season-cup-cup")
        capture("tournament") {
            node("season-cup-detail")
            node("season-standings-B")
            text("跨年杯")
        }
        click("season-standings-B")
        text("已选 2 · 计入 2")
        scrollClick("stats-player-B7")
        capture("player") {
            text("林澈")
            text("已选 2 / 2 场")
            node("stats-player-scope-title")
            val average = text(".400").visibleBounds
            val ops = text("1.100").visibleBounds
            assertEquals("OPS should use a single line like AVG", average.height(), ops.height())
            assertEquals("Rate values must be aligned", average.top, ops.top)
        }
        showContactMap()
        shot(if (fold) "fold-open-contacts" else "android-contacts")
        scrollClick("stats-player-close")
        scrollClick("stats-open-game-filter")
        click("season-reset")
        text("已选 3 · 计入 3")
        click("season-none")
        scrollClick("stats-team-game-g2")
        text("已选 1 · 计入 1")
        click("stats-save-filter")
        scrollClick("tab-4")
        click("season-cup-create")
        scrollClick("season-edit-g2")
        NativeUi.find(device, By.text("已选 1 场"))
        NativeUi.find(device, By.res("season-edit-name")).text = "周末友谊赛"
        scrollClick("season-edit-g5")
        scrollClick("season-cup-save")
        await("created") { store.load().cups.size == 2 }
        val created = store.load()
        val id = created.cups.single { it.name == "周末友谊赛" }.id
        assertEquals(setOf("g2", "g5"), created.cups.single { it.id == id }.members)
        click("season-standings-B")
        capture("team-cups") {
            node("stats-cup")
            text("周末友谊赛")
            text("赛会（2）")
            assertFalse(device.hasObject(By.res("stats-cup-cup")))
            text("已选 1 · 计入 1")
        }
        click("stats-cup")
        node("stats-cup-$id")
        text("不限赛会")
        shot(if (fold) "fold-open-cup-menu" else "android-cup-menu")
        click("stats-cup-cup")
        text("已选 2 · 计入 2")
        click("stats-cup")
        click("stats-cup-$id")
        text("已选 1 · 计入 1")
        click("tab-1")
        click("stats-links")
        text("同一支球队有两份记录？")
        shot(if (fold) "fold-open-merge-team" else "android-merge-team")
        click("choice-links-player")
        text("同一名球员有两份记录？")
        shot(if (fold) "fold-open-merge-player" else "android-merge-player")
        click("stats-links-back")
        click("tab-2")
        text("已选 1 · 计入 1")
        click("tab-4")
        text("周末友谊赛")
        click("season-cup-edit")
        node("season-edit-name").text = "周末联赛"
        scrollClick("season-edit-g1")
        scrollClick("season-cup-save")
        text("确认转入比赛？")
        shot(if (fold) "fold-open-transfer" else "android-transfer")
        text("取消").click()
        // Wait for the dialog to relinquish the window before refreshing the
        // editor's accessibility tree. The cancel action must preserve the edit.
        check(device.wait(Until.gone(By.text("确认转入比赛？")), 8_000))
        device.waitForIdle(450)
        node("season-cup-save")
        assertEquals(created, store.load())
        scrollClick("season-cup-save")
        text("确认转入").click()
        await("transferred") { store.load().cups.any { it.name == "周末联赛" } }
        assertTransfer()
        text("周末联赛")
    }

    private fun showContactMap() {
        val density = context.resources.displayMetrics.density
        repeat(8) {
            val field = NativeUi.find(device, By.res("player-contact-field"))
            if (field.visibleBounds.height() >= 250 * density - 3) return
            val viewport = node("product-page-scroll").visibleBounds
            val distance = minOf((116 * density).toInt(), viewport.height() / 3)
            device.swipe(viewport.centerX(), viewport.bottom - 24, viewport.centerX(), viewport.bottom - 24 - distance, 32)
        }
        error("Contact map clipped")
    }

    private fun assertTransfer(): SeasonCup {
        val book = store.load()
        assertEquals(setOf("g3", "g4"), book.cups.single { it.id == "cup" }.members)
        val cup = book.cups.single { it.name == "周末联赛" }
        assertEquals(setOf("g1", "g2", "g5"), cup.members)
        return cup
    }

    @Test fun reopenAfterProcessStop() = scenario(false) {
        val cup = assertTransfer()
        click("tab-4")
        click("season-cup-${cup.id}")
        capture("reopened") {
            node("season-cup-detail")
            text("周末联赛")
        }
        click("season-cup-edit")
        scrollClick("season-edit-g5")
        scrollClick("season-cup-save")
        await("removed") { store.load().cups.single { it.id == cup.id }.members == setOf("g1", "g2") }
        click("season-cup-edit")
        scrollClick("season-cup-delete")
        text("删除「周末联赛」？")
        text("删除赛会").click()
        await("deleted") { store.load().cups.size == 1 }
        assertEquals(initial.copy(cups = listOf(initial.cups.single().copy(members = setOf("g3", "g4")))), store.load())
        click("tab-2")
        click("stats-team-picker")
        click("stats-team-picker-option-E")
        node("stats-open-game-filter")
        assertFalse(device.hasObject(By.res("stats-cup")))
        click("tab-4")
        click("season-cup-create")
        node("season-edit-name").text = "海湾邀请赛"
        scrollClick("season-edit-g1")
        scrollClick("season-edit-g3")
        scrollClick("season-cup-save")
        text("确认转入").click()
        await("new cup") { store.load().cups.any { it.name == "海湾邀请赛" } }
        click("season-standings-B")
        text("已选 2 · 计入 2")
        node("stats-cup")
        text("海湾邀请赛")
        text("海鹰 · 对手")
        shot(if (fold) "fold-open-other-team-created" else "android-other-team-created")
        click("stats-team-picker")
        click("stats-team-picker-option-E")
        text("已选 1 · 计入 1")
        assertFalse(device.hasObject(By.res("stats-cup")))
        shot(if (fold) "fold-open-team-switched" else "android-team-switched")
    }
}
