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

@RunWith(AndroidJUnit4::class)
class SamePlayFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun find(tag: String) = NativeUi.find(device, By.res(tag))
    private fun click(tag: String) {
        find(tag).click()
        device.waitForIdle(500)
    }

    private fun <T> db(block: suspend (LocalDatabase) -> T) = runBlocking {
        val database = LocalDatabase.open(context)
        try { block(database) } finally { database.close() }
    }

    private fun open(pro: Boolean = false, runner: Boolean = false): Game {
        Configurator.getInstance().setWaitForIdleTimeout(500).setWaitForSelectorTimeout(3000)
        val game = db { database ->
            val repository = GameRepository(database)
            val team = repository.createTeam("海浪队", SampleRoster)
            var created = repository.createGame(team, "红枫队", SampleRoster, GameMode.standard, true,
                Rules(recordingMethod = if (pro) "situation" else "traditional"))
            if (runner) created = repository.command(created.id, Command("play", outcome = Outcome.double), created.revision)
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

    private fun confirm(before: Game, button: String): Game {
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

    private fun shot(name: String) {
        device.waitForIdle()
        device.takeScreenshot(File(context.getExternalFilesDir(null), "090-$name.png"))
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
}
