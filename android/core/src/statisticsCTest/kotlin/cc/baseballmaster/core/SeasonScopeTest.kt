package cc.baseballmaster.core

import java.io.File
import java.time.Instant
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SeasonScopeTest {
    private val seven = Player("B7","林澈","7")
    private val side = Team("B","海鹰",listOf(seven),isOpponent = true)
    private val other = Team("A","北岸",listOf(Player("A7","林澈","7")))
    private val stamp = Instant.parse("2026-12-31T17:00:00Z").toEpochMilli()
    private val game = Game("g1", other, side, Rules(), isFinal = true, revision = 1,
        playedAt = stamp, playedTimeZoneID = "Asia/Shanghai", awayRuns = 2, homeRuns = 1,
        batting = mutableMapOf("B7" to BattingLine(atBats = 2,hits = 1)),
        pitching = mutableMapOf("B7" to PitchingLine(outsRecorded = 5, earnedRuns = 1)),
        entries = listOf(PitchEntry("e1", text = "安打", kind = "play", batterID = "B7",
            outcome = Outcome.single, observation = Observation("line","point",x = .2, y = .5))))
    private val book = SeasonBook(listOf(SeasonCup("cup","跨年杯", setOf("g1","g2"))))
    private val team = SeasonQuery("B", "cup")

    @Test fun teamScreenClearsOnlyInvalidCupPairsAndNeverChangesExplicitLookups() {
        val third = Team("C", "青松", emptyList(), isOpponent = true)
        val next = game.copy(id = "g3", home = third, batting = mutableMapOf(), pitching = mutableMapOf(), entries = emptyList())
        val facts = SeasonFacts.read(listOf(side, other, third), listOf(game, next))
        val another = SeasonCup("other", "冬季杯", setOf("g3"))
        val groups = book.save(another)
        val (first, choices) = facts.teamOverview(groups, team.copy(selected = emptySet()))
        assertEquals(listOf("cup", "other"), choices.map { it.id })
        assertEquals("cup", first.query.cup)
        assertTrue(first.ids.isEmpty())
        val stale = SeasonQuery(team = "C", cup = "cup", selected = setOf("g1"))
        val (switched, available) = facts.teamOverview(groups, stale)
        assertEquals(listOf("other"), available.map { it.id })
        assertEquals(listOf("g3"), switched.ids)
        assertNull(switched.query.cup)
        assertNull(switched.query.selected)
        assertTrue(facts.overview(groups, stale).ids.isEmpty())
        assertTrue(facts.teamOverview(groups.delete("other"), stale).second.isEmpty())
        val changed = groups.save(another.copy(members = setOf("g1", "g3")), confirmed = true)
        assertEquals("B", facts.participants(changed, changed.cups.last(), "absent").suggestedTeam)
        assertNull(facts.teamOverview(changed, team).first.query.cup)
    }

    @Test fun separatedSourcesPracticeUnfinishedHiddenWritersAndEmptyRosters() {
        val pristine = GameJson.encodeToString(game)
        val noGames = Team("E", "海鹰", emptyList())
        val facts = SeasonFacts.read(listOf(noGames), listOf(game, game.copy(id = "practice", practice = true),
            game.copy(id = "writer"), game.copy(id = "g2", isFinal = false),
            game.copy(id = "published", publishedScheduleTeamID = "B")), writerGameIDs = setOf("writer"))
        val view = facts.overview(book, SeasonQuery("B"))
        assertEquals(setOf("g1","g2"), view.selected.toSet())
        assertEquals(listOf("g1"), view.ids)
        assertEquals(2, view.raw.seasonInt("runs"))
        assertEquals(1, facts.query(book, SeasonQuery("A")).raw.seasonInt("losses"))
        assertTrue(facts.query(book, SeasonQuery("E")).ids.isEmpty())
        assertEquals(1, view.missing)
        assertTrue(view.players.single().seasonRows("lines").isEmpty())
        assertTrue(view.players.single().seasonRows("points").isEmpty())
        val detail = facts.detail(view, book, "B7")
        assertEquals("1.2", detail.players.single().seasonText("innings"))
        assertEquals("g1", detail.players.single().seasonRows("points").single().seasonText("source"))
        assertEquals(1, detail.players.single().seasonRows("lines").size)
        assertEquals(pristine, GameJson.encodeToString(game))
    }

    @Test fun scheduledMovesToPlayedDateAndCorrectionRecomputesScoreAndLocations() {
        val scheduled = game.copy(isScheduled = true, isFinal = false, scheduledAt = stamp - 86_400_000L, playedAt = null)
        val preview = SeasonFacts.read(emptyList(), listOf(scheduled)).query(book, team)
        assertEquals(listOf("g1"), preview.selected)
        assertEquals("2026-12-31", preview.matches.single().seasonText("date"))
        assertTrue(preview.ids.isEmpty())
        val complete = SeasonFacts.read(emptyList(), listOf(game))
        val january = team.copy(from = "2027-01-01", to = "2027-01-01")
        assertEquals(1, complete.query(book, january).ids.size)
        assertTrue(complete.query(book, january.copy(to = "2027-01-01", selected = emptySet())).ids.isEmpty())
        assertTrue(complete.query(book, january.copy(mode = "coachPitch")).ids.isEmpty())
        val amended = game.copy(awayRuns = 0, revision = 2, entries = emptyList(), batting = mutableMapOf())
        val result = SeasonFacts.read(emptyList(), listOf(amended)).query(book, january)
        assertEquals(1, result.raw.seasonInt("losses"))
        assertTrue(result.players.single().seasonRows("points").isEmpty())
        assertNull(result.players.single().seasonText("average"))
        assertEquals(1, complete.query(book, january).raw.seasonInt("wins"))
        val missing = SeasonFacts.read(emptyList(), listOf(game.copy(playedTimeZoneID = "Unknown/Site")))
        assertEquals(1, missing.query(book, team).ids.size)
        assertEquals(0, missing.query(book, january).ids.size)
    }

    @Test fun membershipIsExclusiveReversibleAndCannotChangeGameRecords() {
        val proposal = SeasonCup("cup2","新一届",setOf("g2","g3"))
        assertThrows(IllegalArgumentException::class.java) { book.save(proposal) }
        assertEquals(setOf("g1","g2"), book.cups.single().members)
        val moved = book.save(proposal, confirmed = true)
        assertEquals(setOf("g1"), moved.cups.first().members)
        val edited = moved.save(proposal.copy(name = "更名", members = setOf("g3")))
        assertEquals("更名", edited.cups.last().name)
        val removed = edited.delete("cup").delete("cup2")
        val facts = SeasonFacts.read(emptyList(), listOf(game, game.copy(id = "g2")))
        assertEquals(2, facts.query(removed, SeasonQuery("B")).ids.size)
        assertEquals(1, facts.query(moved, team).ids.size)
        assertEquals(1, facts.query(moved, team.forCup("cup2")).ids.size)
        assertTrue(removed.cups.isEmpty())
        assertEquals(moved, Json.decodeFromString<SeasonBook>(Json.encodeToString(moved)))
    }

    @Test fun clearedSelectionFilteredOutAndScheduledOnlyRemainDistinct() {
        val upcoming = game.copy(id = "g2", isScheduled = true, isFinal = false, scheduledAt = stamp)
        val facts = SeasonFacts.read(emptyList(), listOf(game, upcoming, game.copy(id = "outside")))
        val cleared = facts.overview(book, team.copy(selected = emptySet()))
        assertEquals(2, cleared.matches.size)
        assertTrue(cleared.selected.isEmpty())
        assertTrue(cleared.ids.isEmpty())
        val restored = facts.overview(book, cleared.query.copy(selected = null))
        assertEquals(listOf("g1","g2"), restored.selected)
        assertEquals(listOf("g1"), restored.ids)
        val upcomingOnly = facts.overview(book, team.copy(selected = setOf("g2")))
        assertEquals(listOf("g2"), upcomingOnly.selected)
        assertTrue(upcomingOnly.ids.isEmpty())
        val hidden = facts.overview(book, upcomingOnly.query.copy(mode = "coachPitch"))
        assertTrue(hidden.matches.isEmpty())
        assertEquals(listOf("g2"), facts.overview(book, hidden.query.copy(mode = null)).selected)
        assertEquals(team, hidden.query.copy(from = "2027-01-02").forCup("cup"))
    }

    @Test fun aliasesAreExplicitAndCanBeRemovedWithoutLosingHistoricalPlayer() {
        val twin = seven.copy(id = "old7")
        val old = game.copy(id = "g2", away = side.copy(id = "oldB", players = listOf(twin)),
            batting = mutableMapOf("old7" to BattingLine(atBats = 3, hits = 1)),
            entries = game.entries.map { it.copy(batterID = "old7") })
        val source = SeasonFacts.read(emptyList(), listOf(game, old))
        val merged = book.copy(teamLinks = mapOf("oldB" to "B"))
        assertEquals(1, source.query(book, team).ids.size)
        assertEquals(2, source.query(merged, team).players.size)
        val linked = merged.copy(playerLinks = listOf(SeasonLink("B","old7","B7")))
        val view = source.query(linked, team)
        assertEquals(".400", view.players.single().seasonText("average"))
        val games = source.selectedGames(view, linked, view.players.single())
        assertEquals(2, PlayerContactProjection.calculate("B7", games).contacts.size)
        assertEquals(1, source.query(book, team).ids.size)
        val bad = book.copy(teamLinks = mapOf("A" to "B"))
        assertThrows(IllegalArgumentException::class.java) { source.query(bad, team) }
    }

    @Test fun sameScopeDrivesPerPlayerDetailsAndLegacyRates() {
        fun sample(name: String) = Json.parseToJsonElement(File(System.getProperty("statisticsC.fixtures"),name).readText()).jsonObject
        val input = sample("season.json")
        fun run(q: SeasonQuery) = SeasonResult.evaluate(JsonObject(input + ("query" to Json.encodeToJsonElement(q))))
        val all = run(team)
        val overview = run(team.copy(summaryOnly = true))
        val player = run(team.copy(detailPlayer = "B7"))
        assertEquals(all.ids, player.ids)
        assertEquals(all.ids, overview.ids)
        assertEquals(all.totals, overview.totals)
        assertEquals(".250", overview.totals.seasonText("average"))
        assertEquals("12.0", overview.totals.seasonText("innings"))
        assertEquals(".962", overview.totals.seasonText("fieldingPercentage"))
        assertTrue(overview.players.all { it.seasonRows("lines").isEmpty() })
        assertEquals(5, player.players.single { it.seasonText("id") == "B7" }.seasonRows("points").size)
        assertTrue(player.players.filter { it.seasonText("id") != "B7" }.all { it.seasonRows("lines").isEmpty() })
        val legacy = sample("legacy.json")
        val previous = SeasonResult.evaluate(legacy.seasonLine("request"))
        for (key in listOf("batting", "fielding", "pitching")) assertEquals(legacy.seasonLine("expected")[key], previous.totals[key])
    }
}
