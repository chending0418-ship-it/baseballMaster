package cc.baseballmaster.scorekeeper

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeasonDeviceTest {
    @get:Rule val activity = ActivityTestRule(MainActivity::class.java, false, false)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private fun asset(path: String) = inst.context.assets.open(path).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }

    private fun commonCases(input: JsonObject) {
        fun log(name: String, view: SeasonResult) {
            val result = buildJsonObject {
                for (key in listOf("ids","wins","losses","ties","runs","allowed")) put(key, view.raw.getValue(key))
                if (name == "cupB") {
                    val player = view.players.single { it.display("id") == "B7" }
                    put("average", player.getValue("average"))
                    for (key in listOf("hits","atBats")) put(key, player.seasonLine("batting").getValue(key))
                }
                if (name == "legacy") put("totals", view.totals)
            }
            Log.i("BMSeason", "BM_SEASON $name $result")
        }
        for (case in asset("pilot.json").seasonRows("statsCases")) {
            val name = case.display("name")
            val q = case.seasonLine("query")
            val request = JsonObject(input + ("query" to JsonObject(q - "player")))
            val result = SeasonResult.evaluate(request)
            for ((key, expected) in case.seasonLine("expected")) {
                val actual = if (key in setOf("hits","atBats","average")) {
                    val player = result.players.single { it.display("id") == q.display("player") }
                    player[key] ?: player.seasonLine("batting")[key]
                } else result.raw[key]
                assertEquals("$name.$key", expected, actual)
            }
            log(name, result)
        }
        val old = asset("legacy.json")
        val legacy = SeasonResult.evaluate(old.seasonLine("request"))
        for ((key, expected) in old.seasonLine("expected")) {
            val actual = when (key) {
                "games" -> JsonPrimitive(legacy.ids.size)
                "runsAllowed" -> legacy.raw["allowed"]
                in seasonCategories -> legacy.totals[key]
                else -> legacy.raw[key]
            }
            assertEquals("legacy.$key", expected, actual)
        }
        log("legacy", legacy)
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        device.waitForIdle(500)
        Thread.sleep(350)
        check(device.takeScreenshot(File(context.cacheDir, "android-$name.png")))
        device.dumpWindowHierarchy(File(context.cacheDir, "android-$name.xml"))
    }
    private fun node(tag: String): UiObject2 {
        UiTreeCache.refresh()
        return device.wait(Until.findObject(By.res(tag)), 7000) ?: error("Missing control $tag")
    }
    private fun click(tag: String) {
        node(tag).click()
        device.waitForIdle(500)
        UiTreeCache.refresh()
    }
    private fun text(value: String) = assertTrue(value, device.wait(Until.hasObject(By.text(value)), 5000))

    @Test fun scopeAndScreens() {
        check(InstrumentationRegistry.getArguments().getString("isolatedSeasonAvd") == "yes")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu"))
        val input = asset("season.json")
        commonCases(input)
        val fixture = SeasonRoomFixture(input)
        val book = SeasonBook(cups = Json.decodeFromJsonElement(input.getValue("cups")))
        val database = LocalDatabase.forApplication(context)
        fun snapshot() = runBlocking {
            Triple(database.dao().allGames(), database.dao().allTeams(), database.dao().allOperations())
        }
        val store = SeasonStore(context)
        val empty = snapshot()
        check(empty.first.isEmpty() && empty.second.isEmpty() && empty.third.isEmpty() && store.load() == SeasonBook())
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
        try {
            runBlocking {
                for (team in fixture.teams) database.dao().insertTeam(TeamEntity(team.id, team.name, GameJson.encodeToString(team), team.isOpponent))
                for (g in fixture.local) database.dao().insertGame(GameEntity(g.id, GameJson.encodeToString(g), g.revision, g.updatedAt, 1))
            }
            store.save(book)
            assertEquals(book, SeasonStore(context).load())
            val before = snapshot()
            val decoded = GameSnapshotDecoder().snapshot(before.second, before.first)
            assertEquals(0, decoded.skippedGames)
            assertEquals(0, decoded.skippedTeams)
            val facts = SeasonFacts.read(decoded.teams, decoded.games, remote)
            val sourceTeams = facts.overview(book, SeasonQuery()).names.keys.map(fixture::sourceID)
            assertEquals(input.seasonRows("teams").map { it.display("id") }.sorted(), sourceTeams.sorted())
            val d = facts.overview(book, SeasonQuery(fixture.nativeID("D")))
            assertEquals(2, d.ids.size)
            assertEquals(setOf("E","F"), d.counted.map { row ->
                val rivals = listOf(row.display("away"), row.display("home")).map(fixture::sourceID)
                rivals.single { it != "D" }
            }.toSet())
            Log.i("BMSeason","BM_NATIVE sourceTeams=7 establishedIDs=D(g5,g6) rivals=E,F links=${book.teamLinks.size}")
            val overview = facts.overview(book, SeasonQuery("B","cup"))
            assertTrue(overview.players.all { it.seasonRows("lines").isEmpty() && it.seasonRows("points").isEmpty() })
            val cup = facts.detail(overview, book, "B7")
            assertEquals(setOf("g1","g3"), cup.ids.toSet())
            assertEquals(7, cup.raw.seasonInt("runs"))
            assertEquals(6, cup.raw.seasonInt("allowed"))
            assertEquals(0, cup.missing)
            assertEquals(".250", cup.totals.display("average"))
            assertEquals("12.0", cup.totals.display("innings"))
            assertEquals(".962", cup.totals.display("fieldingPercentage"))
            val player = cup.players.single { it.display("id") == "B7" }
            assertEquals(".400", player.display("average"))
            val contacts = PlayerContactProjection.calculate("B7", facts.selectedGames(cup, book, player))
            assertEquals(5, contacts.contacts.size)
            assertEquals(listOf("fly","ground","ground","hardGround","line"),
                contacts.contacts.map { requireNotNull(it.observation).type }.sorted())
            assertEquals(cup.ids.toSet(), contacts.contacts.map { it.gameID }.toSet())
            assertEquals(2, facts.analysis(cup, book).input.games.size)
            for (person in listOf(null, player)) {
                val pdf = SeasonReport.write(context, cup, person)
                PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use {
                    check(it.pageCount > 0)
                }
                pdf.copyTo(File(context.cacheDir, "android-${if (person == null) "team" else "player"}.pdf"))
            }
            val sharedID = remote.directory!!.teams.single().statisticsRoster().id
            val missing = facts.query(book, SeasonQuery(sharedID))
            assertEquals(1, missing.missing)
            assertEquals(1, missing.raw.seasonInt("wins"))
            assertTrue(missing.players.isEmpty())
            val cached = remote.matches.values.single()
            val revoked = listOf(
                remote.copy(credentialExpired = true), remote.copy(requiresRecoveryReview = true),
                remote.copy(directory = null), remote.copy(directory = remote.directory!!.copy(teams = emptyList())),
                remote.copy(matches = mapOf(cached.document.id to cached.copy(accessEpoch = 2))),
                remote.copy(matches = mapOf(cached.document.id to cached.copy(memberID = UUID.randomUUID().toString()))),
                remote.copy(matches = mapOf(cached.document.id to cached.copy(recoveryEpoch = UUID.randomUUID().toString())))
            )
            for (invalid in revoked) {
                assertTrue(SeasonFacts.read(emptyList(), emptyList(), invalid).query(book, SeasonQuery()).ids.isEmpty())
            }
            assertEquals(0, facts.query(book, SeasonQuery("G")).ids.size)
            assertEquals(1, facts.query(book, SeasonQuery("E")).ids.size)
            Log.i("BMSeason","BM_NATIVE Room=5 confirmed=1 blocked=7 g1+g3=7/6 AVG=.250 IP=12.0 FPCT=.962 B7=.400 contacts=5 analysis=2 pdf=2")

            activity.launchActivity(null)
            assertTrue(device.wait(Until.hasObject(By.res("tab-2")), 30000))
            click("tab-2")
            text("切换球队")
            text("赛会管理")
            text("筛选比赛")
            val switch = node("season-teams").visibleBounds
            val manage = node("season-cups").visibleBounds
            val filter = node("season-filter").visibleBounds
            assertTrue("Team, cup and filter must have separate tap targets",
                switch.bottom <= manage.top && manage.bottom <= filter.top)
            click("season-teams")
            click("season-team-B")
            text("3 场比赛")
            click("season-filter")
            click("season-cup-select")
            requireNotNull(device.wait(Until.findObject(By.text("跨年杯")), 5000)).click()
            text("已选 2 / 2 场")
            shot("filter")
            click("season-apply")
            text("2 场比赛")
            text("跨年杯")
            text("已选 2 / 2 场 · 计入 2 场")
            shot("cup")
            click("season-filter")
            click("season-none")
            text("已选 0 / 2 场")
            click("season-apply")
            text("已清空比赛选择")
            text("已选 0 / 2 场 · 计入 0 场")
            text("恢复当前范围全选")
            shot("empty")
            click("season-restore")
            text("跨年杯")
            text("已选 2 / 2 场 · 计入 2 场")
            text("2 场比赛")
            NativeUi.find(device, By.res("season-player-B7")).click()
            node("season-player-detail")
            text(".400")
            shot("player")
            click("season-contacts")
            node("player-contact-summary")
            shot("contacts")
            device.pressBack()
            click("season-player-close")
            NativeUi.find(device, By.res("season-cups")).click()
            node("season-cup-detail")
            shot("standings")
            click("season-standings-B")
            click("season-filter")
            click("season-none")
            text("已选 0 / 2 场")
            click("season-cancel")
            text("2 场比赛")
            click("season-filter")
            click("season-select-g3")
            text("已选 1 / 2 场")
            click("season-mode")
            requireNotNull(device.wait(Until.findObject(By.text("普通比赛")), 5000)).click()
            text("已选 1 / 2 场")
            click("choice-period-year")
            text("已选 1 / 2 场")
            click("season-apply")
            text("1 场比赛")
            click("season-filter")
            click("season-reset")
            text("已选 3 / 3 场")
            click("season-apply")
            text("3 场比赛")
            click("season-teams")
            text("选择球队")
            text("全部时间 · 7 支球队")
            text("星野")
            shot("teams")
            node("season-team-search").text = "no-such-team"
            text("没有匹配的球队，请更换关键词或清空搜索。")
            click("season-team-search-clear")
            NativeUi.find(device, By.res("season-team-$sharedID")).click()
            node("season-missing")
            shot("missing")
            click("season-settings")
            click("season-disable")
            node("season-enable")
            node("stats-season-picker")
            shot("classic")
            click("season-enable")
            node("season-summary")
            assertEquals(before, snapshot())
            assertEquals(book, store.load())
            Log.i("BMSeason","BM_NATIVE coverage=score-only filters=clear/apply/restore/cancel/manual/mode/year/reset search=clear targets=separate fallback=classic restored=true database=unchanged")
        } catch (failure: Throwable) {
            shot("failure")
            throw failure
        } finally {
            androidTeamDirectoryTestOverride = null
        }
    }
}
