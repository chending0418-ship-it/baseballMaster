package cc.baseballmaster.core

import cc.baseballmaster.scoring.OfflineMatch
import cc.baseballmaster.scoring.ScoringRoutes
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/**
 * The original Android Session reads the same checkpoint and operation journal.
 * It has no repository or publication hook, and never adds its totals to the KMP record.
 */
class NativeTrialReplayTest {
    @Test fun replayAndCheckFallbackBeforeEveryOfflineCommit() {
        val cases = File(System.getProperty("relations.fixtures")).parentFile.resolve("season-play/series.json")
        val engine = OfflineMatch()
        var current: String? = null
        var observations = 0
        var compared = 0
        var corrections = 0
        for (item in Json.parseToJsonElement(cases.readText()).jsonArray) {
            val sample = item.jsonObject
            val name = sample.getValue("name").jsonPrimitive.content
            val request = buildJsonObject {
                sample.getValue("request").jsonObject.forEach { (key,value) -> put(key,value) }
                current?.let { put("record", it) }
                put("includeState",true)
            }
            val response = Json.parseToJsonElement(engine.evaluate(request.toString())).jsonObject
            assertTrue("$name ${response["error"]}",response.getValue("ok").jsonPrimitive.boolean)
            val next = response.getValue("record").jsonPrimitive.content
            val shared = GameJson.decodeFromJsonElement<Game>(response.getValue("state"))
            val original = GameJson.encodeToJsonElement(shared)
            val replay = History.run(shared,shared.journal,shared.cursor,strict=true,preserveVersion=true) { frame ->
                observations++
                assertEquals("$name pitches",frame.totalPitches,frame.pitching.values.sumOf { it.pitches })
                assertEquals("$name runs",frame.homeRuns+frame.awayRuns,frame.batting.values.sumOf { it.runs })
                assertEquals("$name charged",frame.homeRuns+frame.awayRuns,frame.pitching.values.sumOf { it.runs })
            }
            assertTrue("$name conflict=${replay.conflictID} ${replay.conflict}",replay.canSave)
            // History.run stages a new revision. Compare at the revision and timestamp of its actual source.
            val native = requireNotNull(replay.game).copy(revision=shared.revision,updatedAt=shared.updatedAt)
            val candidate = GameJson.encodeToJsonElement(native).jsonObject
            assertEquals("$name source unchanged",original,GameJson.encodeToJsonElement(shared))
            val fields = original.jsonObject.keys + candidate.keys
            assertEquals("$name replay differences",emptyList<String>(),fields.filter { original.jsonObject[it] != candidate[it] })
            assertEquals("$name events",shared.entries,native.entries)
            assertEquals("$name active",shared.journal,native.journal)
            assertEquals("$name pitching",shared.pitching,native.pitching)
            assertEquals("$name batting",shared.batting,native.batting)
            assertEquals("$name fielding",shared.reportFielding,native.reportFielding)
            if (name in setOf("corrected","reverted","final")) {
                assertTrue(native.historyRevisions.isNotEmpty())
                corrections = maxOf(corrections,native.historyRevisions.size)
            }
            if (name == "final") {
                assertEquals(1,native.pitching.getValue("B9").runs)
                assertEquals(0,native.pitching.getValue("B10").runs)
                assertEquals(1,native.batting.getValue("A10").runs)
                assertEquals(300,native.totalPitches)
                fun fallback(confirmed: Boolean, data: JsonObject): Boolean {
                    val check = buildJsonObject {
                        put("version",1); put("gameID",native.id); put("record",next)
                        put("candidate",data); put("confirmed",confirmed)
                    }
                    val answer = Json.parseToJsonElement(ScoringRoutes().reviewFallback(check.toString())).jsonObject
                    assertTrue(answer.getValue("preserveOriginal").jsonPrimitive.boolean)
                    return answer.getValue("eligible").jsonPrimitive.boolean
                }
                assertFalse(fallback(false,candidate))
                assertFalse(fallback(true,JsonObject(candidate + ("revision" to JsonPrimitive(native.revision-1)))))
                assertTrue(fallback(true,candidate))
            }
            current = next
            compared++
        }
        assertEquals(13,compared)
        assertEquals(2,corrections)
        println("BM_NATIVE_REPLAY stages=$compared visits=$observations audits=$corrections inherited=B9 run=A10 fallback=reviewed")
    }
}
