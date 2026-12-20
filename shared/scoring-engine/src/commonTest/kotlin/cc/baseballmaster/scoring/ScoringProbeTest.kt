package cc.baseballmaster.scoring

import kotlinx.serialization.json.*
import kotlin.test.*

class ScoringProbeTest {
    private val engine = ScoringProbe()
    private val oracle = Json.parseToJsonElement(PILOT).jsonObject
    private val stats = oracle.field("stats").jsonObject
    private val games = stats.field("games").jsonArray
    private val history = oracle.field("c02").jsonObject
    private val operations = history.field("operations").jsonArray

    private fun JsonObject.edit(key: String, value: JsonElement) = JsonObject(this + (key to value))
    private fun result(request: JsonObject): JsonObject {
        val raw = engine.evaluate(request.toString())
        val output = Json.parseToJsonElement(raw).jsonObject
        assertEquals(JsonPrimitive(true), output["ok"], raw)
        return output.field("result").jsonObject
    }

    private fun failure(raw: String, code: String = "INVALID_INPUT") {
        val output = Json.parseToJsonElement(engine.evaluate(raw)).jsonObject
        assertEquals(setOf("ok", "error"), output.keys)
        assertEquals(JsonPrimitive(false), output["ok"])
        assertEquals(JsonPrimitive(code), output["error"])
    }

    private fun withOps(vararg ops: JsonElement) = history.edit("operations", JsonArray(ops.toList()))
    private fun lastStep(request: JsonObject) = result(request).field("steps").jsonArray.last().jsonObject

    @Test fun fourGamesSixQueries() {
        assertEquals("scoring-ab/1", engine.ping())
        for (case in oracle.field("statsCases").jsonArray.map { it.jsonObject }) {
            assertEquals(case["expected"], result(stats.edit("query", case.field("query"))), case.id("name"))
        }
    }

    @Test fun sameSourceDoesNotDoubleCountOrResolveConflicts() {
        val game = games.first().jsonObject
        assertEquals(result(stats), result(stats.edit("games", JsonArray(games + game))))
        val conflict = game.edit("awayRuns", JsonPrimitive(4))
        failure(stats.edit("games", JsonArray(games + conflict)).toString(), "SOURCE_CONFLICT")
    }

    @Test fun scheduledPracticeAndOpenGamesAreExcluded() {
        for (state in listOf("practice", "inProgress", "scheduled")) {
            val sample = games.first().jsonObject.edit("status", JsonPrimitive(state))
            val query = result(stats.edit("games", JsonArray(listOf(sample))))
            assertTrue(query.field("ids").jsonArray.isEmpty())
            assertEquals(0, query.integer("wins"))
            assertEquals(JsonNull, query["average"])
        }
    }

    @Test fun datesAreLocalInclusiveAndValidated() {
        val row = games.first().jsonObject
        fun on(date: String) = stats.edit("games", JsonArray(listOf(row.edit("date", JsonPrimitive(date)))))
        failure(on("2026-02-29").toString())
        failure(on("2028-02-001").toString())
        assertEquals(1, result(on("2028-02-29")).field("ids").jsonArray.size)
        val inverted = buildJsonObject { put("from", "2027-01-01"); put("to", "2026-12-31") }
        failure(stats.edit("query", inverted).toString())
    }

    @Test fun groupingDoesNotMixPlayersAndUsesIntegerRounding() {
        val row = games.first().jsonObject
        val person = row.field("batting").jsonArray.first().jsonObject
        val other = person.edit("team", JsonPrimitive("A"))
        fun average(atBats: Int): JsonElement? {
            val edited = person.edit("atBats", JsonPrimitive(atBats))
            val game = row.edit("batting", JsonArray(listOf(other, edited)))
            return result(stats.edit("games", JsonArray(listOf(game))))["average"]
        }
        assertEquals(JsonPrimitive(".063"), average(16))
        assertEquals(JsonPrimitive("1.000"), average(1))
        val bad = row.edit("batting", JsonArray(listOf(person, person)))
        failure(stats.edit("games", JsonArray(listOf(bad))).toString())
    }

    @Test fun everyHistoryPrefixMatchesTheOracle() {
        val expected = oracle.field("steps").jsonArray
        for (n in 1..operations.size) {
            val request = history.edit("operations", JsonArray(operations.take(n)))
            val actual = result(request)
            assertEquals(JsonArray(expected.take(n)), actual["steps"])
            assertEquals(actual, result(request))
        }
    }

    @Test fun pitchWithoutAnExtraAdvanceIsJustAWalk() {
        val forced = buildJsonObject { put("id", "p1"); put("type", "ball") }
        val noExtra = JsonObject(operations.first().jsonObject - "pitchAdvances")
        val step = lastStep(withOps(forced))
        assertEquals(step, lastStep(withOps(noExtra)))
        assertEquals(1, step.integer("runs"))
        assertEquals(0, step.integer("wp"))
        assertEquals(3, step.field("bases").jsonArray.count { it != JsonNull })
    }

    @Test fun passedBallAndCorrectionAfterNextPitch() {
        val pb = operations[0].jsonObject.edit("pitchCase", JsonPrimitive("fourthBallPB"))
        val step = lastStep(withOps(pb))
        assertEquals(2, step.integer("runs"))
        assertEquals(0, step.integer("wp"))
        assertEquals(1, step.integer("pb"))
        val corrected = lastStep(withOps(pb, operations[3], operations[1]))
        assertEquals(2, corrected.integer("pitches"))
        assertEquals(1, corrected.integer("runs"))
        assertEquals(1, corrected.integer("strikes"))
        assertEquals(0, corrected.integer("pb"))
        val reverted = lastStep(withOps(pb, operations[3], operations[1], operations[2]))
        assertEquals(1, reverted.integer("pb"))
        assertEquals(2, reverted.integer("runs"))
    }

    @Test fun runnerKeysPersistAcrossExtraAdvances() {
        val start = history.field("start").jsonObject
            .edit("bases", JsonArray(listOf("00", "0", "R3").map { JsonPrimitive(it) }))
        val step = lastStep(history.edit("start", start))
        assertEquals("00", step.field("bases").jsonArray[1].identifier())
        assertEquals("0", step.field("scored").jsonArray[1].identifier())
    }

    @Test fun rejectsImpossibleOrUnexplainedMoves() {
        val pitch = operations.first().jsonObject
        for (path in listOf("[2]", "[2,3]", "[1,3]", "[2,4,2,4]", "[4,4]", "[1,4]")) {
            failure(withOps(pitch.edit("pitchAdvances", Json.parseToJsonElement(path))).toString())
        }
        failure(withOps(JsonObject(pitch - "pitchCase")).toString())
        failure(withOps(pitch.edit("pitchCase", JsonPrimitive("future"))).toString(), "UNSUPPORTED_RULING")
        failure(withOps(pitch.edit("futureRuling", JsonNull)).toString(), "UNSUPPORTED_FIELD")
    }

    @Test fun rejectsPartialOrOutOfOrderHistory() {
        failure(withOps(operations[0], operations[0]).toString(), "DUPLICATE_ID")
        failure(withOps(operations[0], operations[2]).toString(), "HISTORY_CONFLICT")
        failure(withOps(operations[1]).toString(), "HISTORY_CONFLICT")
        failure(withOps(operations[3]).toString())
        val invalid = history.field("start").jsonObject.edit("balls", JsonPrimitive(2))
        failure(history.edit("start", invalid).toString(), "UNSUPPORTED_CHECKPOINT")
        assertEquals(oracle["steps"], result(history)["steps"])
    }

    @Test fun malformedRequestsAreContainedAtTheBoundary() {
        for (raw in listOf("not json", "null", "[]", "{}", "[".repeat(10000), "x".repeat(1048577))) {
            failure(raw)
        }
        failure(stats.edit("version", JsonPrimitive(2)).toString(), "UNSUPPORTED_VERSION")
        failure(stats.edit("kind", JsonPrimitive("future")).toString(), "UNSUPPORTED_KIND")
        failure(stats.edit("version", JsonPrimitive("1")).toString())
        failure(stats.edit("query", JsonNull).toString())
        assertEquals(oracle["steps"], result(history)["steps"])
    }
}
