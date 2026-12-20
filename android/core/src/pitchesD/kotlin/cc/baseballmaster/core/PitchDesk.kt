package cc.baseballmaster.core

import cc.baseballmaster.scoring.PitchEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class DeskOpening(val inning: Int, val innings: Int, val top: Boolean, val outs: Int, val balls: Int,
    val strikes: Int, val bases: List<Int>, val batter: Int, val awayRuns: Int, val homeRuns: Int)

enum class PitchLesson(val title: String, val opening: DeskOpening) {
    loaded("满垒三坏", DeskOpening(3, 6, true, 1, 3, 1, listOf(1,2,3), 4, 1, 2)),
    timing("第三出局", DeskOpening(5, 6, true, 2, 0, 1, listOf(1,2,3), 4, 2, 2)),
    walkoff("再见安打", DeskOpening(6, 6, false, 1, 1, 1, listOf(0,2,3), 4, 3, 3)),
}

@Serializable
data class DeskStep(val id: String, val at: Long, val action: String, val before: List<Int>? = null)

@Serializable
data class DeskFrame(
    val inning: Int, val top: Boolean, val outs: Int, val balls: Int, val strikes: Int,
    val bases: List<Int>, val batter: Int, val awayRuns: Int, val homeRuns: Int,
    val pitches: Int, val rbi: Int, val walks: Int, val wildPitches: Int, val passedBalls: Int,
    val pending: String, val final: Boolean, val revision: Int, val lastRuns: Int,
) {
    init { require(bases.size == 3) }
    val fourthBall get() = balls == 3 && bases.all { it != 0 }
    val timingPlay get() = outs == 2 && bases.all { it != 0 }
}

/** Every score, decision and undo is a replay. Invalid replays never mutate the active revision. */
object PitchReplay {
    private val wire = Json { ignoreUnknownKeys = true }

    fun evaluate(request: JsonObject): JsonObject {
        val raw = Json.parseToJsonElement(PitchEngine().evaluate(request.toString())).jsonObject
        require(raw.getValue("ok").jsonPrimitive.boolean) {
            raw["message"]?.jsonPrimitive?.contentOrNull ?: "这次记录无法应用，请核对局面。"
        }
        return raw.getValue("result").jsonObject
    }

    fun frame(lesson: PitchLesson, steps: List<DeskStep>): DeskFrame {
        val request = buildJsonObject {
            put("version", 1)
            put("initial", JsonObject(Json.encodeToJsonElement(lesson.opening).jsonObject + ("mode" to JsonPrimitive("standard"))))
            put("steps", Json.encodeToJsonElement(steps))
        }
        return wire.decodeFromJsonElement(evaluate(request))
    }
}

/**
 * Immutable, in-memory revision cursor. A correction replaces the same command ID and timestamp.
 * Edits retain the original count so another correction can always offer the legal choices.
 */
class PitchDesk private constructor(
    val lesson: PitchLesson,
    val steps: List<DeskStep>,
    val frame: DeskFrame,
    private val changes: List<Change>,
    private val cursor: Int,
    private val next: Int,
) {
    private data class Change(val original: DeskStep?, val replacement: DeskStep, val start: DeskFrame)
    private val last get() = changes.getOrNull(cursor - 1)
    val previous get() = last?.start
    val canUndo get() = cursor > 0
    val canRedo get() = cursor < changes.size
    val corrected get() = last?.original != null
    val canCorrect get() = steps.lastOrNull()?.action?.let { it !in setOf("confirm", "reopen") } == true

    companion object {
        fun start(lesson: PitchLesson) = PitchDesk(lesson, emptyList(), PitchReplay.frame(lesson, emptyList()), emptyList(), 0, 1)
    }

    fun record(action: String, before: List<Int>? = null, correct: Boolean = false): PitchDesk {
        val prior = if (correct) {
            require(canCorrect) { "请先选择要改判的投球。" }
            steps.last()
        } else null
        val step = if (prior == null) DeskStep("op$next", next * 1000L, action, before)
            else prior.copy(action = action, before = before)
        require(prior != step) { "选择与原记录相同，未做修改。" }
        val updated = if (correct) steps.dropLast(1) + step else steps + step
        val change = Change(prior, step, if (correct) requireNotNull(previous) else frame)
        return PitchDesk(lesson, updated, PitchReplay.frame(lesson, updated), changes.take(cursor) + change,
            cursor + 1, if (correct) next else next + 1)
    }

    fun undo(): PitchDesk {
        val change = requireNotNull(last) { "没有可撤回的记录。" }
        val updated = steps.dropLast(1) + listOfNotNull(change.original)
        return PitchDesk(lesson, updated, PitchReplay.frame(lesson, updated), changes, cursor - 1, next)
    }

    fun redo(): PitchDesk {
        val change = requireNotNull(changes.getOrNull(cursor)) { "没有可重做的记录。" }
        val base = if (change.original == null) steps else steps.dropLast(1)
        val updated = base + change.replacement
        return PitchDesk(lesson, updated, PitchReplay.frame(lesson, updated), changes, cursor + 1, next)
    }
}
