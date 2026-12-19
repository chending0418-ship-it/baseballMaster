package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.serialization.json.*

class HistoryIndexTest {
    private fun games(file: String): List<JsonObject> {
        val body = Json.parseToJsonElement(fixtureText("ios-320-android-090/$file")).jsonObject
        val decoded = Base64.Default.decode(body.field("payload").jsonPrimitive.content)
        return Json.parseToJsonElement(decoded.decodeToString()).jsonObject.field("games").jsonArray.map { it.jsonObject }
    }
    private fun history(platform: String, state: JsonObject): JsonObject {
        val request = buildJsonObject {
            put("version", 1)
            put("source", platform)
            put("state", state)
        }
        val raw = request.toString()
        return Json.parseToJsonElement(HistoryIndex().evaluate(raw)).jsonObject.also {
            assertFalse(it.flag("writable"))
            assertEquals(raw, request.toString())
        }
    }

    @Test fun actualAppleOperationCanOwnSeveralEventsAndKeepsItsCorrectionChain() {
        var count = 0
        for (file in listOf("ios-e9.bmbackup", "ios-resumed.bmbackup", "ios-seasons.bmbackup", "ipad-seasons.bmbackup")) {
            for (saved in games(file)) {
                val state = saved.field("state").jsonObject
                val original = state.field("historyJournal").jsonObject
                val reply = history("apple", state)
                assertTrue(reply.flag("ok"), "$file $reply".take(120))
                val result = reply.field("result").jsonObject
                val journal = result.field("journal").jsonObject
                assertEquals(original["checkpoint"], journal["checkpoint"])
                assertEquals(original["legacyPrefix"], journal["legacyPrefix"])
                val ops = journal.field("operations").jsonArray
                assertEquals(original.field("operations").jsonArray.toList(), ops.map { it.jsonObject.field("original") })
                assertEquals(2, ops.first().jsonObject.field("eventIDs").jsonArray.size)
                assertEquals(state["playLog"], result["logs"])
                assertEquals(state["scoringEvents"], result["events"])
                assertEquals(state["correctionRevisions"] ?: JsonArray(emptyList()), result["revisions"])
                count++
            }
        }
        assertEquals(6, count)
    }

    @Test fun androidRecordsRetainUndoPositionBoundariesAndHistory() {
        var count = 0
        for (file in listOf("native-games.bmandroid", "apple-return.bmandroid", "personal-only.bmandroid")) {
            for (saved in games(file)) {
                val state = Json.parseToJsonElement(saved.field("payload").jsonPrimitive.content).jsonObject
                val reply = history("android", state)
                assertTrue(reply.flag("ok"), "$file $reply".take(120))
                val result = reply.field("result").jsonObject
                val journal = result.field("journal").jsonObject
                assertEquals(state["checkpoint"], journal["checkpoint"])
                assertEquals(state["cursor"], journal["cursor"])
                assertEquals(state["correctionBoundary"], journal["correctionBoundary"])
                assertEquals(state["incompletePrefix"], journal["legacyPrefix"])
                assertEquals(state.field("journal").jsonArray.toList(),
                    journal.field("operations").jsonArray.map { it.jsonObject.field("original") })
                assertEquals(state["entries"], result["events"])
                assertEquals(state["historyRevisions"], result["revisions"])
                count++
            }
        }
        assertEquals(5, count)
    }

    @Test fun damagedUnknownAndLegacyAppleStatesAreNeverPromotedToWritable() {
        val state = games("ios-e9.bmbackup").single().field("state").jsonObject
        val old = state.field("historyJournal").jsonObject
        fun change(key: String, value: JsonElement) = JsonObject(state +
            ("historyJournal" to JsonObject(old + (key to value))))
        val legacy = history("apple", change("legacyPrefix", JsonPrimitive(true)))
        assertTrue(legacy.field("result").jsonObject.field("journal").jsonObject.flag("legacyPrefix"))
        assertFalse(history("apple", change("version", JsonPrimitive(2))).flag("ok"))
        assertFalse(history("apple", JsonObject(state - "playLog")).flag("ok"))
        assertFalse(history("other", state).flag("ok"))
        assertFalse(history("apple", change("operations", JsonArray(List(2) {
            old.field("operations").jsonArray.first()
        }))).flag("ok"))
    }
}
