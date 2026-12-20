package cc.baseballmaster.scorekeeper

import android.content.Intent
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import cc.baseballmaster.core.Game
import cc.baseballmaster.core.GameMode
import cc.baseballmaster.core.Rules
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

/** Only seed an empty match. Every scoring action goes through the original MainActivity. */
@RunWith(AndroidJUnit4::class)
class LiveScoringFlowTest : SamePlayFixture() {
    private fun artifact(name: String) = File(context.cacheDir, "live-$name")

    // The host checks the emulator's hinge angle and device state before releasing each step.
    private fun posture(game: Game, stage: String) {
        if (InstrumentationRegistry.getArguments().getString("liveFold") != "yes") return
        artifact("request").writeText(stage)
        val ready = artifact("$stage-ok")
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (!ready.exists() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(200)
        assertTrue("Waiting for verified posture $stage", ready.exists())
        capture(game, stage)
        val stored = room { db -> GameRepository.decode(requireNotNull(db.dao().game(game.id))) }
        assertEquals(game.revision, stored.revision)
        assertEquals(game.journal.map { it.id }, stored.journal.map { it.id })
        assertEquals(game.situation(), stored.situation())
    }

    @get:Rule val diagnostics = object : TestWatcher() {
        override fun failed(e: Throwable, description: Description) {
            device.takeScreenshot(artifact("failure.png"))
            device.dumpWindowHierarchy(artifact("failure.xml"))
        }
    }

    @Before fun disposableEmulatorOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedLiveAvd") == "yes")
        assertEquals("cc.baseballmaster.scorekeeper.preview", context.packageName)
        Configurator.getInstance().setWaitForIdleTimeout(350).setWaitForSelectorTimeout(2500)
    }

    private fun room(block: suspend (LocalDatabase) -> Game): Game = runBlocking {
        val db = LocalDatabase.open(context)
        try { block(db) } finally { db.close() }
    }

    private fun openScorebook(game: Game) {
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.res("tab-0")), 20_000))
        click("tab-0")
        click("game-${game.id}")
        find("pitch-ball")
    }

    private fun capture(game: Game, scene: String) {
        find("record-play")
        device.waitForIdle(800)
        UiTreeCache.refresh()
        val runners = game.bases.count { it != null }
        assertTrue(device.wait(Until.hasObject(By.text("垒上 $runners 人")), 4000))
        val players = game.fieldingPositions.values.map { id -> game.fieldingTeam.players.single { it.id == id } }
        assertEquals(9, players.size)
        for (player in players) assertTrue("Missing fielder ${player.name}", device.hasObject(By.text(player.name)))
        for (button in listOf("pitch-ball", "pitch-calledStrike", "pitch-swingingStrike", "pitch-foul",
            "record-play", "record-runner", "record-special", "undo", "redo", "finish-game")) {
            assertTrue("Missing $button", device.hasObject(By.res(button)))
        }
        assertTrue(device.takeScreenshot(artifact("$scene.png")))
        device.dumpWindowHierarchy(artifact("$scene.xml"))
        Log.i("BMLive", "$scene pitches=${game.totalPitches} inning=${game.inning} away=${game.awayRuns} " +
            "home=${game.homeRuns} balls=${game.balls} strikes=${game.strikes} outs=${game.outs} " +
            "bases=${game.bases.map { it != null }} revision=${game.revision} cursor=${game.cursor}")
    }

    // Trace just the physical tap and commit. Accessibility tree traversal can
    // exhaust ART's method buffer before the scorekeeper receives the tap.
    private fun tracedWalk(game: Game): Game {
        val button = find("pitch-ball")
        assertTrue(button.isEnabled)
        val point = button.visibleBounds
        SQLiteDatabase.openDatabase(context.getDatabasePath("baseballmaster.db").path, null,
            SQLiteDatabase.OPEN_READONLY, { _ -> }).use { reader ->
            val args = arrayOf(game.id)
            fun revision() = DatabaseUtils.longForQuery(reader, "SELECT revision FROM games WHERE id = ?", args)
            assertEquals(game.revision, revision())
            Debug.startMethodTracing(artifact("walk.trace").absolutePath, 256 * 1024 * 1024)
            try {
                assertTrue(device.click(point.centerX(), point.centerY()))
                val timeout = SystemClock.uptimeMillis() + 30_000
                while (revision() == game.revision) {
                    check(SystemClock.uptimeMillis() < timeout) { "未保存第四坏球" }
                    SystemClock.sleep(15)
                }
            } finally { Debug.stopMethodTracing() }
            assertEquals(game.revision + 1, revision())
        }
        return room { db -> GameRepository.decode(requireNotNull(db.dao().game(game.id))) }
    }

    @Test fun scoreWalkUndoRedoAndWildPitch() {
        var game = room { db ->
            check(db.dao().allGames().isEmpty() && db.dao().allTeams().isEmpty())
            val repo = GameRepository(db)
            fun roster(names: String) = names.split(" ").mapIndexed { index, name -> "$name,${index + 1}" }.joinToString("\n")
            val home = repo.createTeam("飞鹰", roster("赵一鸣 高博文 邵子谦 何俊熙 梁天佑 彭奕辰 罗凯 杜明泽 郑文轩"))
            repo.createGame(home, "海浪", "陈昊,12 周子墨,7 林宇轩,18 王星野,23 许嘉树,5 韩一川,9 顾晨,3 沈亦航,16 唐乐天,21".replace(" ", "\n"),
                GameMode.standard, true, Rules(recordingMethod = "situation"))
        }
        assertFalse(game.practice)
        openScorebook(game)
        click("pitch-ball")
        game = confirm(game, "confirm-opening-pitch")
        for (key in listOf("calledStrike", "swingingStrike", "foul", "ball", "ball", "ball")) {
            game = confirm(game, "pitch-$key")
        }
        assertEquals(7, game.totalPitches)
        assertEquals("BB", game.entries.last().notation)
        repeat(2) {
            click("record-special")
            game = confirm(game, "special-intentionalWalk")
        }
        for (key in listOf("calledStrike", "ball", "ball", "ball")) game = confirm(game, "pitch-$key")
        assertEquals(11, game.totalPitches)
        assertEquals(3, game.balls)
        assertEquals(1, game.strikes)
        assertEquals(0, game.outs)
        assertEquals(0, game.awayRuns)
        assertTrue(game.bases.all { it != null })
        capture(game, "ready")
        posture(game, "half-open")
        posture(game, "folded")

        val walk = tracedWalk(game)
        assertEquals(game.totalPitches + 1, walk.totalPitches)
        assertEquals(1, walk.awayRuns)
        assertEquals("BB", walk.entries.last().notation)
        capture(walk, "walk")
        val undone = confirm(walk, "undo")
        assertEquals(game.situation(), undone.situation())
        assertEquals(game.totalPitches, undone.totalPitches)
        capture(undone, "undo")
        val restored = confirm(undone, "redo")
        assertEquals(walk.situation(), restored.situation())
        assertEquals(walk.totalPitches, restored.totalPitches)
        capture(restored, "redo")
        posture(restored, "unfolded")
        val base = confirm(restored, "undo")
        click("record-special")
        click("special-fourth-ball")
        click("choice-fourth-ball-fourthBallWP")
        click("runner-card-2")
        click("choice-最终位置-2-4")
        find("save-fourth-ball")
        device.waitForIdle(800)
        assertTrue(device.takeScreenshot(artifact("decision.png")))
        val wild = confirm(base, "save-fourth-ball")
        assertEquals(12, wild.totalPitches)
        assertEquals(2, wild.awayRuns)
        assertEquals("BB WP", wild.entries.last().notation)
        assertEquals(1, wild.pitching.getValue(base.pitcher.id).wildPitches)
        assertEquals(1, wild.batting.getValue(base.batter.id).runsBattedIn)
        assertEquals(listOf(base.batter.id, base.bases[0], null), wild.bases)
        assertEquals(wild.journal.size, wild.cursor)
        capture(wild, "wild")
        posture(wild, "folded-again")
        artifact("saved-id").writeText(wild.id)
    }

    @Test fun continueAfterProcessRestart() {
        val game = room { db ->
            val row = requireNotNull(db.dao().game(artifact("saved-id").readText()))
            assertEquals(row.revision, db.dao().operationCount(row.id).toLong())
            GameRepository.decode(row)
        }
        assertEquals(12, game.totalPitches)
        assertEquals(2, game.awayRuns)
        assertEquals("BB WP", game.entries.last().notation)
        openScorebook(game)
        capture(game, "reopened")
        posture(game, "unfolded-after-restart")
        var next = game
        repeat(3) { next = confirm(next, "pitch-calledStrike") }
        assertEquals(15, next.totalPitches)
        assertEquals(1, next.outs)
        assertEquals(2, next.awayRuns)
        assertEquals(game.bases, next.bases)
        capture(next, "next")
    }
}
