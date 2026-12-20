package cc.baseballmaster.scorekeeper

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Debug instrumentation only. The normal activity and Room database run on an empty disposable AVD. */
@RunWith(AndroidJUnit4::class)
class TournamentFlowTest {
    @get:Rule val activity = ActivityTestRule(MainActivity::class.java, false, false)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private val fold = args.getString("seasonLayout") == "fold"
    private val db by lazy { LocalDatabase.forApplication(context) }
    private val book by lazy { SeasonStore(db) }
    private fun file(name: String) = File(context.cacheDir, "live-$name")
    private fun find(tag: String): UiObject2 {
        UiTreeCache.refresh()
        return device.wait(Until.findObject(By.res(tag)), 10_000) ?: error("missing $tag")
    }
    private fun tap(tag: String) {
        // The first Compose layout can replace a tab between discovery and click on API 31.
        StatisticsUi.use(device, By.res(tag), scroll = false) { it.click() }
        device.waitForIdle(420)
    }
    private fun scroll(tag: String) { NativeUi.find(device, By.res(tag)).click(); device.waitForIdle(420) }
    private fun text(label: String) = device.wait(Until.findObject(By.text(label)), 10_000) ?: error("missing $label")
    private fun absent(tag: String) { UiTreeCache.refresh(); assertFalse("unexpected $tag", device.hasObject(By.res(tag))) }
    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(90) {
            if (condition()) return
            SystemClock.sleep(160)
        }
        error("timed out waiting for $what")
    }
    private fun shot(name: String) {
        inst.waitForIdleSync(); device.waitForIdle(600); SystemClock.sleep(250)
        check(device.takeScreenshot(file("$name.png")))
        device.dumpWindowHierarchy(file("$name.xml"))
        Log.i("BMSeason", "captured $name")
    }
    private fun scene(name: String, verify: () -> Unit) {
        verify()
        shot(if (fold) "fold-open-$name" else "android-$name")
        if (fold) for (action in listOf("close", "open")) {
            val stage = "$action-$name"
            file("request").writeText(stage)
            val ack = file("$stage-ok")
            repeat(240) { if (!ack.exists()) SystemClock.sleep(200) }
            check(ack.exists())
            device.waitForIdle(600)
            verify()
            if (action == "close") shot("fold-cover-$name")
        }
    }
    private fun runScenario(block: () -> Unit) {
        check(args.getString("isolatedSeasonAvd") == "yes")
        check(android.os.Build.HARDWARE.startsWith("ranchu") && context.packageName == "cc.baseballmaster.scorekeeper.preview")
        Configurator.getInstance().setWaitForIdleTimeout(450).setWaitForSelectorTimeout(3000)
        try {
            check(runBlocking { db.dao().allGames().isEmpty() && db.dao().allTeams().isEmpty() })
            check(book.load() == SeasonBook())
            block()
        } catch (failure: Throwable) {
            runCatching { shot("failure") }
            throw failure
        } finally { androidTeamDirectoryTestOverride = null }
    }

    @Test fun personal() = runScenario {
        val source = inst.context.assets.open("season.json").bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val fixture = SeasonRoomFixture(source)
        runBlocking {
            for (team in fixture.teams) db.dao().insertTeam(TeamEntity(team.id, team.name, GameJson.encodeToString(team), team.isOpponent))
            for (game in fixture.local) db.dao().insertGame(GameEntity(game.id, GameJson.encodeToString(game), game.revision, game.updatedAt, 1))
        }
        book.save(SeasonBook(cups = Json.decodeFromJsonElement(source.getValue("cups"))))
        activity.launchActivity(null)
        tap("tab-4")
        scene("personal") {
            for (id in listOf(0, 1, 4, 2, 3)) find("tab-$id")
            find("choice-tournaments-team"); find("season-cup-cup"); text("跨年杯")
        }
        tap("choice-tournaments-team")
        find("team-cups-refresh")
        absent("team-cup-create")
        tap("choice-tournaments-personal")
        tap("season-cup-create")
        find("season-edit-name").text = "春季交流赛"
        tap("season-cup-save")
        waitFor("empty cup") { book.load().cups.size == 2 }
        val empty = book.load().cups.single { it.name == "春季交流赛" }
        assertTrue(empty.members.isEmpty())
        tap("season-cup-list")
        tap("season-cup-cup")
        tap("season-standings-A")
        text("已选 2 · 计入 2")
        absent("stats-open-cups"); absent("stats-add-cup")
        tap("stats-open-game-filter")
        tap("season-none"); scroll("stats-team-game-g1"); tap("stats-save-filter")
        text("已选 1 · 计入 1"); find("stats-reset-games")
        tap("stats-season-picker"); tap("stats-season-picker-option-2027")
        text("已选 1 · 计入 1"); text("1 场比赛 · 0胜0负1平"); absent("stats-reset-games")
        shot(if (fold) "fold-open-year" else "android-year")
        tap("stats-team-picker"); tap("stats-team-picker-option-E")
        find("stats-open-game-filter"); absent("stats-cup")
        shot(if (fold) "fold-open-no-cup" else "android-no-cup")
        tap("stats-team-picker"); tap("stats-team-picker-option-B")
        tap("stats-cup"); tap("stats-cup-cup")
        scene("statistics") {
            text("海鹰 · 对手"); text("跨年杯"); text("已选 2 · 计入 2"); text("2 场比赛 · 1胜1负0平")
        }
        tap("tab-1"); tap("stats-links"); find("season-link-from")
        tap("choice-links-player"); text("同一名球员有两份记录？")
        tap("stats-links-back")
        tap("tab-0"); tap("new-game")
        scroll("setup-opponent"); scroll("choose-roster-B")
        scroll("setup-scheduled-toggle")
        scroll("setup-personal-cup"); tap("setup-personal-cup-${empty.id}")
        NativeUi.find(device, By.res("setup-personal-cup"))
        shot(if (fold) "fold-open-new-game" else "android-new-game")
        scroll("start-game")
        waitFor("assigned game") { book.load().cups.single { it.id == empty.id }.members.size == 1 }
        val assigned = book.load().cups.single { it.id == empty.id }.members.single()
        runBlocking {
            assertEquals(6, db.dao().allGames().size)
            assertTrue(GameRepository.decode(requireNotNull(db.dao().game(assigned))).isScheduled)
        }
        Log.i("BMSeason", "offline personal create empty; A checked g1 -> 2027 draw; E no menu; B opponent 2/2; schedule assigned")
    }

    private class Directory : TeamDirectoryStorage {
        override val monitor = Any()
        private var snapshot = TeamDirectoryState()
        override fun load() = snapshot
        override fun save(state: TeamDirectoryState) { snapshot = state }
    }

    /** In-memory credentials over the test harness's adb reverse to the real server. */
    private inner class Account {
        private val token = TeamSecrets.random()
        private val transport = TeamTransport { method, path, body ->
            Socket("127.0.0.1", requireNotNull(args.getString("fixturePort")).toInt()).use { socket ->
                socket.soTimeout = 8_000
                val data = body?.toString()?.encodeToByteArray() ?: byteArrayOf()
                val header = "$method /api/v3/$path HTTP/1.0\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n" +
                    "X-BM-Protocol: 1\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\n\r\n"
                socket.getOutputStream().apply { write(header.encodeToByteArray()); write(data); flush() }
                val reply = socket.getInputStream().bufferedReader().readText()
                val json = Json.parseToJsonElement(reply.substringAfter("\r\n\r\n")).jsonObject
                val status = reply.substringBefore("\r\n").split(' ')[1].toInt()
                if (status !in 200..299) throw TeamServiceFault(status, json["error"]?.jsonObject?.seasonText("code") ?: "error")
                json
            }
        }
        val session = TeamDirectorySession(TeamDirectoryClient(transport), Directory(), "Android")
        init { session.refresh() }
        fun create(name: String): String {
            session.prepareCreate(name, "管理员"); session.sendPending()
            return session.refresh().teams.single { it.name == name }.id
        }
        fun join(owner: Account, teamID: String, role: TeamRole) {
            owner.session.prepareInvite(teamID, role)
            val invitation = owner.session.sendPending().request.body.getValue("token").jsonPrimitive.content
            session.prepareJoin(invitation, "成员"); session.sendPending(); session.refresh()
        }
        fun publish(team: String, body: JsonObject): SharedMatchDocument {
            val request = JsonObject(body + ("operationID" to JsonPrimitive(UUID.randomUUID().toString())))
            return SharedMatchDocument(transport.request("POST", "teams/$team/games", request))
        }
        fun launch() {
            androidTeamDirectoryTestOverride = { session }
            activity.launchActivity(null)
            tap("tab-4"); tap("choice-tournaments-team")
        }
    }

    @Test fun shared() = runScenario {
        val admin = Account()
        val scorer = Account()
        val member = Account()
        val teamID = admin.create("星野棒球队")
        scorer.join(admin, teamID, TeamRole.scorer)
        member.join(admin, teamID, TeamRole.member)
        val games = Json.parseToJsonElement(file("games.json").readText()).jsonArray
        val final = admin.publish(teamID, games[0].jsonObject)
        val live = scorer.publish(teamID, games[1].jsonObject)
        val source = games[0].jsonObject.seasonLine("payload").display("id")
        val running = games[1].jsonObject.seasonLine("payload").display("id")
        val mine = SeasonBook(cups = listOf(SeasonCup("local", "周末比赛", setOf(source))))
        book.save(mine)
        admin.launch()
        tap("team-cup-create")
        find("team-cup-name").text = "春季联赛"
        tap("team-cup-game-${final.id}"); tap("team-cup-save")
        val cup = admin.session.let { session ->
            waitFor("admin post") { session.teamCups(teamID).list.cups.size == 1 }
            session.teamCups(teamID).list.cups.single()
        }
        assertEquals(listOf(final.id), cup.gameIDs)
        find("team-cup-${cup.id}")
        activity.finishActivity()
        scorer.launch()
        tap("team-cup-${cup.id}"); tap("team-cup-edit")
        absent("team-cup-create"); absent("team-cup-name"); absent("team-cup-delete"); absent("team-cup-game-${final.id}")
        text("赛会已有 1 场比赛，添加后仍会保留。")
        text("新增 0 场")
        assertFalse(find("team-cup-save").isEnabled)
        tap("team-cup-game-${live.id}")
        text("新增 1 场")
        assertTrue(find("team-cup-save").isEnabled)
        shot(if (fold) "fold-open-scorer" else "android-scorer")
        tap("team-cup-save")
        waitFor("scorer post") { member.session.teamCups(teamID).list.cups.single().gameIDs.size == 2 }
        find("team-cup-${cup.id}")
        activity.finishActivity()
        member.launch()
        scene("shared") {
            text("春季联赛"); text("2 场比赛"); absent("team-cup-create")
        }
        tap("team-cup-${cup.id}")
        find("season-cup-detail"); absent("team-cup-edit")
        val team = sharedStatisticsID(teamID)
        tap("season-standings-$team")
        scene("shared-statistics") {
            text("球队 · 春季联赛"); text("已选 2 · 计入 1"); find("stats-excluded")
        }
        tap("stats-cup"); text("周末比赛"); text("球队 · 春季联赛")
        shot(if (fold) "fold-open-menu" else "android-menu")
        tap("stats-cup-local"); text("已选 1 · 计入 1")
        tap("stats-cup"); tap("stats-cup-team:$teamID:${cup.id}")
        tap("stats-open-game-filter")
        scene("excluded") {
            find("stats-excluded-$running"); text("未计入 · 比赛进行中"); text("已选 2 · 计入 1")
        }
        tap("season-cancel")
        tap("tab-1"); tap("open-team-sharing")
        scroll("open-shared-team-$teamID"); scroll("shared-open-statistics")
        find("shared-stats-scope")
        scroll("stats-cup"); tap("stats-cup-team:$teamID:${cup.id}")
        text("已选 2 · 计入 1")
        shot(if (fold) "fold-open-team-entry" else "android-team-entry")
        assertEquals(mine, book.load())
        assertTrue(runBlocking { db.dao().allGames().isEmpty() })
        assertEquals(setOf(final.id, live.id), member.session.teamCups(teamID).list.cups.single().gameIDs.toSet())
        Log.i("BMSeason", "loopback admin create, scorer append, member read-only, 2 selected 1 counted, both entry points; personal unchanged")
    }
}
