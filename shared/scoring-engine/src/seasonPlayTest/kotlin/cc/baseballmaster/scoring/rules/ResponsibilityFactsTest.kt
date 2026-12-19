package cc.baseballmaster.scoring.rules

import cc.baseballmaster.scoring.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ResponsibilityFactsTest {
    private fun JsonObject.row(key: String) = getValue(key).jsonObject
    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    private fun JsonObject.team(side: String) = rows("teams").single { it.id("team") == side }
    private fun JsonObject.person(id: String) = rows("players").single { it.id("id") == id }
    private fun JsonObject.count(group: String, key: String) = row(group).integer(key)

    private fun read(state: JsonElement, access: String = "local"): JsonObject {
        val input = buildJsonObject {
            put("version", 1)
            put("state", state)
            put("access", access)
        }
        return Json.parseToJsonElement(ResponsibilityEngine().evaluate(input.toString())).jsonObject
    }

    private fun JsonObject.season(side: String): JsonObject {
        val request = buildJsonObject {
            put("version", 1)
            putJsonArray("games") { add(this@season.row("game")) }
            putJsonObject("query") { put("team", side) }
        }
        val answer = Json.parseToJsonElement(SeasonEngine().evaluate(request.toString())).jsonObject
        assertTrue(answer.flag("ok"), answer["error"]?.toString())
        return answer.row("result")
    }

    private fun Game.out(route: List<Int>): Game = submitE(Command("play",
        outcome = if (route.size == 1) Outcome.flyOut else Outcome.groundOut, fielding = Fielding(route)))

    private fun top(): Game {
        val first = responsibilityStart(Rules(innings = 1)).submitE(Command("play", outcome = Outcome.single,
            observation = Observation("line", "point", x = 0.25, y = 0.35)))
        val hit = first.submitE(Command("pinchRunner", playerID = "away-10", position = 1))
            .submitE(Command("pitcher", playerID = "home-10"))
            .hitE(Outcome.homeRun)
            .out(listOf(6, 3))
        return (1..3).fold(hit) { game, _ -> game.submitE(Command("pitch", pitch = PitchAction.calledStrike)) }
            .out(listOf(8))
    }

    private fun bottom(first: Game): Game = first
        .submitE(Command("play", outcome = Outcome.error, fielding = Fielding(listOf(6), errorPosition = 6)))
        .hitE(Outcome.homeRun)
        .out(listOf(6, 3))
        .out(listOf(8))
        .out(listOf(5, 3))

    @Test
    fun completeHalvesAndFinalScoreFeedTheSameSeasonRows() {
        val first = top()
        val facts = first.responsibilityFacts()
        assertFalse(first.isTop)
        assertEquals("inProgress", facts.row("game").id("status"))
        assertTrue(facts.season("away").getValue("ids").jsonArray.isEmpty())
        val defense = facts.team("home").row("totals")
        assertEquals(3, defense.count("pitching", "outsRecorded"))
        assertEquals(7, defense.count("pitching", "pitches"))
        assertEquals(2, defense.count("pitching", "earnedRuns"))
        assertEquals(2, defense.count("fielding", "putouts"))
        assertEquals(1, defense.count("fielding", "assists"))
        assertEquals(2, facts.team("away").integer("hits"))
        assertEquals(2, facts.team("away").row("totals").count("batting", "runsBattedIn"))
        val tied = bottom(first)
        assertEquals("regulationHalf", tied.pendingDecision)
        val final = tied.submitE(Command("decision", flag = true))
        val before = GameJson.encodeToString(final)
        val result = final.responsibilityFacts()
        assertEquals(result, read(GameJson.encodeToJsonElement(final)).row("result"))
        assertEquals(before, GameJson.encodeToString(final))
        assertEquals(listOf(2, 2), result.rows("halves").map { it.integer("runs") })
        assertEquals(listOf(true, false), result.rows("halves").map { it.flag("top") })
        assertTrue(result.rows("pending").isEmpty())
        assertEquals(1, result.team("away").integer("errors"))
        assertEquals(0, result.team("home").integer("errors"))
        val game = result.row("game")
        assertEquals(20, game.rows("players").size)
        assertEquals(1, game.person("away-1").count("batting", "hits"))
        assertEquals(1, game.person("away-10").count("batting", "runs"))
        assertEquals(1, game.person("away-10").count("pitching", "earnedRuns"))
        assertEquals(1, game.person("home-1").count("pitching", "runs"))
        assertEquals(1, game.person("home-10").count("pitching", "runs"))
        assertEquals(1, game.person("away-6").count("fielding", "errors"))
        assertFalse(game.rows("players").any { it.id("id") in setOf("away-11", "home-11") })
        for (side in listOf("away", "home")) {
            val season = result.season(side)
            assertEquals(result.team(side).row("totals"), season.row("totals"))
            assertEquals(1, season.integer("ties"))
            assertEquals(0, season.integer("incomplete"))
            assertEquals(2, season.integer("runs"))
            assertEquals(2, season.integer("allowed"))
            assertEquals(10, season.rows("players").size)
            assertEquals(5, season.row("totals").count("batting", "atBats"))
            assertEquals("1.0", season.row("totals").id("innings"))
        }
        val point = result.season("away").person("away-1").rows("points").single()
        assertEquals(0.25, point.getValue("x").jsonPrimitive.double)
        assertEquals(0.35, point.getValue("y").jsonPrimitive.double)
        assertEquals("一垒安打", point.id("label"))
    }

    @Test
    fun confirmedAccessOmitsOpponentDetailsAndUnconfirmedStatesAreRejected() {
        val game = bottom(top()).submitE(Command("decision", flag = true))
        val snapshot = GameJson.encodeToJsonElement(game)
        val selected = read(snapshot, "confirmed").row("result")
        assertEquals("home", selected.rows("teams").single().id("team"))
        assertTrue(selected.row("game").rows("players").all { it.id("team") == "home" })
        assertTrue(selected.rows("usage").all { it.id("team") == "home" })
        assertFalse("owners" in selected)
        assertFalse("away-1" in selected.toString())
        assertEquals(1, selected.season("away").integer("incomplete"))
        assertTrue(selected.season("away").rows("players").isEmpty())
        for (access in listOf("revoked", "draft", "other")) {
            val denied = read(snapshot, access)
            assertEquals("ACCESS_DENIED", denied.id("error"))
            assertFalse("result" in denied)
        }
        val unowned = game.copy(ourTeamID = null)
        assertEquals("ACCESS_DENIED", read(GameJson.encodeToJsonElement(unowned), "confirmed").id("error"))
    }

    @Test
    fun previousVersionPendingAndManualResolutionAreNotDoubleCounted() {
        val legacy = MatchEngine.apply(responsibilityStart(), Command("play", outcome = Outcome.error),
            preserveVersion = true)
        val pending = legacy.hitE(Outcome.homeRun)
        val facts = pending.responsibilityFacts()
        val item = facts.rows("pending").single()
        assertTrue(item.flag("earnedRuns"))
        assertEquals(1, facts.row("game").integer("pending"))
        assertEquals(1, facts.rows("halves").single().integer("pending"))
        val draft = History.draft(pending)
        val resolved = History.commit(pending, draft.copy(reason = "核对责任",
            records = draft.records.dropLast(1) + draft.records.last().copy(edited = true,
                statisticsRuling = StatisticsRuling(1, mapOf(pending.pitcher.id to 1)))))
        assertTrue(resolved.responsibilityFacts().rows("pending").isEmpty())
        assertEquals(1, resolved.responsibilityFacts().team("home").row("totals").count("pitching", "earnedRuns"))
        assertNull(resolved.journal.first().command.earnedRunVersion)
        assertEquals(1, resolved.journal.last().command.earnedRunVersion)
        val restored = History.commit(resolved, History.revertingDraft(resolved))
        assertEquals(facts.getValue("pending"), restored.responsibilityFacts().getValue("pending"))
    }

    @Test
    fun partialScoresAndCoachPitchDoNotInventPitchingLines() {
        val scoreOnly = responsibilityStart().submitE(Command("finish", text = "forfeit"))
        val facts = scoreOnly.responsibilityFacts(source = "score")
        assertFalse("players" in facts.row("game"))
        assertEquals(1, facts.season("away").integer("incomplete"))
        assertEquals(listOf(JsonPrimitive("score")), facts.season("away").getValue("ids").jsonArray.toList())
        val coach = responsibilityStart(Rules(GameMode.coachPitch)).hitE(Outcome.single).submitE(Command("finish"))
        val result = coach.responsibilityFacts()
        assertEquals("coachPitch", result.row("game").id("mode"))
        assertTrue(result.rows("usage").isEmpty())
        assertFalse(result.row("game").rows("players").any { "pitching" in it })
        assertTrue(result.season("home").row("totals").row("pitching").isEmpty())
        assertTrue(coach.copy(practice = true).responsibilityFacts().season("home").getValue("ids").jsonArray.isEmpty())
    }

    @Test
    fun malformedOrMismatchedFactsNeverReturnPartialStatistics() {
        val game = responsibilityStart().hitE(Outcome.single)
        val state = GameJson.encodeToJsonElement(game).jsonObject
        val commands = state.rows("journal")
        val badVersion = JsonObject(commands.single().row("command") + ("earnedRunVersion" to JsonPrimitive(2)))
        val edited = JsonObject(commands.single() + ("command" to badVersion))
        for (invalid in listOf(
            JsonObject(state + ("journal" to JsonArray(listOf(edited)))),
            GameJson.encodeToJsonElement(game.copy(cursor = 2)),
            GameJson.encodeToJsonElement(game.copy(entries = game.entries + game.entries)),
            GameJson.encodeToJsonElement(game.copy(entries = listOf(game.entries.single().copy(earnedRunVersion = null)))),
            GameJson.encodeToJsonElement(game.copy(runnerPitcherIDs = mutableMapOf("away-1" to "foreign"))),
            GameJson.encodeToJsonElement(game.copy(batting = mutableMapOf("away-1" to BattingLine(hits = 3)))),
        )) {
            val answer = read(invalid)
            assertEquals("INVALID_INPUT", answer.id("error"))
            assertEquals(setOf("ok", "error"), answer.keys)
            assertFalse("同名球员" in answer.toString())
        }
        val engine = ResponsibilityEngine()
        assertTrue("UNSUPPORTED_VERSION" in engine.evaluate("""{"version":2}"""))
        assertTrue("UNSUPPORTED_FIELD" in engine.evaluate("""{"version":1,"unknown":true}"""))
        assertTrue("INVALID_INPUT" in engine.evaluate("{"))
    }

    @Test
    fun nineInningsThreeHundredPitchesToSeasonTotals() {
        val writer = OfflineMatch()
        var record: JsonElement? = null
        var completed: JsonObject? = null
        for (item in Json.parseToJsonElement(SERIES).jsonArray) {
            val row = item.jsonObject
            val final = row.id("name") == "final"
            val request = buildJsonObject {
                row.row("request").forEach { (k, v) -> put(k, v) }
                record?.let { put("record", it) }
                if (final) put("includeState", true)
            }
            val response = Json.parseToJsonElement(writer.evaluate(request.toString())).jsonObject
            assertTrue(response.flag("ok"), "${row.id("name")} ${response["error"]}")
            record = response.getValue("record")
            if (final) {
                val output = read(response.getValue("state"))
                assertTrue(output.flag("ok"), output["error"]?.toString())
                completed = output.row("result")
            }
        }
        val facts = requireNotNull(completed)
        val halves = facts.rows("halves")
        assertEquals(18, halves.size)
        assertEquals(1, halves.first().integer("runs"))
        assertTrue(halves.drop(1).all { it.integer("runs") == 0 })
        assertTrue(facts.rows("pending").isEmpty())
        val away = facts.season("away")
        val home = facts.season("home")
        assertEquals(1, away.integer("wins"))
        assertEquals(1, home.integer("losses"))
        assertEquals(1, away.integer("runs"))
        assertEquals(0, home.integer("runs"))
        assertEquals(1, away.person("A1").count("batting", "walks"))
        assertEquals(1, away.person("A10").count("batting", "runs"))
        assertEquals(31, away.row("totals").count("batting", "plateAppearances"))
        assertEquals(27, home.row("totals").count("batting", "plateAppearances"))
        for ((side, season) in listOf("away" to away, "home" to home)) {
            assertEquals(facts.team(side).row("totals"), season.row("totals"))
            assertEquals(27, season.row("totals").count("batting", "atBats"))
            assertEquals(27, season.row("totals").count("batting", "strikeouts"))
            assertEquals(0, season.row("totals").count("batting", "hits"))
            assertEquals(0, facts.team(side).integer("errors"))
            assertEquals("9.0", season.row("totals").id("innings"))
        }
        fun pitcher(season: JsonObject, id: String, values: List<Int>) {
            val line = season.person(id).row("pitching")
            val fields = listOf("pitches", "battersFaced", "outsRecorded", "strikeouts", "walks", "runs", "earnedRuns")
            assertEquals(values, fields.map { line.integer(it) }, id)
        }
        pitcher(home, "B9", listOf(4, 1, 0, 0, 1, 1, 1))
        pitcher(home, "B10", listOf(155, 30, 27, 27, 3, 0, 0))
        pitcher(away, "A9", listOf(141, 27, 27, 27, 0, 0, 0))
        assertEquals(300, home.row("totals").count("pitching", "pitches") +
            away.row("totals").count("pitching", "pitches"))
    }
}
