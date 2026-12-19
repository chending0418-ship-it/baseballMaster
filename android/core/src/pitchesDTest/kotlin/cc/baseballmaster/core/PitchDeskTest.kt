package cc.baseballmaster.core

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PitchDeskTest {
    private val cases = Json.parseToJsonElement(File(System.getProperty("pitchesD.fixtures"), "cases.json").readText()).jsonArray

    @Test fun contractAndNativeReplayAgreeOnEverySample() {
        assertTrue(cases.isNotEmpty())
        var operations = 0
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val request = case.getValue("request").jsonObject
            val result = PitchReplay.evaluate(request)
            for ((key, expected) in case.getValue("expected").jsonObject) assertEquals("$name.$key", expected, result[key])

            // Compare the native Android engine on the same opening and *commands*, with independent evolution.
            val full = JsonObject(request + ("includeState" to JsonPrimitive(true)))
            val start = PitchReplay.evaluate(JsonObject(full + ("steps" to JsonArray(emptyList()))))
            var native = GameJson.decodeFromJsonElement<Game>(start.getValue("state"))
            val replay = PitchReplay.evaluate(full)
            for (event in replay.getValue("events").jsonArray.map { it.jsonObject }) {
                val command = GameJson.decodeFromJsonElement<Command>(event.getValue("input"))
                native = MatchEngine.apply(native, command, event.getValue("id").jsonPrimitive.content)
                operations++
            }
            val shared = GameJson.decodeFromJsonElement<Game>(replay.getValue("state"))
            assertEquals("$name pitching", native.pitching, shared.pitching)
            assertEquals("$name batting", native.batting, shared.batting)
            assertEquals("$name fielding", native.reportFielding, shared.reportFielding)
            assertEquals("$name runners", native.bases, shared.bases)
            assertEquals("$name events", native.entries, shared.entries)
            assertEquals("$name scores", native.awayRunsByInning to native.homeRunsByInning, shared.awayRunsByInning to shared.homeRunsByInning)
            assertEquals("$name situation", listOf(native.inning, native.isTop, native.outs, native.balls, native.strikes,
                native.isFinal, native.pendingDecision, native.batterIndex, native.totalPitches),
                listOf(shared.inning, shared.isTop, shared.outs, shared.balls, shared.strikes,
                    shared.isFinal, shared.pendingDecision, shared.batterIndex, shared.totalPitches))
        }
        println("BM_PITCH_NATIVE cases=${cases.size} operations=$operations")
    }

    @Test fun correctingReusesTheIdentityAndUndoRedoCanFork() {
        val loaded = PitchDesk.start(PitchLesson.loaded)
        val wild = loaded.record("fourthBallWP")
        val original = wild.steps.single()
        val ordinary = wild.record("ball", correct = true)
        assertEquals(listOf(original.copy(action = "ball")), ordinary.steps)
        assertEquals(1, ordinary.frame.pitches)
        assertEquals(2, ordinary.frame.awayRuns)
        assertEquals(0, ordinary.frame.wildPitches)
        assertTrue(ordinary.corrected)
        val restored = ordinary.undo()
        assertEquals(wild.steps, restored.steps)
        assertEquals(wild.frame, restored.frame)
        assertEquals(ordinary.frame, restored.redo().frame)
        val fork = restored.record("calledStrike")
        assertFalse(fork.canRedo)
        assertEquals(2, fork.frame.pitches)
        assertEquals(3, fork.frame.awayRuns)
        assertEquals(1, fork.frame.strikes)
        val passed = ordinary.record("fourthBallPB", correct = true)
        assertEquals(original.id, passed.steps.single().id)
        assertEquals(1, passed.frame.passedBalls)
        assertEquals(0, passed.frame.wildPitches)
        assertEquals(ordinary.frame, passed.undo().frame)
        assertEquals(loaded.frame, passed.undo().undo().undo().frame)
    }

    @Test fun cancelledAndRejectedCommandsNeverAdvanceTheCursor() {
        val loaded = PitchDesk.start(PitchLesson.loaded)
        val previews = listOf("ball", "fourthBallWP", "fourthBallPB").map { loaded.record(it).frame }
        assertEquals(listOf(1,2,2), previews.map { it.lastRuns })
        assertTrue(loaded.steps.isEmpty())
        assertFalse(loaded.canUndo)
        assertEquals(0, loaded.frame.pitches)
        assertThrows(IllegalArgumentException::class.java) { loaded.record("wrong") }
        assertThrows(IllegalArgumentException::class.java) { loaded.record("ball", correct = true) }
        assertEquals(0, loaded.frame.revision)
    }

    @Test fun timingRequiresOrderAndOnlyCountsEarlierRunners() {
        val timing = PitchDesk.start(PitchLesson.timing)
        assertThrows(IllegalArgumentException::class.java) { timing.record("timingTag") }
        assertThrows(IllegalArgumentException::class.java) { timing.record("timingTag", listOf(2)) }
        for ((count, before) in listOf(emptyList(),listOf(3),listOf(3,2)).withIndex()) {
            val play = timing.record("timingTag", before)
            assertEquals(2 + count, play.frame.awayRuns)
            assertEquals(5, play.frame.inning)
            assertFalse(play.frame.top)
            assertEquals(0, play.frame.outs)
            assertEquals(0, play.record("timingForce", correct = true).frame.lastRuns)
        }
        assertTrue(timing.steps.isEmpty())
    }

    @Test fun finalRejectsNewPitchUntilReopened() {
        val pending = PitchDesk.start(PitchLesson.walkoff).record("single")
        assertEquals("finish",pending.frame.pending)
        assertThrows(IllegalArgumentException::class.java) { pending.record("calledStrike") }
        val finished = pending.record("confirm")
        assertTrue(finished.frame.final)
        assertThrows(IllegalArgumentException::class.java) { finished.record("ball") }
        val resumed = finished.record("reopen").record("ball")
        assertFalse(resumed.frame.final)
        assertEquals(1, resumed.frame.balls)
        assertEquals(2, resumed.frame.pitches)
        assertEquals(3 to 4, resumed.frame.awayRuns to resumed.frame.homeRuns)
        assertEquals(finished.frame, resumed.undo().undo().frame)
    }

    @Test fun oneTapPitchesWorkAndFailedCorrectionsKeepTheirOriginal() {
        val initial = PitchDesk.start(PitchLesson.walkoff)
        for (key in listOf("ball","calledStrike","swingingStrike","foul","hitByPitch","single","double",
            "triple","homeRun","groundOut","flyOut")) {
            val pitched = initial.record(key)
            assertEquals(key, pitched.steps.single().action)
            assertEquals(initial.frame, pitched.undo().frame)
            assertThrows(IllegalArgumentException::class.java) { pitched.record("timingTag", correct = true) }
            assertEquals(key, pitched.steps.single().action)
        }
    }
}
