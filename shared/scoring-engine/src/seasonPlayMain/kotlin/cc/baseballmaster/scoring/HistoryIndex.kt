package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlinx.serialization.json.*

/** Read-only, after the platform has verified and opened its own backup.
 * Keep raw IDs, old command payloads, timestamps and the original checkpoint.
 * A script may contain more than one event per operation or no surviving event.
 * The index is not a writer for either backup format.
 */
class HistoryIndex {
    fun evaluate(input: String): String = try {
        require(input.length <= 32 * 1024 * 1024 && input.hasHistoryDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        request.only("version", "source", "state")
        if (request.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        val state = request.field("state").jsonObject
        val index = when (request.id("source")) {
            "apple" -> appleHistory(state)
            "android" -> androidHistory(state)
            else -> reject("UNKNOWN_SOURCE")
        }
        buildJsonObject {
            put("ok", true)
            put("writable", false)
            put("result", index)
        }.toString()
    } catch (e: ProbeRejection) {
        failure(e.code)
    } catch (_: Exception) {
        failure("INVALID_HISTORY")
    }

    private fun failure(code: String) = buildJsonObject {
        put("ok", false)
        put("writable", false)
        put("error", code)
    }.toString()
}

private fun JsonObject.rows(key: String) = this[key]?.takeUnless { it is JsonNull }?.jsonArray
    ?.map { it.jsonObject }.orEmpty()

private fun List<JsonObject>.ids() = map { it.id("id") }.toSet().also { require(it.size == size) }

private fun appleHistory(state: JsonObject): JsonObject {
    val retainedEvents = state.rows("scoringEvents")
    val events = retainedEvents.ids()
    val logs = state.rows("playLog").ids()
    val revisions = state.rows("correctionRevisions")
    revisions.ids()
    val journal = state.field("historyJournal").jsonObject
    fun mapJournal(value: JsonObject, live: Boolean): JsonObject {
        if (value.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        require(value.field("checkpoint").jsonPrimitive.content.isNotBlank())
        val operations = value.field("operations").jsonArray.map { it.jsonObject }
        operations.ids()
        val members = mutableSetOf<String>()
        val linkedLogs = mutableSetOf<String>()
        val links = operations.map { operation ->
            val version = operation["earnedRunVersion"]
            if (version != null && version != JsonNull && version.integer() != 1) reject("UNSUPPORTED_VERSION")
            val eventIDs = operation.field("eventIDs").jsonArray.map { it.identifier() }
            val logIDs = operation.field("logIDs").jsonArray.map { it.identifier() }
            require(eventIDs.all { members.add(it) } && logIDs.all { linkedLogs.add(it) })
            if (live) require(events.containsAll(eventIDs) && logs.containsAll(logIDs))
            buildJsonObject {
                put("id", operation.id("id"))
                put("eventIDs", eventIDs.strings())
                put("logIDs", logIDs.strings())
                put("original", operation)
            }
        }
        return buildJsonObject {
            put("checkpoint", value.field("checkpoint"))
            put("legacyPrefix", value.flag("legacyPrefix"))
            put("operations", JsonArray(links))
        }
    }
    revisions.forEach { mapJournal(it.field("previousJournal").jsonObject, false) }
    return buildJsonObject {
        put("journal", mapJournal(journal, true))
        put("revisions", JsonArray(revisions))
        put("events", JsonArray(retainedEvents))
        put("logs", state.field("playLog"))
    }
}

private fun androidHistory(state: JsonObject): JsonObject {
    val game = GameJson.decodeFromJsonElement<Game>(state)
    game.validate()
    game.validateRulingCopies()
    require(game.cursor in 0..game.journal.size && game.correctionBoundary in 0..game.cursor)
    val rows = state.rows("journal")
    rows.ids()
    val events = state.rows("entries").ids()
    val visible = game.journal.take(game.cursor).visibleOperationIDs()
    if (game.journal.isNotEmpty()) require(game.checkpoint != null)
    require(visible.all { it in events })
    if (!game.incompletePrefix && game.appleSourceID == null) require(visible == events)
    val versions = game.journal + game.historyRevisions.flatMap { it.previousRecords }
    if (versions.any { it.command.earnedRunVersion !in setOf(null, 1) }) reject("UNSUPPORTED_VERSION")
    return buildJsonObject {
        put("journal", buildJsonObject {
            put("checkpoint", state["checkpoint"] ?: JsonNull)
            put("legacyPrefix", game.incompletePrefix)
            put("cursor", game.cursor)
            put("correctionBoundary", game.correctionBoundary)
            put("operations", JsonArray(rows.mapIndexed { index, entry ->
                val id = entry.id("id")
                buildJsonObject {
                    put("id", id)
                    put("eventIDs", if (id in visible) listOf(id).strings() else JsonArray(emptyList()))
                    put("redo", index >= game.cursor)
                    put("original", entry)
                }
            }))
        })
        put("revisions", JsonArray(state.rows("historyRevisions")))
        put("events", JsonArray(state.rows("entries")))
    }
}

// A native revision contains its previous journal, whose operation may itself
// contain a lineup snapshot. The compact pitch API intentionally stops at 12.
internal fun String.hasHistoryDepth(): Boolean {
    var depth = 0
    var quoted = false
    var escape = false
    for (c in this) {
        when {
            escape -> escape = false
            quoted && c == '\\' -> escape = true
            c == '"' -> quoted = !quoted
            !quoted && (c == '[' || c == '{') -> if (++depth > 24) return false
            !quoted && (c == ']' || c == '}') -> if (--depth < 0) return false
        }
    }
    return !quoted && depth == 0
}
