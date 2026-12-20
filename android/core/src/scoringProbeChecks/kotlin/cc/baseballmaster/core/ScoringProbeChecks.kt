package cc.baseballmaster.core

import cc.baseballmaster.core.ScoringProbeAdapter.Operation
import java.time.LocalDate
import java.time.ZoneId
import kotlin.system.measureNanoTime
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Runs unchanged on the JVM and ART. No repository, activity, team service or live service. */
object ScoringProbeChecks {
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.int

    private fun completedGame(record: JsonObject): Game {
        val lines = record.getValue("batting").jsonArray.map { it.jsonObject }
        fun team(id: String): Team {
            // B7 is present only in games with that participant, even though B also plays g2.
            val ids = lines.filter { it.text("team") == id }.map { it.text("player") } +
                (1..9).map { "$id-starter-$it" }
            return Team(id, id, ids.take(9).mapIndexed { i, player -> Player(player, player, "${i + 1}") },
                isOpponent = id != "A")
        }
        val zone = ZoneId.of("Asia/Shanghai")
        require(record.text("status") == "final")
        return Game(
            record.text("id"), team(record.text("home")), team(record.text("away")), Rules(),
            isFinal = true, ourTeamID = if (record.getValue("observation").jsonPrimitive.boolean) null else "A",
            homeRuns = record.number("homeRuns"), awayRuns = record.number("awayRuns"),
            playedAt = LocalDate.parse(record.text("date")).atStartOfDay(zone).toInstant().toEpochMilli(),
            playedTimeZoneID = zone.id,
            batting = lines.associateTo(mutableMapOf()) {
                it.text("player") to BattingLine(atBats = it.number("atBats"), hits = it.number("hits"))
            },
        ).also { it.validate() }
    }

    // Use ordinary scoring to build a genuine journal and checkpoint before the fourth ball.
    private fun startGame(record: JsonObject): Game {
        fun team(id: String, starters: List<String>) = Team(id, id,
            (starters + (1..9).map { "$id-$it" }).take(9).mapIndexed { i, p -> Player(p, p, "${i + 1}") })
        val runners = record.getValue("bases").jsonArray.map { it.jsonPrimitive.content }
        var game = MatchFactory.create("probe", team("home", emptyList()),
            team("away", runners.reversed() + record.text("batter")), Rules())
        repeat(3) { game = MatchEngine.apply(game, Command("play", outcome = Outcome.single), "hit-$it") }
        repeat(record.number("balls")) {
            game = MatchEngine.apply(game, Command("pitch", pitch = PitchAction.ball), "ball-$it")
        }
        return game
    }

    private fun operation(op: JsonObject): Operation {
        val id = op.text("id")
        return when (val type = op.text("type")) {
            "correct" -> Operation.Correct(id, op.text("target"))
            "revert" -> Operation.Revert(id, op.text("target"))
            else -> Operation.Pitch(id, Command("pitch", pitch = PitchAction.valueOf(type),
                playRuling = op["pitchCase"]?.let {
                    PlayRuling(pitchCase = it.jsonPrimitive.content,
                        pitchAdvances = op.getValue("pitchAdvances").jsonArray.map { item -> item.jsonPrimitive.int })
                }))
        }
    }

    private fun step(id: String, start: Game, after: Game): JsonObject = buildJsonObject {
        val line = after.batting.getValue(start.batter.id)
        val pitcher = after.pitching.getValue(start.pitcher.id)
        val catcher = start.fieldingPositions.getValue(2)
        val scored = after.entries.drop(start.entries.size).flatMap { it.decisions }
            .filter { it.destination == 4 }.map { it.playerID }
        assertEquals(after.awayRuns - start.awayRuns, scored.size)
        for (runner in scored) assertEquals(1, after.batting.getValue(runner).runs)
        put("id", id)
        put("pitches", after.totalPitches - start.totalPitches)
        put("plateAppearances", line.plateAppearances)
        put("walks", line.walks)
        put("rbi", line.runsBattedIn)
        put("runs", after.awayRuns - start.awayRuns)
        put("wp", pitcher.wildPitches)
        put("pb", after.reportFielding[catcher]?.passedBalls ?: 0)
        put("balls", after.balls)
        put("strikes", after.strikes)
        putJsonArray("bases") { after.bases.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("scored") { scored.forEach { add(it) } }
    }

    private fun nativeSteps(start: Game, operations: List<Operation>): JsonArray = buildJsonArray {
        var game = start
        var correction: String? = null
        for (op in operations) {
            val before = GameJson.encodeToString(game)
            val updated = when (op) {
                is Operation.Pitch -> MatchEngine.apply(game, op.command, op.id)
                is Operation.Correct -> {
                    val draft = History.draft(game)
                    require(draft.records.any { it.id == op.target })
                    val changed = draft.records.map {
                        if (it.id == op.target) it.copy(command = it.command.copy(playRuling = null), edited = true)
                        else it
                    }
                    correction = op.id
                    History.commit(game, draft.copy(records = changed, reason = "仅保送强迫推进"))
                }
                is Operation.Revert -> {
                    require(correction == op.target)
                    correction = null
                    History.commit(game, History.revertingDraft(game))
                }
            }
            assertEquals("native input changed after ${op.id}", before, GameJson.encodeToString(game))
            // The next action sees deserialized state, including both the before/after correction chains.
            game = GameJson.decodeFromString<Game>(GameJson.encodeToString(updated))
            assertEquals(updated, game)
            game.validateRulingCopies()
            assertEquals(start.journal, game.journal.take(start.cursor))
            add(step(op.id, start, game))
        }
        assertEquals(2, game.historyRevisions.size)
        assertEquals(start.cursor + 2, game.cursor)
    }

    private fun sample(label: String, log: (String) -> Unit, block: () -> String) {
        val expected = block()
        repeat(4) { assertEquals(expected, block()) }
        val times = LongArray(30) {
            val result: String
            val elapsed = measureNanoTime { result = block() }
            assertEquals(expected, result)
            elapsed
        }.sorted()
        log("$label n=30 p50_ns=${(times[14] + times[15]) / 2} p95_ns=${times[28]}")
    }

    fun run(fixture: String, log: (String) -> Unit) {
        val adapter: ScoringProbeAdapter
        val cold = measureNanoTime {
            adapter = ScoringProbeAdapter()
            assertEquals("scoring-ab/1", adapter.ping())
        }
        log("first_init_ping_ns=$cold kotlinRuntime=${KotlinVersion.CURRENT}")
        val data = Json.parseToJsonElement(fixture).jsonObject
        val stats = data.getValue("stats").jsonObject
        val records = stats.getValue("games").jsonArray.map { it.jsonObject }
        val games = records.map(::completedGame)
        val originalGames = GameJson.encodeToString(games)
        val cups = records.mapNotNull { game -> game["cup"]?.let { game.text("id") to it.jsonPrimitive.content } }.toMap()
        fun result(input: String): JsonObject {
            val output = Json.parseToJsonElement(adapter.evaluate(input)).jsonObject
            assertTrue(output.toString(), output.getValue("ok").jsonPrimitive.boolean)
            return output.getValue("result").jsonObject
        }
        val cases = data.getValue("statsCases").jsonArray
        assertEquals(6, cases.size)
        for (case in cases.map { it.jsonObject }) {
            val query = case.getValue("query").jsonObject
            val input = adapter.statisticsInput(games, cups, query)
            assertEquals("native stats projection", JsonObject(stats + ("query" to query)), Json.parseToJsonElement(input))
            val actual = result(input)
            assertEquals(case.text("name"), case.getValue("expected"), actual)
            log("${case.text("name")} $actual")
        }
        val c02 = data.getValue("c02").jsonObject
        val start = startGame(c02.getValue("start").jsonObject)
        val original = GameJson.encodeToString(start)
        val operations = c02.getValue("operations").jsonArray.map { operation(it.jsonObject) }
        val first = operations.first() as Operation.Pitch
        val originalRuling = requireNotNull(first.command.playRuling)
        val badVersion = runCatching { first.command.copy(earnedRunVersion = 99) }.exceptionOrNull()
        assertTrue("Unknown versions must not enter the probe", badVersion is IllegalArgumentException)
        for (extra in listOf(
            first.command.copy(runsBattedIn = 1),
            first.command.copy(playRuling = originalRuling.copy(pitchRoute = listOf(2))),
        )) {
            val failure = runCatching {
                adapter.fourthBallInput(start, listOf(Operation.Pitch(first.id, extra)))
            }.exceptionOrNull()
            assertTrue("Lossy command projection must stop", failure is IllegalArgumentException)
        }
        val input = adapter.fourthBallInput(start, operations)
        assertEquals("native C02 projection", c02, Json.parseToJsonElement(input))
        val shared = result(input).getValue("steps").jsonArray
        val native = nativeSteps(start, operations)
        assertEquals(data.getValue("steps"), native)
        assertEquals(native, shared)
        for (step in shared) log("C02 $step")
        val malformed = Json.parseToJsonElement(adapter.evaluate("{")).jsonObject
        assertEquals(false, malformed.getValue("ok").jsonPrimitive.boolean)
        assertTrue(malformed.getValue("error").jsonPrimitive.content.isNotEmpty())
        val query = stats.getValue("query").jsonObject
        val statsInput = adapter.statisticsInput(games, cups, query)
        sample("ping", log) { adapter.ping() }
        sample("stats_project_encode", log) { adapter.statisticsInput(games, cups, query) }
        sample("stats_evaluate", log) { adapter.evaluate(statsInput) }
        sample("c02_project_encode", log) { adapter.fourthBallInput(start, operations) }
        sample("c02_evaluate", log) { adapter.evaluate(input) }
        assertEquals(originalGames, GameJson.encodeToString(games))
        assertEquals(original, GameJson.encodeToString(start))
    }
}
