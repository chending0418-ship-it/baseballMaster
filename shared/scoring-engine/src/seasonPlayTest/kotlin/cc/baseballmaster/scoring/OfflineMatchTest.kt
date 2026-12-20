package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlinx.serialization.json.*
import kotlin.test.*

class OfflineMatchTest {
    private val rows = Json.parseToJsonElement(SERIES).jsonArray.map { it.jsonObject }
    private val first = rows.first().field("request").jsonObject
    private val access = first.field("access").jsonObject
    private val engine = OfflineMatch()
    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))
    private fun evaluate(input: JsonObject, m: OfflineMatch = engine) =
        Json.parseToJsonElement(m.evaluate(input.toString())).jsonObject

    private fun submit(input: JsonObject, m: OfflineMatch = engine): JsonObject = evaluate(input, m).also {
        assertTrue(it.flag("ok"), it["error"].toString() + " " + it["operation"])
    }
    private fun JsonObject.saved() = field("record").jsonPrimitive.content
    private fun JsonObject.game() = GameJson.decodeFromJsonElement<Game>(field("state"))
    private fun JsonObject.result() = field("result").jsonObject
    private fun check(input: JsonObject, current: String?, permissions: JsonObject = access): JsonObject {
        val request = buildJsonObject {
            put("candidate", input)
            if (current != null) put("current", current)
            put("access", permissions)
        }
        return Json.parseToJsonElement(engine.checkCommit(request.toString())).jsonObject
    }

    private fun action(n: Int, name: String, fields: String = "") = Json.parseToJsonElement(
        """{"id":"r$n","at":1800000000000$n,"action":"$name"$fields}"""
    )
    private fun more(last: JsonObject, vararg steps: JsonElement, full: Boolean = false) = buildJsonObject {
        put("version", 1)
        put("gameID", first.id("gameID"))
        put("revision", last.result().integer("revision"))
        put("record", last.saved())
        put("steps", JsonArray(steps.toList()))
        put("access", access.with("allowNew", JsonPrimitive(false)))
        put("includeState", full)
    }

    @Test fun allThreeHundredPitchesCheckpointRecoveryAndAudits() {
        var record: String? = null
        var previous: JsonObject? = null
        var host = OfflineMatch()
        val trace = mutableListOf<JsonElement>()
        for (row in rows) {
            val name = row.id("name")
            if (name == "restored") host = OfflineMatch()
            val input = row.field("request").jsonObject.let { r ->
                if (record == null) r else r.with("record", JsonPrimitive(record))
            }
            val reply = submit(input, host)
            assertEquals(row["expected"], reply["result"], name)
            assertFalse(reply.flag("retry"))
            val delta = reply.field("trace").jsonArray
            trace += delta.toList()
            if (name == "restored") {
                assertEquals(previous, reply["result"])
                assertEquals(record, reply.saved())
                assertTrue(delta.isEmpty())
            }
            previous = reply.result()
            record = reply.saved()
            if (name in setOf("pitch285", "corrected", "reverted", "final")) {
                val game = submit(more(reply, full = true), host).game()
                val ball = game.journal.single { it.id == "o22" }
                assertEquals(if (name == "corrected") PitchAction.swingingStrike else PitchAction.calledStrike, ball.command.pitch)
                assertEquals(1, ball.command.earnedRunVersion)
                assertEquals(1798592400000L + 22000L, ball.command.at)
                val counts = game.pitching
                assertEquals(listOf(1, 1, 4), counts.getValue("B9").run { listOf(runs, earnedRuns, pitches) })
                assertEquals(1, game.batting.getValue("A10").runs)
                assertEquals(1, game.batting.getValue("A1").walks)
                assertEquals(1, game.batting.getValue("A4").runsBattedIn)
                if (name == "final") {
                    assertTrue(game.isFinal)
                    assertEquals(2, game.historyRevisions.size)
                    assertEquals(303, game.cursor)
                    assertEquals(300, game.totalPitches)
                    assertEquals(155, counts.getValue("B10").pitches)
                    assertEquals(141, counts.getValue("A9").pitches)
                    assertEquals(54, counts.values.sumOf { it.outsRecorded })
                    assertEquals(58, game.batting.values.sumOf { it.plateAppearances })
                    assertEquals(54, game.batting.values.sumOf { it.atBats })
                    assertEquals(54, game.batting.values.sumOf { it.strikeouts })
                    assertEquals(0, game.homeErrors + game.awayErrors + game.homeHits + game.awayHits)
                }
                assertEquals(game, submit(more(reply, full = true), OfflineMatch()).game(), name)
            }
        }
        assertEquals(305, trace.size)
        assertEquals((1..305).toList(), trace.map { it.jsonObject.integer("revision") })
        assertEquals(305, trace.distinctBy { it.jsonObject["id"] }.size)
    }

    @Test fun stoppedTrialExistingGamesAndCompatibleVersion() {
        val a = submit(first)
        val closed = access.with("allowNew", JsonPrimitive(false))
        assertEquals("NEW_DISABLED", evaluate(first.with("access", closed)).id("error"))
        assertFalse(check(a, null, closed).flag("ok"))
        assertTrue(check(a, null).flag("write"))
        val b = submit(more(a, action(1, "ball")))
        assertTrue(check(b, a.saved(), closed).flag("write"))
        val prior = MatchRecord.open(a.saved())
        val old = prior.copy(format = 2).pack()
        assertEquals("UNSUPPORTED_VERSION", evaluate(more(a).with("record", JsonPrimitive(old))).id("error"))
        val future = prior.copy(header = prior.header.copy(rulesVersion = 9))
        assertEquals("READ_ONLY", evaluate(more(a).with("record", JsonPrimitive(future.pack()))).id("error"))
        assertEquals("WRONG_GAME", evaluate(more(a).with("gameID", JsonPrimitive("unrelated"))).id("error"))
        val bridge = ScoringRoutes()
        fun route(saved: String?, new: Boolean, trial: Boolean, from: String = "local", reader: Int = 1): JsonObject {
            val input = buildJsonObject {
                put("version", 1)
                put("source", from)
                put("gameID", first.id("gameID"))
                put("new", new)
                put("reader", reader)
                put("canWrite", true)
                saved?.let { put("record", it) }
                put("switches", buildJsonObject {
                    put("statistics", false)
                    put("shadow", true)
                    put("localTrial", trial)
                    put("imports", true)
                    put("shared", true)
                })
            }
            return Json.parseToJsonElement(bridge.evaluate(input.toString())).jsonObject
        }
        assertEquals("kmp-local", route(null, true, true).id("writer"))
        assertEquals("native", route(null, true, false).id("writer"))
        assertTrue(route(null, false, true).flag("shadow"))
        assertEquals("kmp-local", route(b.saved(), false, false).id("writer"))
        assertEquals("protected", route(b.saved(), false, true, reader = 0).id("writer"))
        assertEquals("protected", route(old, false, true).id("writer"))
        assertEquals("protected", route(null, false, false, "unknown").id("writer"))
        for (source in listOf("apple", "android", "shared", "assignment")) {
            val policy = route(null, false, true, source)
            assertEquals("native", policy.id("writer"))
            assertFalse(policy.flag("shadow"))
            assertFalse(policy.flag("statistics"))
            assertEquals(2, policy.field("blocked").jsonArray.size)
        }
    }

    @Test fun failedSavePermissionChangeStalePreviewDuplicateAndSyncRetry() {
        val a = submit(first)
        val disk = a.saved()
        val input = more(a, action(1, "calledStrike"))
        val preview = submit(input.with("preview", JsonPrimitive(true)))
        assertFalse("record" in preview)
        assertFalse(check(preview, disk).flag("ok"))
        val b = submit(input)
        assertEquals(preview["result"], b["result"])
        for (changed in listOf(access.with("writer", JsonPrimitive("lineup")),
            access.with("canWrite", JsonPrimitive(false)), access.with("epoch", JsonPrimitive(2)))) {
            assertEquals("ACCESS_DENIED", check(b, disk, changed).id("error"))
        }
        // Discard the uncommitted candidate and the process. The saved version is authoritative.
        assertEquals(a["result"], submit(more(a), OfflineMatch())["result"])
        val competing = submit(more(a, action(2, "foul")))
        assertFalse(check(b, competing.saved()).flag("ok"))
        val fork = submit(more(competing, action(3, "single")))
        assertEquals("STALE_REVISION", check(fork, b.saved()).id("error"))
        val delivered = mutableSetOf<String>()
        var saved = disk
        repeat(2) {
            if (check(b, saved).flag("write")) {
                saved = b.saved()
                assertTrue(delivered.add(b.id("gameID") + "-" + b.result().integer("revision")))
            }
        }
        assertEquals(1, delivered.size)
        val duplicate = submit(input.with("record", JsonPrimitive(saved)))
        assertTrue(duplicate.flag("retry"))
        assertTrue(duplicate.field("trace").jsonArray.isEmpty())
        assertFalse(check(duplicate, saved).flag("write"))
        assertEquals(b["result"], duplicate["result"])
        assertEquals("ID_CONFLICT", evaluate(more(b, action(1, "ball"))).id("error"))
        assertEquals("STALE_REVISION", evaluate(more(b).with("revision", JsonPrimitive(0))).id("error"))
    }

    @Test fun corruptedCheckpointOrRecordAndExplicitFallback() {
        val input = submit(first.with("includeState", JsonPrimitive(true)))
        val raw = input.saved()
        val record = MatchRecord.open(raw)
        val cache = Checkpoint.capture(raw, input.game())
        assertNotNull(cache.restore(raw, record))
        val fork = assertNotNull(cache.restore(raw, record))
        fork.batting.getValue("A1").walks++
        fork.pitching.clear()
        fork.runnerPitcherIDs.clear()
        fork.home.players[0].name = "changed"
        assertEquals(input.game(), cache.restore(raw, record))
        assertNull(cache.restore(raw, record.copy(steps = record.steps.dropLast(1))))
        assertNull(cache.restore(raw + " ", record))
        assertEquals(record.replay(), input.game())
        for (damaged in listOf("", raw.dropLast(1), raw.replace("ball", "foul"), "00000000.[[")) {
            val failure = evaluate(more(input).with("record", JsonPrimitive(damaged)))
            assertFalse(failure.flag("ok"))
            assertFalse("record" in failure)
        }
        fun review(game: Game, confirm: Boolean): Boolean {
            val body = buildJsonObject {
                put("version", 1)
                put("record", raw)
                put("gameID", game.id)
                put("candidate", GameJson.encodeToJsonElement(game))
                put("confirmed", confirm)
            }
            val result = Json.parseToJsonElement(ScoringRoutes().reviewFallback(body.toString())).jsonObject
            assertTrue(result.flag("preserveOriginal"))
            return result.flag("eligible")
        }
        val recovered = record.replay()
        assertFalse(review(recovered, false))
        assertTrue(review(recovered, true))
        assertFalse(review(recovered.copy(entries = recovered.entries.dropLast(1)), true))
        assertFalse(review(recovered.copy(batting = mutableMapOf()), true))
        assertFalse(review(recovered.copy(journal = recovered.journal.reversed()), true))
    }

    @Test fun undoRedoNewBranchAndPitcherInsertionRetainAuditAndOriginalResponsibilities() {
        val a = submit(first)
        val before = submit(more(a, action(1, "undo")))
        assertEquals(3, before.result().integer("pitches"))
        val restored = submit(more(before, action(2, "redo")))
        assertEquals(4, restored.result().integer("pitches"))
        val fork = submit(more(before, action(3, "calledStrike")))
        assertEquals(1, fork.result().integer("strikes"))
        assertFalse(evaluate(more(fork, action(4, "redo"))).flag("ok"))
        assertEquals(6, MatchRecord.open(fork.saved()).steps.size)
        val extra = action(5, "insert", ""","target":"o4","replacement":"pitcher","playerID":"B10","reason":"三坏后换投"""")
        val changed = submit(more(restored, extra, full = true))
        val edited = changed.game()
        assertEquals("B10", edited.pitcher.id)
        assertEquals(1, edited.pitching.getValue("B9").walks)
        assertEquals(0, edited.pitching.getValue("B10").walks)
        assertEquals(4, edited.totalPitches)
        assertEquals(1, edited.historyRevisions.size)
        val revert = action(6, "revert", ""","reason":"撤回补记"""")
        val old = submit(more(changed, revert, full = true)).game()
        assertEquals("B9", old.pitcher.id)
        assertEquals(4, old.totalPitches)
        assertEquals(2, old.historyRevisions.size)
    }

    @Test fun invalidDownstreamPinchRunnerIsReportedWithoutOverwritingTheGame() {
        val base = submit(first)
        val substitutions = rows[1].field("request").jsonObject.with("record", JsonPrimitive(base.saved()))
        val saved = submit(substitutions)
        val correction = action(1, "correct", ""","target":"o4","replacement":"calledStrike","reason":"试改好球"""")
        val failure = evaluate(more(saved, correction))
        assertEquals("STEP_CONFLICT", failure.id("error"))
        assertEquals("o6", failure.id("operation"))
        assertEquals(saved["result"], submit(more(saved), OfflineMatch())["result"])
    }

    @Test fun segmentedAndColdReplaysRetainClockAndRecordingMethodAcrossUndo() {
        val a = submit(first)
        val pause = action(1, "command", ""","command":{"kind":"clock","text":"pause"}""")
        val method = action(2, "method", ""","method":"situation"""")
        val follow = listOf(pause, method, action(3, "calledStrike"), action(4, "undo"), action(5, "redo"))
        val full = submit(more(a, *follow.toTypedArray(), full = true))
        val split = follow.fold(a) { current, step -> submit(more(current, step)) }
        assertEquals(full.saved(), split.saved())
        val reloaded = submit(more(split, full = true), OfflineMatch()).game()
        assertEquals(full.game(), reloaded)
        assertEquals("situation", reloaded.rules.recordingMethod)
        assertNull(reloaded.clockRunningSince)
        assertEquals(1, reloaded.strikes)
    }
}
