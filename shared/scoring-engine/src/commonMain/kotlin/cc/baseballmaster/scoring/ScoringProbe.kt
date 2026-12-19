package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

/**
 * Single stateless entry point for the opt-in A+B probes. No storage, callbacks, clock,
 * database objects or live service references cross the boundary. The input is synthetic.
 */
class ScoringProbe {
    fun ping(): String = "scoring-ab/1"

    fun evaluate(input: String): String = try {
        require(input.length <= 1_048_576 && input.hasBoundedDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        if (request.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        val result = when (request.id("kind")) {
            "stats" -> statistics(request)
            "c02" -> replayFourthBall(request)
            else -> reject("UNSUPPORTED_KIND")
        }
        buildJsonObject {
            put("ok", true)
            put("result", result)
        }.toString()
    } catch (error: ProbeRejection) {
        failure(error.code)
    } catch (_: IllegalArgumentException) {
        // Includes JSON parsing and type failures. Never echo data into error messages.
        failure("INVALID_INPUT")
    } catch (_: IllegalStateException) {
        failure("INVALID_INPUT")
    }

    private fun failure(code: String) = buildJsonObject {
        put("ok", false)
        put("error", code)
    }.toString()
}

// Keep pathological nesting away from the platform parsers, including Kotlin/Native.
// The JSON parser itself checks bracket matching, quoting and escapes.
internal fun String.hasBoundedDepth(): Boolean {
    var quoted = false
    var escaped = false
    var depth = 0
    for (c in this) {
        if (escaped) escaped = false
        else if (quoted && c == '\\') escaped = true
        else if (c == '"') quoted = !quoted
        else if (!quoted && (c == '{' || c == '[')) {
            if (++depth > 12) return false
        } else if (!quoted && (c == '}' || c == ']')) {
            if (--depth < 0) return false
        }
    }
    return depth == 0
}

internal class ProbeRejection(val code: String) : IllegalArgumentException(code)
internal fun reject(code: String): Nothing = throw ProbeRejection(code)

internal fun JsonObject.only(vararg fields: String) {
    if (keys.any { it !in fields }) reject("UNSUPPORTED_FIELD")
}
internal fun JsonObject.field(key: String): JsonElement = requireNotNull(this[key])
internal fun JsonElement.identifier(): String = jsonPrimitive.run {
    require(isString && content.isNotBlank() && content.length <= 128)
    content
}
internal fun JsonObject.id(key: String) = field(key).identifier()
internal fun JsonObject.optionalId(key: String) = this[key]?.identifier()
internal fun JsonElement.integer(): Int = jsonPrimitive.run {
    require(!isString)
    requireNotNull(intOrNull)
}
internal fun JsonObject.integer(key: String) = field(key).integer()
