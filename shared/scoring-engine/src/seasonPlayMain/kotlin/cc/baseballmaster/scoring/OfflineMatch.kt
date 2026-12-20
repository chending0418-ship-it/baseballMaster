package cc.baseballmaster.scoring

import cc.baseballmaster.scoring.rules.*
import kotlinx.serialization.json.*

/**
 * Offline, single-writer candidate for internal games. One instance per
 * serialized scoring task. Only the host can commit a returned record.
 * Recreating the instance forces a complete replay from the original opening.
 */
class OfflineMatch {
    private var checkpoint: Checkpoint? = null

    fun evaluate(input: String): String = try {
        require(input.length <= 8_388_608 && input.hasBoundedDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        request.only("gameID", "version", "opening", "access", "revision", "record", "steps", "preview", "includeState")
        if (request.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        val id = request.id("gameID")
        val access = request.field("access").jsonObject
        access.only("writer", "epoch", "allowNew", "canWrite")
        val epoch = access.integer("epoch")
        if (access.id("writer") != "scorer" || epoch < 1 || !access.flag("canWrite")) reject("ACCESS_DENIED")
        val saved = request["record"]?.jsonPrimitive?.also { require(it.isString) }?.content
        val record = if (saved == null) {
            if (!access.flag("allowNew")) reject("NEW_DISABLED")
            MatchRecord(1, Json.decodeFromJsonElement<MatchHeader>(request.field("opening")), emptyList())
        } else MatchRecord.open(saved)
        if (record.header.gameID != id) reject("WRONG_GAME")
        if (saved != null && "opening" in request && Json.decodeFromJsonElement<MatchHeader>(
                request.field("opening")) != record.header) reject("OPENING_CHANGED")
        val steps = request.field("steps").jsonArray.map { it.jsonObject }
        val base = request.integer("revision")
        require(steps.size <= 512 && base >= 0)
        val previous = record.steps
        val duplicates = previous.associateBy { it.id("id") }
        if (steps.any { s -> duplicates[s.id("id")]?.let { it != s } == true }) reject("ID_CONFLICT")
        val retry = steps.isNotEmpty() && base < previous.size && base + steps.size <= previous.size &&
            previous.subList(base, base + steps.size) == steps
        if (base != previous.size && !retry) reject("STALE_REVISION")
        if (saved != null && "opening" in request && !retry) reject("OPENING_CHANGED")
        val candidate = if (retry) record else record.copy(steps = previous + steps)
        require(candidate.steps.size <= 4096)
        val start = saved?.let { checkpoint?.restore(it, record) } ?: record.header.initial()
        val trace = mutableListOf<JsonObject>()
        val state = candidate.replay(start, previous.size) { trace += it }
        val preview = request["preview"]?.strictBoolean() ?: false
        val packed = if (retry || steps.isEmpty() && saved != null) requireNotNull(saved) else candidate.pack()
        require(packed.length <= 4_194_304)
        if (!preview) checkpoint = Checkpoint.capture(packed, state)
        buildJsonObject {
            put("ok", true)
            if (!preview) put("record", packed)
            put("trace", JsonArray(trace))
            put("result", state.frame())
            put("gameID", id)
            put("baseRevision", previous.size)
            put("accessEpoch", epoch)
            put("preview", preview)
            put("retry", retry)
            if (request["includeState"]?.strictBoolean() == true) put("state", GameJson.encodeToJsonElement(state))
        }.toString()
    } catch (error: StepConflict) {
        failure("STEP_CONFLICT", error.operation)
    } catch (error: ProbeRejection) {
        failure(error.code)
    } catch (_: Exception) {
        failure("INVALID_RECORD")
    }

    /** Call inside the host's write transaction after re-reading its document
     * and permission generation. No writes, broadcasts or storage calls here. */
    fun checkCommit(input: String): String = try {
        require(input.length <= 16_777_216 && input.hasHistoryDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        request.only("current", "candidate", "access")
        val access = request.field("access").jsonObject
        val candidate = request.field("candidate").jsonObject
        require(candidate.flag("ok") && !candidate.flag("preview"))
        if (!access.flag("canWrite") || access.id("writer") != "scorer" ||
            access.integer("epoch") != candidate.integer("accessEpoch")) reject("ACCESS_DENIED")
        val current = request["current"]?.jsonPrimitive?.also { require(it.isString) }?.content
        val next = candidate.field("record").jsonPrimitive.content
        val record = MatchRecord.open(next)
        require(record.header.gameID == candidate.id("gameID"))
        val base = candidate.integer("baseRevision")
        val same = current == next
        if (!same) {
            if (candidate.flag("retry")) reject("STALE_REVISION")
            if (current == null) {
                if (base != 0 || !access.flag("allowNew")) reject("NEW_DISABLED")
            } else {
                val stored = MatchRecord.open(current)
                if (stored.steps.size != base || stored.header != record.header ||
                    stored.steps != record.steps.take(base) || record.steps.size <= base) reject("STALE_REVISION")
            }
            val checked = checkpoint?.restore(next, record) ?: record.replay()
            require(checked.frame() == candidate["result"])
        }
        buildJsonObject {
            put("ok", true)
            put("write", !same)
        }.toString()
    } catch (e: ProbeRejection) {
        failure(e.code)
    } catch (_: Exception) {
        failure("INVALID_RECORD")
    }

    private fun failure(code: String, step: String? = null) = buildJsonObject {
        put("ok", false)
        put("error", code)
        step?.let { put("operation", it) }
        put("message", when (code) {
            "ACCESS_DENIED" -> "记分权已变更，请刷新比赛。"
            "NEW_DISABLED" -> "新比赛试用已关闭，请按原方式开赛。"
            "STALE_REVISION", "ID_CONFLICT", "OPENING_CHANGED" -> "记录已变化，请刷新后核对上一球。"
            "STEP_CONFLICT" -> "后续局面与本次操作不符，请核对记录。"
            else -> "未写入本次操作。请保留原件，使用兼容版本恢复。"
        })
    }.toString()
}

/** Never load a game cache from a caller. Reopening an exact, previously
 * computed record can reuse its validated state. A fork owns its changing
 * totals; event/history lists and rules are immutable and replaced on edits.
 * Avoid encoding and decoding 1.6 MiB of derived state on every late pitch.
 */
internal class Checkpoint private constructor(
    private val record: String,
    private val snapshot: Game,
) {
    fun restore(saved: String, source: MatchRecord): Game? {
        if (record != saved || snapshot.id != source.header.gameID ||
            snapshot.revision != source.steps.size.toLong()) return null
        return snapshot.copy(
            home = snapshot.home.copy(players = snapshot.home.players.map { it.copy() }),
            away = snapshot.away.copy(players = snapshot.away.players.map { it.copy() }),
            batting = snapshot.batting.mapValuesTo(mutableMapOf()) { it.value.copy() },
            pitching = snapshot.pitching.mapValuesTo(mutableMapOf()) { it.value.copy() },
            fielding = snapshot.fielding.mapValuesTo(mutableMapOf()) { it.value.copy() },
            runnerPitcherIDs = snapshot.runnerPitcherIDs.toMutableMap(),
            pitcherInnings = snapshot.pitcherInnings.toMutableMap(),
        )
    }

    companion object {
        fun capture(record: String, game: Game): Checkpoint {
            game.validate()
            game.validateRulingCopies()
            return Checkpoint(record, game)
        }
    }
}
