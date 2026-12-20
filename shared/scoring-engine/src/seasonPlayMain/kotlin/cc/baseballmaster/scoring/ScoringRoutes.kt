package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlinx.serialization.json.*

/** Host-side switches can be changed offline. No opt-in means existing
 * platform behavior. Foreign and shared writes require separate qualification.
 */
class ScoringRoutes {
    fun evaluate(input: String): String = try {
        require(input.length <= 8_388_608 && input.hasBoundedDepth())
        val r = Json.parseToJsonElement(input).jsonObject
        r.only("version", "source", "gameID", "switches", "record", "new", "reader", "canWrite")
        if (r.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        val switches = r.field("switches").jsonObject
        switches.only("statistics", "shadow", "localTrial", "imports", "shared")
        fun enabled(key: String) = switches[key]?.strictBoolean() ?: false
        val source = r.id("source")
        val fresh = r.flag("new")
        val canWrite = r.flag("canWrite")
        val record = r["record"]?.jsonPrimitive?.also { require(it.isString) }?.content
        val reader = r.integer("reader")
        val available = reader == 1
        val route = when {
            source !in setOf("local", "apple", "android", "shared", "assignment") -> "protected"
            !canWrite -> "protected"
            record != null -> {
                if (fresh || !available || source != "local") reject("INCOMPATIBLE_READER")
                val game = MatchRecord.open(record)
                if (game.header.gameID != r.id("gameID")) reject("WRONG_GAME")
                game.replay()
                "kmp-local"
            }
            source != "local" -> "native"
            fresh && available && enabled("localTrial") -> "kmp-local"
            else -> "native"
        }
        buildJsonObject {
            put("ok", true)
            put("writer", route)
            put("statistics", available && enabled("statistics"))
            put("shadow", available && enabled("shadow") && route == "native" && source == "local")
            put("blocked", buildJsonArray {
                if (enabled("imports")) add("imports")
                if (enabled("shared")) add("shared")
            })
        }.toString()
    } catch (_: Exception) {
        """{"ok":false,"writer":"protected","statistics":false,"shadow":false}"""
    }

    /** A rollback is a *request for review*, never an automatic change of writer.
     * Compare the separately replayed native adapter's normalized game, including
     * every event, responsibility, original command, audit record and next state. */
    fun reviewFallback(input: String): String = try {
        require(input.length <= 32 * 1024 * 1024 && input.hasHistoryDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        request.only("version", "record", "gameID", "candidate", "confirmed")
        require(request.integer("version") == 1 && request.flag("confirmed"))
        val saved = MatchRecord.open(request.field("record").jsonPrimitive.content)
        val source = saved.replay()
        require(source.id == request.id("gameID"))
        val candidate = GameJson.decodeFromJsonElement<Game>(request.field("candidate"))
        candidate.validate()
        candidate.validateRulingCopies()
        require(candidate == source)
        """{"ok":true,"eligible":true,"preserveOriginal":true}"""
    } catch (_: Exception) {
        """{"ok":false,"eligible":false,"preserveOriginal":true}"""
    }
}
