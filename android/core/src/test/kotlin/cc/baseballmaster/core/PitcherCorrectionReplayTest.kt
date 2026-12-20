package cc.baseballmaster.core

import org.junit.Assert.*
import org.junit.Test

class PitcherCorrectionReplayTest {
    private fun seed(dh: Boolean): Game {
        fun team(id: String) = Team(id, id, (1..12).map { Player("$id-$it", "球员$it", it.toString()) })
        return MatchFactory.create("pitcher-replay", team("home"), team("away"), Rules(designatedHitter = dh))
    }

    private fun adjust(game: Game, pitcher: String = game.pitcher.id): Command {
        val current = game.pitcher.id
        val order = requireNotNull(game.homeOrder)
        val positions = requireNotNull(game.homePositions)
        return Command("lineup", homeSide = true, designatedHitterID = game.homeDesignatedHitterID,
            order = order.map { if (it == current) pitcher else it },
            positions = positions + mapOf(1 to pitcher, 2 to positions.getValue(3), 3 to positions.getValue(2)),
            lineupReplacements = if (current in order && current != pitcher) mapOf(current to pitcher) else emptyMap())
    }

    private fun corrected(dh: Boolean): Game {
        var game = MatchEngine.apply(seed(dh), Command("pitch", pitch = PitchAction.ball))
        assertEquals(!dh, game.pitcher.id in game.homeOrder!!)
        game = MatchEngine.apply(game, adjust(game))
        game = MatchEngine.apply(game, Command("pitch", pitch = PitchAction.calledStrike))
        val draft = History.insert(game, History.draft(game), 1, Command("pitcher", playerID = "home-12"))
        return History.commit(game, draft.copy(reason = "补记换投"))
    }

    private fun replay(game: Game): Game {
        val result = History.run(game, game.journal, game.cursor, strict = true)
        assertTrue(result.conflict, result.canSave)
        return result.game!!
    }

    @Test fun correctedLineupPersistsAcrossReplayUndoRedoAndRevertWithOrWithoutDh() {
        for (dh in listOf(true, false)) {
            val game = corrected(dh)
            val op = game.journal.single { it.command.kind == "lineup" }
            assertEquals("home-12", op.command.positions!![1])
            assertEquals("home-12", op.context!!.homePositions[1])
            assertEquals("home-3", op.command.positions[2])
            assertEquals(!dh, "home-12" in op.command.order!!)
            val restored = GameJson.decodeFromString<Game>(GameJson.encodeToString(game))
            val next = MatchEngine.apply(restored, Command("pitch", pitch = PitchAction.ball))
            val undone = MatchEngine.undo(next)
            for (checked in listOf(game, replay(restored), undone)) {
                assertEquals("home-12", checked.pitcher.id)
                assertEquals(1, checked.pitching.getValue("home-1").pitches)
                assertEquals(1, checked.pitching.getValue("home-12").pitches)
                assertEquals(1, checked.pitching.getValue("home-12").strikes)
                assertEquals(game.homeOrder, checked.homeOrder)
                assertEquals(game.homePositions, checked.homePositions)
            }
            assertEquals(next.pitching, MatchEngine.redo(undone).pitching)
            val reverted = History.commit(restored, History.revertingDraft(restored))
            assertEquals("home-1", replay(reverted).pitcher.id)
            assertEquals(2, reverted.pitching.getValue("home-1").pitches)
        }
    }

    @Test fun explicitReturnAndSubsequentFieldChangeKeepTheReturningPitcher() {
        for (dh in listOf(true, false)) {
            val game = corrected(dh)
            val returned = MatchEngine.apply(game, adjust(game, "home-1"))
            val changed = MatchEngine.apply(returned, adjust(returned))
            val next = MatchEngine.apply(changed, Command("pitch", pitch = PitchAction.ball))
            val checked = replay(next)
            assertEquals("home-1", checked.pitcher.id)
            assertEquals(2, checked.pitching.getValue("home-1").pitches)
            assertEquals(1, checked.pitching.getValue("home-12").pitches)
            assertEquals(next.homeDesignatedHitterID, checked.homeDesignatedHitterID)
            assertEquals(next.homePositions, checked.homePositions)
            assertEquals(next.homeOrder, checked.homeOrder)
        }
    }

    @Test fun legacyNativeRecordNeedsAnUnchangedAuditedOperation() {
        for (dh in listOf(true, false)) {
            val game = corrected(dh)
            val revision = game.historyRevisions.single()
            val old = revision.previousRecords.single { it.command.kind == "lineup" }
            val legacy = game.copy(journal = game.journal.map {
                if (it.id == old.id) it.copy(command = old.command) else it
            })
            val bytes = GameJson.encodeToString(legacy)
            val checked = replay(legacy)
            assertEquals(game.pitching, checked.pitching)
            assertEquals(game.homeOrder, checked.homeOrder)
            assertEquals(game.homePositions, checked.homePositions)
            assertEquals(game.pitching, replay(checked).pitching)
            assertEquals(bytes, GameJson.encodeToString(legacy))
            // With a DH, the same command is a legal explicit return. A changed
            // timestamp must prevent an older revision from overriding it.
            if (dh) {
                val changed = legacy.copy(journal = legacy.journal.map {
                    if (it.id == old.id) it.copy(command = old.command.copy(at = old.command.at + 1)) else it
                })
                assertEquals("home-1", replay(changed).pitcher.id)
            }
        }
    }
}
