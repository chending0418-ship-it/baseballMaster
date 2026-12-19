package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlinx.serialization.json.*
import kotlin.test.*

class PitchEngineTest {
    private val examples = Json.parseToJsonElement(PITCHES).jsonArray.map { it.jsonObject }
    private fun request(name: String) = examples.single { it.id("name") == name }.field("request").jsonObject
    private fun run(text: String) = Json.parseToJsonElement(PitchEngine().evaluate(text)).jsonObject
    private fun example(steps: String, initial: String = "{}", full: Boolean = false) =
        """{"version":1,"includeState":$full,"initial":$initial,"steps":[$steps]}"""
    private val first = """{"at":100,"id":"p1","action":"ball"}"""
    private fun rejected(input: String, code: String? = null, index: Int? = null) {
        val reply = run(input)
        assertEquals(false, reply.field("ok").jsonPrimitive.boolean, input)
        assertFalse("result" in reply)
        if (code != null) assertEquals(code, reply.id("error"))
        if (index != null) assertEquals(index, reply.integer("step"))
        assertTrue(reply.id("message").isNotBlank())
    }

    @Test fun nativeDeskExamplesMatchAllNineteenIndependentSummaries() {
        assertEquals(19, examples.distinctBy { it.id("name") }.size)
        for (row in examples) {
            val text = row.field("request").toString()
            val first = run(text)
            assertEquals(first, run(text))
            val actual = first.field("result").jsonObject
            assertEquals(row["expected"], JsonObject(actual - "events"), row.id("name"))
            val events = actual.field("events").jsonArray
            assertEquals(events.size, actual.integer("revision"))
            assertEquals(actual.integer("rbi"), events.sumOf { it.jsonObject.integer("rbi") })
        }
    }

    @Test fun invalidInputDoesNotReturnOrLeakAPartialGame() {
        rejected("{}")
        rejected(example(first).replace("\"version\":1", "\"version\":2"), "UNSUPPORTED_VERSION")
        rejected(example(first, """{"inning":0}"""))
        rejected(example(first, """{"initialBalls":-1}"""), "UNSUPPORTED_FIELD")
        for (initial in listOf("""{"balls":4}""", """{"top":"true"}""", """{"bases":[0,2,2]}""",
            """{"outs":3}""", """{"bases":[1,0,0]}""", """{"bases":[0,10,0]}""", """{"batter":10}""",
            """{"mode":"unknown"}""", """{"awayRuns":-1}""", """{"strikes":3}""")) {
            rejected(example(first, initial))
        }
        rejected("[".repeat(10000) + "]".repeat(10000))
        rejected(example((0..128).joinToString { first }))
        val secret = "synthetic-private-label"
        val text = example(first.replace("ball", secret))
        rejected(text, "INVALID_ACTION", 0)
        assertFalse(secret in PitchEngine().evaluate(text))
    }

    @Test fun staleDuplicateOrOutOfOrderCommandCannotAdvanceTheSeries() {
        val valid = run(example(first))
        rejected(example("$first,$first"), "DUPLICATE_ID", 1)
        rejected(example("""$first,{"id":"p2","at":99,"action":"single"}"""), "INVALID_TIME", 1)
        rejected(example("""$first,{"id":"p2","at":100,"revision":0,"action":"single"}"""), "STALE_REVISION", 1)
        rejected(example("""$first,{"id":"p2","at":101,"action":"fourthBallWP"}"""), "INVALID_ACTION", 1)
        rejected(example("""$first,{"id":"p2","at":101,"action":"foul","command":{"kind":"pitch"}}"""))
        rejected(example("""{"id":"p1","at":0,"action":"ball"}"""), "INVALID_TIME")
        rejected(example("""{"id":"","at":100,"action":"ball"}"""))
        assertEquals(valid, run(example(first)))
        val equalTimes = run(example("""$first,{"id":"p2","at":100,"revision":1,"action":"foul"}"""))
        assertEquals(2, equalTimes.field("result").jsonObject.integer("pitches"))
    }

    @Test fun missingTimingIsDifferentFromNoRuns() {
        val initial = request("timing").field("initial").toString()
        rejected(example("""{"id":"p","at":100,"action":"timingTag"}""", initial), "TIMING_REQUIRED", 0)
        for (bad in listOf("[3,3]", "[2]", "[1]", """["3"]""")) {
            rejected(example("""{"id":"p","at":100,"action":"timingTag","before":$bad}""", initial))
        }
        val none = run(request("timingNone").toString()).field("result").jsonObject
        assertEquals(0, none.integer("lastRuns"))
        assertFalse(none.field("top").jsonPrimitive.boolean)
    }

    @Test fun gameMustBeConfirmedAndReopenedBeforeNextPitch() {
        for ((name, code) in listOf("cap" to "PENDING_DECISION", "walkoff" to "PENDING_DECISION", "final" to "FINAL_GAME")) {
            val req = request(name)
            val steps = req.field("steps").jsonArray
            val more = Json.parseToJsonElement("""{"id":"extra","at":9000,"action":"ball"}""")
            rejected(JsonObject(req + ("steps" to JsonArray(steps + more))).toString(), code, steps.size)
        }
    }

    @Test fun rawChoiceCanBeReviewedAlongsideShortenedWinningHit() {
        val text = example("""{"id":"hit","at":100,"command":{"kind":"play","outcome":"triple"}}""",
            request("walkoff").field("initial").toString(), true)
        val result = run(text).field("result").jsonObject
        assertEquals(1, result.integer("lastRuns"))
        val event = result.field("events").jsonArray.single().jsonObject
        assertEquals("triple", event.field("input").jsonObject.id("outcome"))
        assertEquals(1, event.field("decision").jsonObject.field("playRuling").jsonObject.integer("walkOffBases"))
        val game = GameJson.decodeFromJsonElement<Game>(result.field("state"))
        assertEquals(1, game.batting.getValue("home-4").totalBases)
        assertEquals(game, GameJson.decodeFromJsonElement<Game>(run(text).field("result").jsonObject.field("state")))
    }

    @Test fun unsupportedCommandOrContradictoryChoiceIsNotSilentlyDropped() {
        for (raw in listOf("""{"kind":"scheduleSnapshot"}""", """{"kind":"pitch","pitch":"ball","outcome":"homeRun"}""",
            """{"kind":"runner","runnerKind":"stolenBase","decisions":[]}""", """{"kind":"date"}""",
            """{"kind":"play","outcome":"single","earnedRunVersion":2}""",
            """{"kind":"pitch","pitch":"ball","at":123}""", """{"kind":"decision"}""",
            """{"kind":"play","outcome":"single","decisions":[{"playerID":"home-1","origin":0,"destination":1}]}""")) {
            rejected(example("""{"id":"p","at":100,"command":$raw}"""))
        }
    }

    @Test fun stableIdentitiesAndTimeForUntimedReplayAndCorrection() {
        fun replay(): Game {
            val start = opening(buildJsonObject {})
            val first = MatchEngine.apply(start, Command("pitch", pitch = PitchAction.ball))
            val draft = History.insert(first, History.draft(first), 1, Command("pitch", pitch = PitchAction.calledStrike))
            return History.commit(first, draft.copy(reason = "补一球"))
        }
        val game = replay()
        assertEquals(GameJson.encodeToString(game), GameJson.encodeToString(replay()))
        assertEquals(2, game.journal.map { it.id }.distinct().size)
        assertEquals(listOf(1L, 2L), game.journal.map { it.command.at })
        assertTrue(game.updatedAt >= game.journal.last().command.at)
        assertEquals(1, game.balls)
        assertEquals(1, game.strikes)
    }
}
