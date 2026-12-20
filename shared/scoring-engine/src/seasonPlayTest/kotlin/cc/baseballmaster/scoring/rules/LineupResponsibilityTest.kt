package cc.baseballmaster.scoring.rules

import kotlinx.serialization.json.*
import kotlin.test.*

internal fun responsibilityStart(rules: Rules = Rules()): Game {
    fun team(id: String) = Team(id, id, (1..12).map { Player("$id-$it", "同名球员", "$it") })
    return MatchFactory.create("roster", team("home"), team("away"), rules, "home",
        createdAt = GAME_START).copy(updatedAt = GAME_START)
}

internal fun Game.submitE(command: Command) = MatchEngine.apply(this, command)

internal fun Game.hitE(vararg outcomes: Outcome): Game = outcomes.fold(this) { game, outcome ->
    game.submitE(Command("play", outcome = outcome))
}

class LineupResponsibilityTest {
    private fun Game.replace(home: Boolean, old: String, new: String) = Command(
        "lineup", homeSide = home,
        order = (if (home) homeOrder else awayOrder)!!.map { if (it == old) new else it },
        positions = (if (home) homePositions else awayPositions)!!.mapValues { if (it.value == old) new else it.value },
        lineupReplacements = mapOf(old to new),
    )

    @Test
    fun pregameEditDoesNotCreateAnExitAndLiveReorderKeepsTheCurrentBatter() {
        val game = responsibilityStart()
        val before = game.submitE(game.replace(false, "away-1", "away-10").copy(lineupReplacements = null))
        assertEquals("away-10", before.batter.id)
        assertEquals(0, before.totalPitches)
        assertTrue(before.exitedPlayers.isEmpty())
        val live = before.submitE(Command("clock", text = "start"))
        val order = live.awayOrder!!.toMutableList().apply { add(1, removeAt(0)) }
        val moved = live.submitE(Command("lineup", homeSide = false, order = order, positions = live.awayPositions))
        assertEquals(before.batter.id, moved.batter.id)
        assertEquals(1, moved.awayBatterIndex)
        val original = GameJson.encodeToString(moved)
        assertFailsWith<IllegalArgumentException> {
            moved.submitE(moved.replace(false, "away-10", "away-11").copy(lineupReplacements = null))
        }
        assertEquals(original, GameJson.encodeToString(moved))
    }

    @Test
    fun twoStrikeReplacementCarriesOnlyStrikeoutResponsibility() {
        val two = (1..2).fold(responsibilityStart()) { game, _ ->
            game.submitE(Command("pitch", pitch = PitchAction.calledStrike))
        }
        for (change in listOf(Command("batter", playerID = "away-10"), two.replace(false, "away-1", "away-10"))) {
            val next = two.submitE(change)
            val owners = next.responsibilityFacts().getValue("owners").jsonObject
            assertEquals("away-10", owners.getValue("batterID").jsonPrimitive.content)
            assertEquals("away-1", owners.getValue("strikeoutResponsibleBatterID").jsonPrimitive.content)
            val strikeout = next.submitE(Command("pitch", pitch = PitchAction.swingingStrike))
            assertEquals(1, strikeout.batting.getValue("away-1").strikeouts)
            assertEquals(0, strikeout.batting["away-10"]?.strikeouts ?: 0)
            assertNull(strikeout.strikeoutResponsibleBatterID)
            val hit = next.hitE(Outcome.single)
            assertEquals(1, hit.batting.getValue("away-10").hits)
            assertNull(hit.strikeoutResponsibleBatterID)
            assertEquals(next.situation(), MatchEngine.redo(MatchEngine.undo(next)).situation())
        }
    }

    @Test
    fun reentryAndReliefPreserveTheRunnerAndWalkOwners() {
        val first = responsibilityStart().hitE(Outcome.single)
        val pinch = first.submitE(Command("pinchRunner", playerID = "away-10", position = 1))
        assertEquals("away-10", pinch.bases[0])
        assertTrue("away-1" in pinch.exitedPlayers)
        val back = pinch.submitE(Command("pinchRunner", playerID = "away-1", position = 1))
        assertEquals("away-1", back.bases[0])
        val count = (1..3).fold(back) { game, _ -> game.submitE(Command("pitch", pitch = PitchAction.ball)) }
        val relief = count.submitE(count.replace(true, "home-1", "home-10"))
        val owners = relief.responsibilityFacts().getValue("owners").jsonObject
        assertEquals("home-10", owners.getValue("pitcherID").jsonPrimitive.content)
        assertEquals("home-1", owners.getValue("walkResponsiblePitcherID").jsonPrimitive.content)
        val charges = owners.getValue("runnerPitcherIDs").jsonObject
        assertEquals(setOf("away-1"), charges.keys)
        assertEquals("home-1", charges.getValue("away-1").jsonPrimitive.content)
        val scored = relief.submitE(Command("pitch", pitch = PitchAction.ball)).hitE(Outcome.homeRun)
        assertEquals(2, scored.pitching.getValue("home-1").runs)
        assertEquals(1, scored.pitching.getValue("home-10").runs)
        assertEquals(1, scored.pitching.getValue("home-1").walks)
    }

    @Test
    fun twoWayPlayerCanGiveUpOnlyPitchingOrBothRoles() {
        val initial = responsibilityStart(Rules(designatedHitter = true, twoWayPlayer = true))
        val live = (1..3).fold(initial) { game, _ -> game.submitE(Command("pitch", pitch = PitchAction.ball)) }
        val old = live.pitcher.id
        val incoming = "home-10"
        val both = live.replace(true, old, incoming).copy(designatedHitterID = incoming)
        val pitcherOnly = Command("lineup", homeSide = true, positions = both.positions,
            order = live.homeOrder, designatedHitterID = old)
        for (change in listOf(both, pitcherOnly)) {
            val next = live.submitE(change)
            val expectedDh = if (change == both) incoming else old
            assertEquals(incoming, next.pitcher.id)
            assertEquals(expectedDh, next.homeDesignatedHitterID)
            assertTrue(expectedDh in next.homeOrder!!)
            assertEquals(change == both, old in next.exitedPlayers)
            assertEquals(live.pitching, next.pitching)
            assertEquals(3, next.balls)
            assertEquals(old, next.walkResponsiblePitcherID)
            Participation.validate(next.rules, next.homeOrder!!, next.homePositions!!, next.homeDesignatedHitterID)
        }
    }

    @Test
    fun slowPitchRotatesAnExtraHitterIntoDefenseWithoutChangingTwelveBattingSlots() {
        val initial = responsibilityStart(Rules(mode = GameMode.slowPitch))
        val order = initial.home.players.map { it.id }
        val live = initial.submitE(Command("lineup", homeSide = true, order = order,
            positions = initial.homePositions)).submitE(Command("pitch", pitch = PitchAction.ball))
        for (position in listOf(1, 2, 8)) {
            val old = live.homePositions!!.getValue(position)
            val positions = live.homePositions!! + (position to "home-11")
            val lineup = Command("lineup", homeSide = true, order = order, positions = positions)
            val rotated = live.submitE(lineup)
            assertEquals(order, rotated.homeOrder)
            assertEquals(10, rotated.homePositions!!.values.distinct().size)
            assertTrue(old !in rotated.exitedPlayers)
            assertTrue(old in rotated.homeOrder!!)
            assertEquals(live.totalPitches, rotated.totalPitches)
            assertEquals(live.batter.id, rotated.batter.id)
            assertFailsWith<IllegalArgumentException> {
                live.submitE(lineup.copy(positions = positions - position))
            }
        }
    }
}
