package cc.baseballmaster.scoring

import kotlinx.serialization.json.*
import kotlin.test.*

/** The input is the saved final state. The separate iOS season totals never enter the engine. */
class LegacySeasonTest {
    private val fixture = Json.parseToJsonElement(LEGACY_SEASON).jsonObject
    private val request = fixture.getValue("request").jsonObject
    private val game = request.getValue("games").jsonArray.single().jsonObject
    private val query = request.getValue("query").jsonObject
    private val categories = listOf("batting", "pitching", "fielding")
    private val engine = SeasonEngine()

    private fun result(filter: JsonObject = query, match: JsonObject = game): JsonObject {
        val input = JsonObject(request + mapOf("query" to filter, "games" to JsonArray(listOf(match))))
        val response = Json.parseToJsonElement(engine.evaluate(input.toString())).jsonObject
        assertEquals(JsonPrimitive(true), response["ok"], response["error"]?.toString())
        return response.getValue("result").jsonObject
    }

    private fun starters(side: String) = game.getValue("players").jsonArray.map { it.jsonObject }
        .filter { it["team"] == game[side] }

    private fun checkPlayers(side: String, actual: JsonObject) {
        val players = actual.getValue("players").jsonArray.map { it.jsonObject }
        assertEquals(9, players.size)
        for (original in starters(side)) {
            val row = players.single { it["id"] == original["id"] }
            assertEquals(original["name"], row["name"])
            assertEquals(original["number"], row["number"])
            assertEquals(JsonPrimitive(1), row["games"])
            assertEquals(actual["ids"], row["ids"])
            val line = row.getValue("lines").jsonArray.single().jsonObject
            assertEquals(game["source"], line["source"])
            for (category in categories) {
                assertEquals(original[category], row[category], category)
                assertEquals(original[category], line[category], category)
            }
        }
    }

    @Test fun visitorMatchesEveryFrozenSeasonField() {
        val actual = result()
        val ids = actual.getValue("ids").jsonArray
        val totals = actual.getValue("totals").jsonObject
        val comparable = buildJsonObject {
            put("games", ids.size)
            for (key in listOf("wins", "losses", "ties", "runs")) put(key, actual.getValue(key))
            put("runsAllowed", actual.getValue("allowed"))
            for (category in categories) put(category, totals.getValue(category))
        }
        assertEquals(fixture["expected"], comparable)
        assertEquals(JsonArray(listOf(game.getValue("source"))), ids)
        assertEquals(JsonPrimitive("1.000"), totals["average"])
        for (category in categories) {
            assertEquals(JsonPrimitive(1), totals.getValue("coverage").jsonObject[category])
        }
        checkPlayers("away", actual)
    }

    @Test fun switchToHomeIsolatesPitcherFromNamesakeHitter() {
        val home = result(JsonObject(query + ("team" to game.getValue("home"))))
        assertEquals(JsonPrimitive(0), home["runs"])
        assertEquals(JsonPrimitive(1), home["allowed"])
        assertEquals(JsonPrimitive(1), home["losses"])
        val totals = home.getValue("totals").jsonObject
        assertEquals(starters("home").first()["pitching"], totals["pitching"])
        assertEquals(JsonPrimitive(0), totals.getValue("batting").jsonObject["hits"])
        assertEquals(JsonNull, totals["average"])
        checkPlayers("home", home)
    }

    @Test fun removingTheVisitorsPitchingDataIsNotTheSameAsKnownZero() {
        val partial = game.getValue("players").jsonArray.map { player ->
            val row = player.jsonObject
            if (row["team"] == game["away"]) JsonObject(row - "pitching") else row
        }
        val actual = result(match = JsonObject(game + ("players" to JsonArray(partial))))
        assertEquals(JsonPrimitive(1), actual["wins"])
        val totals = actual.getValue("totals").jsonObject
        assertEquals(JsonObject(emptyMap()), totals["pitching"])
        assertEquals(JsonPrimitive(0), totals.getValue("coverage").jsonObject["pitching"])
        assertEquals(fixture.getValue("expected").jsonObject["batting"], totals["batting"])
    }

    @Test fun seasonBoundsExcludeTheHistoricalMatch() {
        val next = buildJsonObject {
            put("team", game.getValue("away"))
            put("from", "2027-01-01")
            put("to", "2027-12-31")
        }
        val empty = result(next)
        assertTrue(empty.getValue("ids").jsonArray.isEmpty())
        assertTrue(empty.getValue("players").jsonArray.isEmpty())
        assertEquals(JsonPrimitive(0), empty["wins"])
    }
}
