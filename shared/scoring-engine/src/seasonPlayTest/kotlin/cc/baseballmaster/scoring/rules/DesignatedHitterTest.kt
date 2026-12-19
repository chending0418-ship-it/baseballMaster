package cc.baseballmaster.scoring.rules

import kotlin.test.*

/** Identity and substitution assertions from Android StartingDhLineupTest. */
class DesignatedHitterTest {
    private val rules = Rules(designatedHitter = true)
    private fun team(name: String, size: Int) = Team(name, name,
        listOf(18, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 13).take(size)
            .map { Player("$name-$it", "同名球员", it.toString()) })
    private fun game(size: Int = 10): Game {
        val home = team("主队", size)
        return MatchFactory.create("dh", home, team("客队", size), rules, home.id)
    }
    private fun Team.number(n: Int) = players.single { it.number == n.toString() }.id
    private fun StartingDhLineup.command(home: Boolean) = Command("lineup", homeSide = home, order = order,
        positions = positions, designatedHitterID = dh)

    @Test
    fun tenStartersCanSwapWithoutABenchAndKeepAllOtherBattingSlots() {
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

    @Test
    fun battingOrderWrapsWithPitcherOutsideNineForEitherSide() {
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
            assertEquals(9, g.battingOrder.size)
        }
    }

    @Test
    fun benchReplacementsAndFieldersAreIndependentAndInvalidIdentitiesFailWithoutEdits() {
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
        assertFailsWith<IllegalArgumentException> { base.choosePitcher(g.away.number(7)) }
        assertFailsWith<IllegalArgumentException> { base.chooseDh(g.away.number(7)) }
        assertFailsWith<IllegalArgumentException> { base.moveDhTo(10) }
        assertFailsWith<IllegalArgumentException> { game(9) }
        val ordinary = MatchFactory.create("next", team("主", 9), team("客", 9), Rules())
        assertTrue(ordinary.pitcher.id in ordinary.homeOrder!!)
        assertNull(ordinary.homeDesignatedHitterID)
        val twoWay = MatchFactory.create("next", team("主", 9), team("客", 9), rules.copy(twoWayPlayer = true))
        assertEquals(twoWay.pitcher.id, twoWay.homeDesignatedHitterID)
        assertFailsWith<IllegalArgumentException> { StartingDhLineup.from(twoWay, true) }
    }

    @Test
    fun previousLineupUsesStableIdsAcrossSidesAndRejectsMissingPlayers() {
        val g = game(12)
        val selected = StartingDhLineup.from(g, true).choosePitcher(g.home.number(7)).moveDhTo(4)
        val previous = MatchEngine.apply(g, selected.command(true))
        val reversed = g.home.copy(players = g.home.players.reversed())
        val next = MatchFactory.create("next", g.away, reversed, rules)
        val reused = StartingDhLineup.from(next, false, previous)
        assertEquals(selected.order, reused.order)
        assertEquals(selected.positions, reused.positions)
        assertEquals(selected.dh, reused.dh)
        for (id in listOf(selected.pitcher, selected.dh, selected.positions.getValue(3))) {
            val short = next.copy(away = reversed.copy(players = reversed.players.filter { it.id != id }))
            assertFailsWith<IllegalArgumentException> { StartingDhLineup.from(short, false, previous) }
        }
    }

    @Test
    fun inGameReliefAndDhReplacementRetainPriorCreditAndInheritedRunner() {
        val before = game(12)
        val g = MatchEngine.apply(before, Command("play", outcome = Outcome.single))
        val originalPitcher = g.pitcher.id
        val runner = g.bases[0]!!
        val originalDh = g.awayDesignatedHitterID!!
        assertFailsWith<IllegalArgumentException> { StartingDhLineup.from(g, true) }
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
}
