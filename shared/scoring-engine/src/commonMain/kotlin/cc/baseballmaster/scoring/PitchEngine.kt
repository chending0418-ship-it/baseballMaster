package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlinx.serialization.json.*

/**
 * Stateless D adapter. Each call replays an isolated series. The caller replaces
 * its snapshot only on success. Neither a storage handle nor the expected results
 * enter the engine.
 */
class PitchEngine {
    fun evaluate(input: String): String {
        var index = -1
        return try {
            require(input.length <= 1_048_576 && input.hasBoundedDepth())
            val request = Json.parseToJsonElement(input).jsonObject
            request.only("version", "initial", "steps", "includeState")
            if (request.integer("version") != 1) return failure("UNSUPPORTED_VERSION", index)
            val steps = request.field("steps").jsonArray
            require(steps.size <= 128)
            val full = request["includeState"]?.let { it.strictBoolean() } ?: false
            var game = opening(request["initial"]?.jsonObject ?: buildJsonObject {})
            val events = mutableListOf<JsonObject>()
            for ((i, raw) in steps.withIndex()) {
                index = i
                val step = raw.jsonObject
                step.only("action", "command", "id", "at", "before", "revision")
                if ("revision" in step && step.integer("revision").toLong() != game.revision)
                    return failure("STALE_REVISION", i)
                val id = step.id("id")
                if (game.journal.any { it.id == id }) return failure("DUPLICATE_ID", i)
                val time = step.field("at").jsonPrimitive
                require(!time.isString)
                val at = time.long
                if (at !in 1..9_007_199_254_740_991L || at < game.updatedAt) return failure("INVALID_TIME", i)
                val command = game.submission(step).copy(at = at)
                val next = MatchEngine.apply(game, command, id)
                events += next.eventSince(game, step.optionalId("action") ?: command.kind, command, full)
                game = next
            }
            buildJsonObject {
                put("ok", true)
                put("result", game.summary(events, full))
            }.toString()
        } catch (e: ProbeRejection) {
            failure(e.code, index)
        } catch (_: Exception) {
            // Compiler-specific decode/constraint messages can contain the input.
            failure(if (index < 0) "INVALID_INPUT" else "INVALID_ACTION", index)
        }
    }

    private fun failure(code: String, index: Int) = buildJsonObject {
        put("ok", false)
        put("error", code)
        if (index >= 0) put("step", index)
        put("message", when (code) {
            "DUPLICATE_ID" -> "这次操作已经记录，请核对上一球。"
            "INVALID_TIME", "STALE_REVISION" -> "局面已更新，请回到最新一球重试。"
            "TIMING_REQUIRED" -> "请逐位确认跑者是否在第三出局前回到本垒。"
            "PENDING_DECISION" -> "请先确认本半局或比赛是否结束。"
            "PLACE_RUNNER" -> "请先放置自动跑者，或确认本半局跳过。"
            "FINAL_GAME" -> "比赛已结束，请先重新开启比赛。"
            "UNSUPPORTED_VERSION", "UNSUPPORTED_FIELD" -> "当前版本无法读取这份记录，请核对版本。"
            else -> "本次未记录，请核对球数、垒位和跑者去向。"
        })
    }.toString()
}
