package cc.baseballmaster.scoring.rules

import kotlinx.serialization.json.*
import kotlin.test.*

/** Confirmed innings come from the mound history, not the number of IP or a turn to field. */
class PitcherLimitsTest {
    private fun seed(rules: Rules) = responsibilityStart(rules)

    private fun Game.usageFor(id: String) = pitcherUsage().single {
        it.jsonObject.getValue("id").jsonPrimitive.content == id
    }.jsonObject

    private fun Game.noticesFor(id: String) =
        usageFor(id).getValue("notices").jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun pitcherLimitUsesMoundConfirmationAndActualPitchesAcrossHalves() {
        val initial = seed(Rules(pitchLimit = 2, pitcherInningsLimit = 1))
        val starter = initial.pitcher.id
        var game = MatchEngine.apply(initial, Command("clock", text = "start"))
        assertEquals(mapOf(starter to setOf(1)), game.pitcherInnings)
        repeat(3) { game = MatchEngine.apply(game, Command("play", outcome = Outcome.groundOut)) }
        assertFalse(game.isTop)
        assertEquals(mapOf(starter to setOf(1)), game.pitcherInnings)
        assertEquals(3, game.pitching.getValue(starter).outsRecorded)
        game = MatchEngine.apply(game, Command("endHalf"))
        game = MatchEngine.apply(game, Command("clock", text = "pause"))
        game = MatchEngine.apply(game, Command("clock", text = "resume"))
        game = MatchEngine.apply(game, Command("note", text = "进入第二局"))
        assertEquals(2, game.inning)
        assertEquals(mapOf(starter to setOf(1)), game.pitcherInnings)
        val legacy = game.copy(
            pitcherInningUsageCurrent = false,
            pitcherInnings = mutableMapOf(starter to setOf(1, 2), game.awayPitcherID!! to setOf(1)),
        )
        val stored = GameJson.encodeToString(legacy)
        assertFalse("INNINGS_EXCEEDED" in legacy.noticesFor(starter))
        assertEquals(stored, GameJson.encodeToString(legacy))

        val reliever = game.fieldingPositions.getValue(2)
        val changed = MatchEngine.apply(legacy, Command("pitcher", playerID = reliever))
        assertEquals(mapOf(starter to setOf(1), reliever to setOf(2)), changed.pitcherInnings)
        assertEquals(0, changed.pitching[reliever]?.pitches ?: 0)
        assertEquals(game.pitcherInnings, MatchEngine.undo(changed).pitcherInnings)
        assertEquals(changed.pitcherInnings, MatchEngine.redo(MatchEngine.undo(changed)).pitcherInnings)

        val returned = MatchEngine.apply(changed, Command("pitcher", playerID = starter))
        assertEquals(setOf(1, 2), returned.pitcherInnings[starter])
        assertEquals(setOf(2), returned.pitcherInnings[reliever])
        assertEquals(3, returned.usageFor(starter).getValue("pitches").jsonPrimitive.int)
        assertTrue("PITCH_LIMIT" in returned.noticesFor(starter))
        assertTrue("INNINGS_EXCEEDED" in returned.noticesFor(starter))
        val next = MatchEngine.apply(returned, Command("pitch", pitch = PitchAction.ball))
        assertEquals(4, next.pitching.getValue(starter).pitches)
        assertEquals(3, next.pitching.getValue(starter).outsRecorded)
        assertFalse(next.isFinal)
    }

    @Test
    fun undoOfTheFirstPitchKeepsTheImplicitPlayBallPitcherInning() {
        val initial = seed(Rules(pitcherInningsLimit = 1))
        val pitcher = initial.pitcher.id
        assertTrue(initial.pitcherInnings.isEmpty())
        val first = MatchEngine.apply(initial, Command("pitch", pitch = PitchAction.ball, at = 1_000))
        val undone = MatchEngine.undo(first)
        assertEquals(1_000L, undone.clockRunningSince)
        assertEquals(0, undone.totalPitches)
        assertNull(undone.pitching[pitcher])
        assertEquals(setOf(1), undone.pitcherInnings[pitcher])
        assertTrue("INNINGS_LIMIT" in undone.noticesFor(pitcher))
        val redone = MatchEngine.redo(undone)
        assertEquals(1, redone.totalPitches)
        assertEquals(first.pitching, redone.pitching)
        assertEquals(first.pitcherInnings, redone.pitcherInnings)
    }

    @Test
    fun warningAppliesToCurrentPitcherOnlyAndLimitDoesNotPreventScoring() {
        val start = seed(Rules(pitchLimit = 2, pitchWarningRemaining = 1))
        val pitcher = start.pitcher.id
        val first = start.submitE(Command("pitch", pitch = PitchAction.ball))
        assertEquals(listOf("PITCH_WARNING"), first.noticesFor(pitcher))
        val changed = first.submitE(Command("pitcher", playerID = "home-10"))
        assertTrue(changed.noticesFor(pitcher).isEmpty())
        val reached = first.submitE(Command("pitch", pitch = PitchAction.calledStrike))
        assertEquals(listOf("PITCH_LIMIT"), reached.noticesFor(pitcher))
        val continued = reached.submitE(Command("pitch", pitch = PitchAction.ball))
        assertEquals(3, continued.totalPitches)
        assertEquals(0, continued.outs)
        assertFalse(continued.isFinal)
        assertTrue(continued.submitE(Command("finish")).noticesFor(pitcher).isEmpty())
        assertTrue(continued.copy(practice = true).noticesFor(pitcher).isEmpty())
    }

    @Test
    fun partialHistoryDoesNotPresentAConfirmedRemainingInningCount() {
        val game = seed(Rules(pitcherInningsLimit = 1)).submitE(Command("pitch", pitch = PitchAction.ball))
        val incomplete = game.copy(pitcherInningHistoryIncomplete = true)
        assertEquals(listOf("INNINGS_INCOMPLETE"), incomplete.noticesFor(game.pitcher.id))
        assertFalse("inningsRemaining" in incomplete.usageFor(game.pitcher.id))
        assertEquals(1, incomplete.pitcherInnings.getValue(game.pitcher.id).size)
        val coach = seed(Rules(GameMode.coachPitch, pitchLimit = 1, pitcherInningsLimit = 1))
        assertTrue(coach.submitE(Command("pitch", pitch = PitchAction.ball)).pitcherUsage().isEmpty())
    }
}
