package cc.baseballmaster.scorekeeper

import android.content.Intent
import android.graphics.Point
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

abstract class SamePlayFixture {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context = instrumentation.targetContext
    protected val device = UiDevice.getInstance(instrumentation)
    protected fun find(tag: String) = NativeUi.find(device, By.res(tag))
    protected fun click(tag: String) {
        find(tag).click()
        device.waitForIdle(500)
    }

    private fun <T> db(block: suspend (LocalDatabase) -> T) = runBlocking {
        val database = LocalDatabase.open(context)
        try { block(database) } finally { database.close() }
    }

    protected fun open(pro: Boolean = false, runner: Boolean = false, setup: List<Command> = emptyList(),
        innings: Int = 6): Game {
        Configurator.getInstance().setWaitForIdleTimeout(500).setWaitForSelectorTimeout(3000)
        val game = db { database ->
            val repository = GameRepository(database)
            val team = repository.createTeam("海浪队", SampleRoster)
            var created = repository.createGame(team, "红枫队", SampleRoster, GameMode.standard, true,
                Rules(recordingMethod = if (pro) "situation" else "traditional", innings = innings))
            if (runner) created = repository.command(created.id, Command("play", outcome = Outcome.double), created.revision)
            for (command in setup) created = repository.command(created.id, command, created.revision)
            repository.pitch(created.id, PitchAction.ball, created.revision)
        }
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.res("tab-0")), 20_000))
        click("tab-0")
        click("game-${game.id}")
        return game
    }

    private fun load(id: String) = db { GameRepository.decode(requireNotNull(it.dao().game(id))) }

    protected fun confirm(before: Game, button: String): Game {
        assertEquals(before.revision, load(before.id).revision)
        assertTrue(find(button).isEnabled)
        click(button)
        val timeout = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < timeout) {
            val result = load(before.id)
            if (result.revision > before.revision) {
                assertEquals(before.revision + 1, result.revision)
                return result
            }
            SystemClock.sleep(100)
        }
        error("未保存本球")
    }

    protected fun shot(name: String) {
        device.waitForIdle()
        device.takeScreenshot(File(context.getExternalFilesDir(null), "090-$name.png"))
    }

}

@RunWith(AndroidJUnit4::class)
class SamePlayFlowTest : SamePlayFixture() {
    @Test fun sameFieldInBothAppearances() {
        val prefs = context.getSharedPreferences("baseballmaster-settings", 0)
        val previous = prefs.getString("appAppearance", null)
        try {
            assertTrue(prefs.edit().putString("appAppearance", "light").commit())
            val before = open(pro = true, runner = true)
            fun capture(mode: String) {
                find("record-play")
                shot("$mode-game")
                click("record-play")
                click("pro-outcome-single")
                click("choice-球型-line")
                val field = find("contact-field")
                val bounds = field.visibleBounds
                shot("$mode-contact")
                field.click(Point(bounds.centerX(), bounds.top + bounds.height() / 4))
                click("fielding-9")
                return require(find("save-play").isEnabled)
            }
            capture("light")
            assertTrue(prefs.edit().putString("appAppearance", "dark").commit())
            context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            assertTrue(device.wait(Until.hasObject(By.res("tab-0")), 20_000))
            click("tab-0")
            click("game-${before.id}")
            capture("dark")
            assertEquals(before.revision + 1, confirm(before, "save-play").revision)
        } finally {
            assertTrue(prefs.edit().putString("appAppearance", previous).commit())
        }
    }

    @Test fun basicAndProSingleThenRightFieldError() {
        for (pro in listOf(false, true)) {
            val before = open(pro)
            click("record-play")
            if (pro) {
                click("pro-outcome-single")
                click("choice-球型-line")
                val field = find("contact-field")
                val bounds = field.visibleBounds
                field.click(Point(bounds.centerX(), bounds.top + bounds.height() / 4))
                click("fielding-9")
                click("contact-follow-up")
                click("choice-follow-0-0-3")
            } else {
                click("arrival-3")
                click("cause-hit-follow-up")
            }
            click("action-error-0")
            click("action-error-0-option-9")
            find("choice-follow-0-0-3")
            shot(if (pro) "pro-hit" else "basic-hit")
            val after = confirm(before, "save-play")
            assertEquals(Outcome.single, after.journal.last().command.outcome)
            assertEquals(before.batter.id, after.bases[2])
            assertEquals(1, after.homeErrors)
            assertEquals(1, after.awayHits)
            assertEquals(1, after.fielding[before.fieldingPositions[9]]?.errors)
            assertEquals(before.cursor + 1, after.cursor)
            assertEquals(before.totalPitches + 1, after.totalPitches)
        }
    }

    @Test fun basicDoubleThenErrorPreservesTwoBases() {
        val before = open()
        click("record-play")
        click("arrival-3")
        click("cause-hit-follow-up")
        click("initial-hit")
        click("initial-hit-option-double")
        click("action-error-0")
        click("action-error-0-option-9")
        val after = confirm(before, "save-play")
        assertEquals(Outcome.double, after.journal.last().command.outcome)
        assertEquals(2, after.batting.getValue(before.batter.id).totalBases)
        assertEquals(before.batter.id, after.bases[2])
        assertEquals(1, after.homeErrors)
    }

    @Test fun passedBallThenThirdBasemanDropsThrow() {
        val before = open(runner = true)
        click("record-runner")
        click("runner-event-passedBall")
        click("add-follow-up")
        click("remove-follow-up-0")
        click("add-follow-up")
        click("action-kind-0")
        click("action-kind-0-option-receivingError")
        click("action-receiver-0")
        click("action-receiver-0-option-5")
        find("choice-follow-0-2-4")
        shot("passed-ball")
        val after = confirm(before, "save-runner")
        assertEquals(before.cursor + 1, after.cursor)
        assertEquals(before.totalPitches, after.totalPitches)
        assertEquals(1, after.reportFielding[before.fieldingPositions[2]]?.passedBalls)
        assertEquals(1, after.homeErrors)
        assertEquals(1, after.awayRuns)
        assertEquals(1, after.fielding[before.fieldingPositions[5]]?.errors)
    }

    @Test fun catcherPickoffExplicitlyAmendsOnlyTheSelectedPitch() {
        val before = open(runner = true)
        click("record-runner")
        click("runner-event-defensiveErrorAdvance")
        click("choice-最终位置-2-4")
        click("add-pickoff")
        click("attach-previous-pitch")
        shot("pickoff")
        val after = confirm(before, "save-runner")
        assertEquals(before.cursor, after.cursor)
        assertEquals(before.entries.last().id, after.entries.last().id)
        assertEquals(before.totalPitches, after.totalPitches)
        assertEquals(1, after.balls)
        assertEquals(1, after.homeErrors)
        assertEquals(1, after.awayRuns)
        assertEquals(1, after.fielding[before.fieldingPositions[2]]?.errors)
        val command = after.journal.last().command
        assertEquals(PitchAction.ball, command.pitch)
        assertEquals(2, command.followUps.single().targetBase)
        assertEquals(listOf(2), command.followUps.single().route)
    }

    @Test fun loadedWalkWithWildPitchCountsOneRbiAndOnePitch() {
        val before = open(setup = List(3) { Command("play", outcome = Outcome.single) } +
            List(2) { Command("pitch", pitch = PitchAction.ball) })
        click("record-special")
        click("special-fourth-ball")
        click("choice-fourth-ball-fourthBallWP")
        click("runner-card-2")
        click("choice-最终位置-2-4")
        shot("walk-wp")
        val after = confirm(before, "save-fourth-ball")
        assertEquals(before.totalPitches + 1, after.totalPitches)
        assertEquals(2, after.awayRuns)
        assertEquals(1, after.batting.getValue(before.batter.id).runsBattedIn)
        assertEquals(1, after.pitching.getValue(before.pitcher.id).wildPitches)
        assertEquals(listOf(2, 4), after.journal.last().command.playRuling?.pitchAdvances)
    }

    @Test fun proThirdStrikeThrowOutWithOtherRunnerAdvancing() {
        val before = open(pro = true, runner = true, setup = List(2) {
            Command("pitch", pitch = PitchAction.calledStrike)
        })
        click("record-special")
        click("special-droppedThirdStrike")
        click("choice-third-strike-thirdStrikeOut")
        click("runner-card-2")
        click("choice-最终位置-2-3")
        shot("third-strike")
        val after = confirm(before, "save-dropped-third")
        assertEquals(1, after.outs)
        assertEquals(1, after.batting.getValue(before.batter.id).strikeouts)
        assertEquals(before.bases[1], after.bases[2])
        assertEquals(listOf(2, 3), after.journal.last().command.playRuling?.pitchRoute)
        assertEquals(1, after.reportFielding.getValue(before.fieldingPositions.getValue(2)).assists)
        assertEquals(1, after.reportFielding.getValue(before.fieldingPositions.getValue(3)).putouts)
    }

    @Test fun pitcherRundownAddsNoPitch() {
        val before = open(runner = true)
        click("record-runner")
        click("runner-calls")
        click("choice-runner-call-rundownForward")
        click("choice-pitch-route-6")
        click("choice-pitch-route-5")
        shot("rundown")
        val after = confirm(before, "save-runner")
        assertEquals(before.totalPitches, after.totalPitches)
        assertEquals(1, after.outs)
        assertEquals(1, after.batting.getValue(requireNotNull(before.bases[1])).caughtStealing)
        assertEquals(listOf(1, 6, 5), after.journal.last().command.playRuling?.pitchRoute)
    }

    @Test fun oneOfTwoRunsPrecedesThirdOutThenCorrectOrderFromHistory() {
        val before = open(setup = listOf(Outcome.groundOut, Outcome.groundOut, Outcome.single, Outcome.double)
            .map { Command("play", outcome = it) })
        click("record-play")
        click("arrival--1")
        click("cause-hit-out")
        click("runner-card-2")
        click("choice-最终位置-2-4")
        click("choice-tag-route-0-9")
        click("choice-tag-route-0-4")
        click("third-out")
        click("third-out-option-tag")
        click("choice-touch-home-1")
        shot("third-out-order")
        val after = confirm(before, "save-play")
        assertEquals(1, after.awayRuns)
        val moves = after.journal.last().command.decisions.orEmpty().associateBy { it.origin }
        assertEquals(true, moves.getValue(3).scoredBeforeThirdOut)
        assertEquals(false, moves.getValue(2).scoredBeforeThirdOut)
        click("game-history")
        click("correct-record-${after.cursor - 1}")
        click("edit-correction")
        click("choice-touch-home-2")
        click("save-play")
        find("correction-reason").text = "两人均先于第三出局触本"
        instrumentation.runOnMainSync {
            val manager = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            android.view.inspector.WindowInspector.getGlobalWindowViews().forEach {
                manager.hideSoftInputFromWindow(it.windowToken, 0)
            }
        }
        device.waitForIdle()
        assertEquals("更正后 2:0", find("history-preview-score").text)
        val corrected = confirm(after, "save-history-correction")
        assertEquals(2, corrected.awayRuns)
        assertEquals(after.totalPitches, corrected.totalPitches)
        assertEquals(after.cursor, corrected.cursor)
    }
}
