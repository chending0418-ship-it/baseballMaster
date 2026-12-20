package cc.baseballmaster.core

import java.time.DateTimeException
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

/** The standalone KMP replay deliberately has no clock, timezone or platform snapshots. */
class LiveAndroidOperationsTest {
    private fun game(rules: Rules = Rules()): Game {
        fun team(id: String) = Team(id, id, (1..9).map { Player("$id-$it", "球员$it", "$it") })
        return MatchFactory.create("game", team("home"), team("away"), rules)
    }

    @Test fun deviceClockAndCalendarSurviveScoringAndReplay() {
        val initial = game()
        val now = System.currentTimeMillis()
        val date = now - 86_400_000L
        val scheduled = MatchEngine.apply(initial, Command("schedule", dateMillis = now, timeZoneID = "Asia/Shanghai"))
        assertFalse(initial.isScheduled)
        assertTrue(scheduled.isScheduled)
        assertEquals(now, scheduled.scheduledAt)
        assertTrue(scheduled.updatedAt in now..System.currentTimeMillis())
        val first = scheduled.journal.single()
        assertEquals(first.id, UUID.fromString(first.id).toString())
        assertEquals(scheduled.updatedAt, first.command.at)
        val live = MatchEngine.apply(scheduled, Command("activate"))
        val pitch = MatchEngine.apply(live, Command("pitch", pitch = PitchAction.ball, at = now + 1), "pitch-id")
        val corrected = MatchEngine.apply(pitch, Command("date", dateMillis = date, timeZoneID = "Asia/Shanghai", text = "修正赛期"))
        assertEquals("DATE", corrected.entries.last().notation)
        assertEquals(date, corrected.playedAt)
        assertEquals(1, corrected.dateRevisions.size)
        val undo = MatchEngine.undo(corrected)
        assertEquals(0, undo.totalPitches)
        val redo = MatchEngine.redo(undo)
        assertEquals(corrected.situation(), redo.situation())
        assertEquals(corrected.dateRevisions, redo.dateRevisions)
        assertEquals("pitch-id", redo.journal[2].id)
        assertEquals(now + 1, redo.journal[2].command.at)
    }

    @Test fun invalidCalendarDoesNotChangeTheOriginal() {
        val original = game()
        val start = GameJson.encodeToString(original)
        assertThrows(DateTimeException::class.java) {
            MatchEngine.apply(original, Command("schedule", dateMillis = 1000L, timeZoneID = "invalid/zone"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MatchEngine.apply(original, Command("date", dateMillis = Long.MAX_VALUE, timeZoneID = "UTC", text = "未来"))
        }
        assertEquals(start, GameJson.encodeToString(original))
    }

    @Test fun existingScheduleSnapshotChecksTheExactPrePlaySituation() {
        val original = game()
        val start = GameJson.encodeToString(original)
        val action = Command("scheduleSnapshot", text = "赛程交接",
            scheduleSnapshot = ScheduleSnapshot(start, start, JsonObject(emptyMap())))
        val restored = MatchEngine.apply(original, action)
        assertEquals("scheduleSnapshot", restored.entries.single().kind)
        assertEquals(original.situation(), restored.situation())
        val pitched = MatchEngine.apply(original, Command("pitch", pitch = PitchAction.calledStrike))
        assertThrows(IllegalArgumentException::class.java) { MatchEngine.apply(pitched, action) }
        assertEquals(1, pitched.strikes)
        assertEquals(1, pitched.cursor)
    }

    @Test fun coachBallPreservesLegacyManualCountsOnSaveUndoAndReplay() {
        for (count in 1..3) {
            val initial = game(Rules(GameMode.coachPitch))
            val original = MatchEngine.apply(initial,
                Command("situation", situation = initial.situation().copy(balls = count)))
            val payload = GameJson.encodeToString(original)
            val reopened = GameJson.decodeFromString<Game>(payload)
            assertEquals(count, reopened.balls)
            val next = MatchEngine.apply(reopened, Command("pitch", pitch = PitchAction.ball))
            assertEquals(count, next.balls)
            assertEquals(1, next.totalPitches)
            assertEquals(1, next.appearancePitches)
            assertEquals(original.batter.id, next.batter.id)
            assertEquals(original.bases, next.bases)
            assertEquals(payload, GameJson.encodeToString(reopened))
            assertEquals(original.entries, next.entries.dropLast(1))
            assertEquals(original.journal, next.journal.dropLast(1))
            val undo = MatchEngine.undo(next)
            assertEquals(count, undo.balls)
            assertEquals(0, undo.totalPitches)
            val replay = MatchEngine.redo(undo)
            assertEquals(count, replay.balls)
            assertEquals(1, replay.totalPitches)
            assertEquals(next.situation(), replay.situation())
            assertEquals(next.entries, replay.entries)
            assertEquals(next.journal, replay.journal)
        }
    }
}
