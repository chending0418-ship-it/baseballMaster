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
