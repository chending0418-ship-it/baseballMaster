package cc.baseballmaster.core

import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class StartingDhLineupTest {
    private val rules = Rules(designatedHitter = true)
    private fun uuid() = UUID.randomUUID().toString()
    private fun team(name: String, size: Int) = Team(uuid(), name,
        listOf(18, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 13).take(size)
            .map { Player(uuid(), "同名球员", it.toString()) })
    private fun game(size: Int = 10, scheduled: Boolean = false): Game {
        val home = team("主队", size)
        return MatchFactory.create(uuid(), home, team("客队", size), rules, home.id,
            if (scheduled) System.currentTimeMillis() + 30000 else null)
    }
    private fun Team.number(n: Int) = players.single { it.number == n.toString() }.id
    private fun StartingDhLineup.command(home: Boolean) = Command("lineup", homeSide = home, order = order,
        positions = positions, designatedHitterID = dh)

    @Test fun tenStartersCanSwapWithoutABenchAndKeepAllOtherBattingSlots() {
        for (home in listOf(true, false)) {
            val match = game()
            val team = if (home) match.home else match.away
            val original = StartingDhLineup.from(match, home)
            val before = original.chooseDh(team.number(7)).moveDhTo(4)
            assertEquals(team.number(18), before.pitcher)
            assertEquals(team.number(7), before.order[3])
            assertEquals(original.dh, before.positions[7])
            val after = before.choosePitcher(before.dh)
            assertEquals(team.number(7), after.pitcher)
            assertEquals(team.number(18), after.dh)
            assertEquals(after.dh, after.order[3])
            assertEquals(before.order - before.dh, after.order - after.dh)
            assertEquals(before.positions - 1, after.positions - 1)
            assertEquals(10, (after.order + after.positions.values).distinct().size)
            val submitted = MatchEngine.apply(match, after.command(home))
            assertEquals(after.pitcher, if (home) submitted.homePitcherID else submitted.awayPitcherID)
            val loaded = GameJson.decodeFromString<Game>(GameJson.encodeToString(submitted))
            val saved = StartingDhLineup.from(loaded, home)
            assertEquals(after.order, saved.order)
            assertEquals(after.positions, saved.positions)
            assertEquals(after.dh, saved.dh)
            val other = StartingDhLineup.from(match, !home)
            assertEquals(other.order, StartingDhLineup.from(loaded, !home).order)
            assertEquals(before.order, after.chooseDh(after.pitcher).order)
        }
    }

    @Test fun battingOrderWrapsAndLiveShowsPitcherOutsideNineForEitherSide() {
        for (home in listOf(true, false)) for (slot in listOf(1, 4, 9)) {
            val match = game()
            val lineup = StartingDhLineup.from(match, home).moveDhTo(slot)
            var g = MatchEngine.apply(match, lineup.command(home))
            if (home) g = MatchEngine.apply(g, Command("endHalf"))
            repeat(9) { index ->
                assertEquals(lineup.order[index], g.batter.id)
                assertNotEquals(lineup.pitcher, g.batter.id)
                g = MatchEngine.apply(g, Command("play", outcome = Outcome.homeRun))
            }
            assertEquals(lineup.order.first(), g.batter.id)
            assertNull(g.batting[lineup.pitcher])
            assertEquals(1, g.batting.getValue(lineup.dh).plateAppearances)
            val side = LiveProjection.create(g).getValue(if (home) "home" else "away").jsonObject
            val rows = side.getValue("lineup").jsonArray.map { it.jsonObject }
            assertEquals(10, rows.size)
            assertEquals(slot, rows.single { it["position"]?.jsonPrimitive?.content == "DH" }.getValue("order").jsonPrimitive.int)
            assertNull(rows.single { it["position"]?.jsonPrimitive?.content == "投手" }["order"])
            assertEquals(lineup.pitcher, side.getValue("pitcherID").jsonPrimitive.content)
        }
    }

    @Test fun benchReplacementsAndFieldersAreIndependentAndInvalidIdentitiesFailWithoutEdits() {
        val g = game(12)
        val base = StartingDhLineup.from(g, true).moveDhTo(4)
        val pitcher = base.choosePitcher(g.home.number(12))
        assertEquals(base.order, pitcher.order)
        assertEquals(base.dh, pitcher.dh)
        val dh = base.chooseDh(g.home.number(12))
        assertEquals(base.positions, dh.positions)
        assertEquals(g.home.number(12), dh.order[3])
        val fielder = base.choosePitcher(g.home.number(6))
        assertEquals(base.pitcher, fielder.positions[6])
        assertEquals(base.pitcher, fielder.order[base.order.indexOf(g.home.number(6))])
        assertEquals(base.dh, fielder.dh)
        assertThrows(IllegalArgumentException::class.java) { base.choosePitcher(g.away.number(7)) }
        assertThrows(IllegalArgumentException::class.java) { base.chooseDh(g.away.number(7)) }
        assertThrows(IllegalArgumentException::class.java) { base.moveDhTo(10) }
        assertThrows(IllegalArgumentException::class.java) { game(9) }
        val ordinary = MatchFactory.create(uuid(), team("主", 9), team("客", 9), Rules())
        assertTrue(ordinary.pitcher.id in ordinary.homeOrder!!)
        assertNull(ordinary.homeDesignatedHitterID)
        val twoWay = MatchFactory.create(uuid(), team("主", 9), team("客", 9), rules.copy(twoWayPlayer = true))
        assertEquals(twoWay.pitcher.id, twoWay.homeDesignatedHitterID)
        assertThrows(IllegalArgumentException::class.java) { StartingDhLineup.from(twoWay, true) }
    }

    @Test fun previousLineupUsesStableIdsAcrossSidesAndRejectsMissingPlayers() {
        val g = game(12)
        val selected = StartingDhLineup.from(g, true).choosePitcher(g.home.number(7)).moveDhTo(4)
        val previous = MatchEngine.apply(g, selected.command(true))
        val reversed = g.home.copy(players = g.home.players.reversed())
        val next = MatchFactory.create(uuid(), g.away, reversed, rules)
        val reused = StartingDhLineup.from(next, false, previous)
        assertEquals(selected.order, reused.order)
        assertEquals(selected.positions, reused.positions)
        assertEquals(selected.dh, reused.dh)
        for (id in listOf(selected.pitcher, selected.dh, selected.positions.getValue(3))) {
            val short = next.copy(away = reversed.copy(players = reversed.players.filter { it.id != id }))
            assertThrows(IllegalArgumentException::class.java) { StartingDhLineup.from(short, false, previous) }
        }
    }

    @Test fun inGameReliefAndDhReplacementRetainPriorCreditAndInheritedRunner() {
        val before = game(12)
        val g = MatchEngine.apply(before, Command("play", outcome = Outcome.single))
        val originalPitcher = g.pitcher.id
        val runner = g.bases[0]!!
        val originalDh = g.awayDesignatedHitterID!!
        assertThrows(IllegalArgumentException::class.java) { StartingDhLineup.from(g, true) }
        val relieved = MatchEngine.apply(g, Command("pitcher", playerID = g.home.number(12)))
        assertEquals(g.homeOrder, relieved.homeOrder)
        assertEquals(g.homeDesignatedHitterID, relieved.homeDesignatedHitterID)
        assertEquals(originalPitcher, relieved.runnerPitcherIDs[runner])
        val replacement = g.away.number(12)
        val changed = MatchEngine.apply(relieved, Command("lineup", homeSide = false,
            order = g.awayOrder!!.map { if (it == originalDh) replacement else it }, positions = g.awayPositions,
            designatedHitterID = replacement, lineupReplacements = mapOf(originalDh to replacement)))
        assertEquals(g.awayPitcherID, changed.awayPitcherID)
        assertEquals(replacement, changed.bases[0])
        assertEquals(originalPitcher, changed.runnerPitcherIDs[replacement])
        assertEquals(1, changed.batting[originalDh]?.hits)
        val completed = MatchEngine.apply(changed, Command("play", outcome = Outcome.homeRun))
        assertEquals(1, completed.pitching[originalPitcher]?.runs)
        assertEquals(1, completed.pitching[g.home.number(12)]?.runs)
    }

    @Test fun scheduledRoleSwapAndReorderSurviveProposalThenCheckpoint() {
        val scheduled = game(scheduled = true)
        val frame = ScheduleField.opening(scheduled)
        val source = frame.editingView(scheduled.id).copy(createdAt = scheduled.createdAt)
        val original = StartingDhLineup.from(source, false)
        val swapped = original.choosePitcher(original.dh).moveDhTo(4)
        val proposal = frame.proposal(source.id, swapped.command(false), 2)
        val result = frame.applyProposal(source, proposal)
        assertEquals(swapped.order, result.awayOrder)
        assertEquals(swapped.pitcher, result.awayPitcherID)
        assertEquals(swapped.dh, result.awayDesignatedHitterID)
        assertTrue(result.exitedPlayers.isEmpty())
        val next = frame.withGame(result, proposal.getValue("lineup").jsonObject)
        val editor = next.editingView(source.id)
        assertEquals(swapped.positions, editor.awayPositions)
        assertEquals(swapped.dh, editor.awayDesignatedHitterID)
        val stored = ScheduleCheckpoint.document(result, null, next).getValue("payload").jsonObject
        val notice = TeamScheduleNotice(result.home.id, result.id, System.currentTimeMillis(),
            result.away.name, result.home.name, "球场", false, 1)
        val restored = ScheduleCheckpoint.receive(stored, notice, next)
        assertEquals(swapped.order, restored.awayOrder)
        assertEquals(swapped.dh, restored.awayDesignatedHitterID)
        assertEquals(swapped.pitcher, restored.awayPitcherID)
    }
}
