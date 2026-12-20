package cc.baseballmaster.scoring.rules

import kotlinx.serialization.json.*
import kotlin.test.*

/** These Swift XCTest snapshots predate earnedRunVersion. Do not reprice old commands. */
class FrozenRuleParityTest {
    private fun json(path: String) = GameJson.parseToJsonElement(fixtureText(path)).jsonObject

    private fun references(group: String, count: Int, states: Int, run: (String, JsonObject) -> Unit) {
        val folder = if (group == "pitch") "android-parity" else "android-parity/$group"
        val files = json("$folder/manifest.json").getValue("files").jsonArray
        assertEquals(count, files.size, group)
        val names = mutableSetOf<String>()
        var total = 0
        for (item in files) {
            val file = item.jsonObject
            val name = file.getValue("path").jsonPrimitive.content
            assertTrue(names.add(name), name)
            val fixture = json("$folder/$name")
            assertEquals(file["mode"], fixture["mode"], name)
            val size = fixture.getValue("steps").jsonArray.size
            assertEquals(file.getValue("steps").jsonPrimitive.int, size, name)
            total += size + 1
            run(name, fixture)
        }
        assertEquals(states, total, group)
    }

    private fun state(game: Game, withHistory: Boolean): JsonObject {
        val source = GameJson.encodeToJsonElement(game).jsonObject
        val keys = listOf(
            "inning", "isTop", "balls", "strikes", "outs", "homeBatterIndex", "awayBatterIndex",
            "appearancePitches", "extraFoulUsed", "bases", "homeRuns", "awayRuns", "homeRunsByInning",
            "awayRunsByInning", "homeHits", "awayHits", "homeErrors", "awayErrors", "homeOrder", "awayOrder",
            "isFinal", "pendingDecision", "halfEndedAwaitingDecision", "walkResponsiblePitcherID",
            "strikeoutResponsibleBatterID",
        )
        return buildJsonObject {
            keys.forEach { put(it, source.getValue(it)) }
            put("pitcherID", game.pitcher.id)
            for (key in listOf("batting", "pitching", "fielding")) {
                put(key, JsonObject(source.getValue(key).jsonObject.filterValues { line ->
                    line.jsonObject.values.any { it.jsonPrimitive.int != 0 }
                }))
            }
            val active = game.bases.filterNotNull().toSet()
            put("runnerPitcherIDs", JsonObject(game.runnerPitcherIDs
                .filterKeys { it in active }.mapValues { JsonPrimitive(it.value) }))
            fun activeIDs(ids: Set<String>) = JsonArray(ids.filter { it in active }.sorted().map(::JsonPrimitive))
            put("unearnedRunnerIDs", activeIDs(game.unearnedRunnerIDs))
            put("automaticRunnerIDs", activeIDs(game.automaticRunnerIDs))
            if (withHistory) {
                put("statisticsIncomplete", game.statisticsIncomplete)
                put("correctionCount", game.historyRevisions.size)
                put("clockRunning", game.clockRunningSince != null)
            }
        }
    }

    private fun history(game: Game, input: JsonObject, kind: String): Game {
        var draft = History.draft(game)
        fun insert(item: JsonObject) {
            val index = item.getValue("index").jsonPrimitive.int
            val command = GameJson.decodeFromJsonElement<Command>(item.getValue("insert"))
            draft = History.insert(game, draft, index, command).copy(reason = "补记")
        }
        when (kind) {
            "historyInsert" -> insert(input)
            "historyInsertMany" -> input.getValue("insertions").jsonArray.forEach { insert(it.jsonObject) }
            "historyRevert" -> draft = History.revertingDraft(game)
            "historyAmend" -> {
                val at = input.getValue("index").jsonPrimitive.int
                val records = draft.records.toMutableList()
                val old = records[at]
                records[at] = old.copy(
                    edited = true,
                    additionalErrors = input["errors"]?.let {
                        GameJson.decodeFromJsonElement<List<ErrorCredit>>(it)
                    } ?: old.additionalErrors,
                    statisticsRuling = input["ruling"]?.let {
                        GameJson.decodeFromJsonElement<StatisticsRuling>(it)
                    } ?: old.statisticsRuling,
                )
                draft = draft.copy(records = records, reason = "人工复核")
            }
            else -> error("Unexpected correction $kind")
        }
        return History.commit(game, draft)
    }

    private fun replay(game: Game, input: JsonObject, group: String, name: String, step: Int): Game {
        val kind = input.getValue("kind").jsonPrimitive.content
        if (kind == "undo") return MatchEngine.undo(game)
        if (kind == "redo") return MatchEngine.redo(game)
        if (kind.startsWith("history")) return history(game, input, kind)
        var command = GameJson.decodeFromJsonElement<Command>(input).copy(at = step * 1_000L)
        if (kind == "review") command = command.copy(eventID = game.entries[command.position!!].id)
        fun apply(c: Command) = MatchEngine.apply(game, c, "$name-$step", preserveVersion = true)
        val next = apply(command)
        // Android's catalog tests omit the moves. Check both explicit moves and engine suggestions.
        if (group == "catalog" && kind in listOf("runner", "violation") && command.decisions != null) {
            val suggested = apply(command.copy(decisions = null))
            assertEquals(state(next, false), state(suggested, false), "$name $step $kind default decision")
        }
        if (kind == "review") assertEquals(next.batting, MatchEngine.redo(MatchEngine.undo(next)).batting)
        return next
    }

    private fun scoring(group: String, count: Int, states: Int) = references(group, count, states) { name, data ->
        var game = GameJson.decodeFromJsonElement<Game>(data.getValue("initialGame"))
        compareStep(group, name, 0, data.getValue("initial").jsonObject, state(game, false))
        data.getValue("steps").jsonArray.forEachIndexed { i, element ->
            val step = element.jsonObject
            val input = step.getValue("command").jsonObject
            val expected = step.getValue("expected").jsonObject
            game = replay(game, input, group, name, i + 1)
            val loaded = GameJson.decodeFromString<Game>(GameJson.encodeToString(game))
            assertEquals(game, loaded, "$name $i JSON round trip")
            game = loaded
            compareStep(group, name, i + 1, expected, state(game, "correctionCount" in expected))
            if (group == "history" && game.historyRevisions.isNotEmpty()) {
                // A round trip alone cannot catch a stale lineup in the stored journal.
                val again = History.run(game, game.journal, game.cursor, strict = true, preserveVersion = true)
                val replayed = assertNotNull(again.game, "$name $i ${again.conflict}")
                assertEquals(state(game, true), state(replayed, true), "$name $i second replay")
                assertEquals(game.homePositions, replayed.homePositions)
                assertEquals(game.awayPositions, replayed.awayPositions)
            }
        }
    }

    @Test fun officialStats() = scoring("scoring", 30, 179)
    @Test fun correctionsAndInterruptions() = scoring("history", 6, 30)
    @Test fun otherRules() = scoring("remaining", 5, 33)
    @Test fun runnersAndViolations() = scoring("catalog", 68, 356)

    private fun pitchGame(mode: GameMode): Game {
        val count = if (mode == GameMode.slowPitch) 10 else 9
        fun team(id: String) = Team(id, id, (0 until count).map { Player("$id-$it", "球员${it + 1}", "${it + 1}") })
        return Game("fixture", team("home"), team("away"), Rules(mode))
    }

    private fun pitchState(game: Game) = buildJsonObject {
        put("balls", game.balls)
        put("strikes", game.strikes)
        put("outs", game.outs)
        put("inning", game.inning)
        put("isTop", game.isTop)
        put("batterIndex", game.batterIndex)
        put("appearancePitches", game.appearancePitches)
        put("extraFoulUsed", game.extraFoulUsed)
        putJsonArray("bases") {
            game.bases.forEach { id -> add(game.battingTeam.players.indexOfFirst { it.id == id }) }
        }
    }

    @Test fun everyPitchInAllThreeModes() = references("pitch", 3, 27) { name, data ->
        var game = pitchGame(GameMode.valueOf(data.getValue("mode").jsonPrimitive.content))
        compareStep("pitch", name, 0, data.getValue("initial").jsonObject, pitchState(game))
        data.getValue("steps").jsonArray.forEachIndexed { i, element ->
            val step = element.jsonObject
            val action = PitchAction.valueOf(step.getValue("action").jsonPrimitive.content)
            game = playCommand(game, Command("pitch", pitch = action), preserveVersion = true)
            assertEquals(game, GameJson.decodeFromString<Game>(GameJson.encodeToString(game)))
            compareStep("pitch", name, i + 1, step.getValue("expected").jsonObject, pitchState(game))
        }
    }

    @Test fun thirdOutResetsCountsAndPreservesBothOrders() {
        var game = pitchGame(GameMode.standard)
        repeat(9) { game = playCommand(game, Command("pitch", pitch = PitchAction.calledStrike)) }
        assertFalse(game.isTop)
        assertEquals(1, game.inning)
        assertEquals(0, game.outs)
        assertEquals(3, game.awayBatterIndex)
        assertEquals(0, game.homeBatterIndex)
        assertEquals(listOf(null, null, null), game.bases)
    }

    /** Android 0.9.0 synthetic same-play snapshots have their own compact wire shape. */
    @Test fun samePlayOriginalAndFinalDecisions() {
        val data = json("ios-320-android-090/same-play-cases.json")
        val home = GameJson.decodeFromJsonElement<Team>(data.getValue("home"))
        val away = GameJson.decodeFromJsonElement<Team>(data.getValue("away"))
        val compact = Json { encodeDefaults = false }
        val cases = data.getValue("cases").jsonArray
        assertEquals(10, cases.size)
        for (element in cases) {
            val row = element.jsonObject
            val name = row.getValue("case").jsonPrimitive.content
            var before = starterGame("same-play", home, away, Rules(), away.id)
            for (setup in row.getValue("setup").jsonArray) {
                before = playCommand(before, GameJson.decodeFromJsonElement<Command>(setup))
            }
            assertEquals(row.getValue("batterID").jsonPrimitive.content, before.batter.id, name)
            compareStep("same", name, 0, row.getValue("before").jsonObject,
                compact.encodeToJsonElement(before.situation()).jsonObject)
            val command = GameJson.decodeFromJsonElement<Command>(row.getValue("command"))
            val result = playCommand(before, command)
            val recorded = result.journal.last().command
            val event = result.entries.last()
            assertEquals(command.decisions, recorded.decisions, name)
            assertEquals(command.followUps, recorded.followUps, name)
            assertEquals(recorded.followUps, event.followUps, name)
            assertEquals(recorded.finalDecisions(), event.decisions, name)
            assertEquals(before.cursor + 1, result.cursor)
            val reloaded = GameJson.decodeFromString<Game>(GameJson.encodeToString(result))
            val undo = MatchEngine.undo(reloaded)
            assertEquals(before.situation(), undo.situation(), name)
            val game = MatchEngine.redo(undo)
            assertEquals(result.entries, game.entries, name)
            assertEquals(result.journal, game.journal, name)
            assertEquals(result.situation(), game.situation(), name)
            assertEquals(result.batting, game.batting, name)
            assertEquals(result.pitching, game.pitching, name)
            assertEquals(result.reportFielding, game.reportFielding, name)
            fun rbi(g: Game) = g.batting.values.sumOf { it.runsBattedIn }
            val actual = buildJsonObject {
                put("after", compact.encodeToJsonElement(game.situation()))
                put("pitchDelta", game.totalPitches - before.totalPitches)
                put("runDelta", game.awayRuns - before.awayRuns)
                put("errorDelta", game.homeErrors - before.homeErrors)
                put("hitDelta", game.awayHits - before.awayHits)
                put("rbiDelta", rbi(game) - rbi(before))
                put("defense", compact.encodeToJsonElement(game.reportFielding))
                put("pitching", compact.encodeToJsonElement(game.pitching))
                put("batting", compact.encodeToJsonElement(game.batting))
                put("finalDecisions", compact.encodeToJsonElement(game.entries.last().decisions))
                put("text", game.entries.last().text)
            }
            compareStep("same", name, 1, row.getValue("expected").jsonObject, actual)
        }
    }
}
