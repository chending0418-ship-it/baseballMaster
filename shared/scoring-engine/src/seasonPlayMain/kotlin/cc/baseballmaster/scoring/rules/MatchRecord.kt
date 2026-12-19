package cc.baseballmaster.scoring.rules

import cc.baseballmaster.scoring.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Offline trial only. The primary history is the ordered, append-only list of
 * original actions, including edits. The current journal is a derived branch. */
@Serializable
internal data class MatchHeader(
    val gameID: String,
    val source: String,
    val route: String,
    val rulesVersion: Int,
    val createdAt: Long,
    val away: List<String>,
    val home: List<String>,
    val positions: List<Int>,
    val rules: Rules,
) {
    fun initial(): Game {
        if (source != "local" || route != "kmp-local" || rulesVersion != 1) reject("READ_ONLY")
        require(gameID.isNotBlank() && gameID.length <= 128 && createdAt in 1..MAX_TIME)
        val n = rules.fielders
        require(positions.sorted() == (1..n).toList())
        require(!rules.dhEnabled && !rules.twoWayPlayer)
        require(away.size in n..99 && home.size in n..99)
        val ids = home + away
        require(ids.distinct().size == ids.size && ids.all { it.isNotBlank() && it.length <= 128 })
        fun roster(side: String, ids: List<String>) = Team(side, side, ids.mapIndexed { i, id ->
            Player(id, id, (i + 1).toString(), position = positions.getOrElse(i) { 0 })
        })
        val game = MatchFactory.create(gameID, roster("home", home), roster("away", away), rules,
            ourTeamID = "away", createdAt = createdAt)
        return game.copy(
            homePositions = positions.zip(home).toMap(), awayPositions = positions.zip(away).toMap(),
            homePitcherID = home[positions.indexOf(1)], awayPitcherID = away[positions.indexOf(1)],
            updatedAt = createdAt,
        ).also { it.validate(); Participation.validateStartingLineups(it) }
    }
}

internal const val MAX_TIME = 9_007_199_254_740_991L

/** Check accidental corruption separately from authorization. Never use a
 * checksum, an incoming file, or a route value as proof of write access. */
internal fun String.recordCheck(): String {
    var value = 2166136261u
    for (b in encodeToByteArray()) value = (value xor b.toUByte().toUInt()) * 16777619u
    return value.toString(16).padStart(8, '0')
}

@Serializable
internal data class MatchRecord(val format: Int, val header: MatchHeader, val steps: List<JsonObject>) {
    fun pack(): String {
        val payload = Json.encodeToString(this)
        return payload.recordCheck() + "." + payload
    }

    companion object {
        fun open(text: String): MatchRecord {
            if (text.length !in 12..4_194_304 || text[8] != '.') reject("DAMAGED_RECORD")
            val payload = text.substring(9)
            if (payload.recordCheck() != text.take(8) || !payload.hasBoundedDepth()) reject("DAMAGED_RECORD")
            val record = Json.decodeFromString<MatchRecord>(payload)
            if (record.format != 1) reject("UNSUPPORTED_VERSION")
            return record
        }
    }
}

internal fun Game.frame() = buildJsonObject {
    put("revision", revision)
    put("pitches", totalPitches)
    put("inning", inning)
    put("top", isTop)
    put("outs", outs)
    put("balls", balls)
    put("strikes", strikes)
    put("batter", batter.id)
    put("pitcher", pitcher.id)
    put("bases", bases.map { it.orEmpty() }.strings())
    put("awayRuns", awayRuns)
    put("homeRuns", homeRuns)
    put("pending", pendingDecision.orEmpty())
    put("final", isFinal)
    put("pitchCounts", buildJsonObject {
        for ((id, line) in pitching) if (line.pitches > 0) put(id, line.pitches)
    })
    put("corrected", journal.take(cursor).any { it.edited || it.inserted })
}

/** Keep time and IDs from the original ball, and preserve the input action in MatchRecord.
 * Only an edit can affect an earlier pitch. No implicit reclassification on re-open. */
private fun Game.change(op: JsonObject): Game {
    val reason = op.id("reason")
    if (op.id("action") == "revert") {
        op.only("id", "at", "action", "reason")
        return History.commit(this, History.revertingDraft(this).copy(reason = reason))
    }
    val target = op.id("target")
    val index = journal.take(cursor).indexOfFirst { it.id == target }
    require(index >= 0)
    val incoming = op.id("replacement")
    if (op.id("action") == "insert") {
        op.only("id", "at", "action", "target", "replacement", "playerID", "reason")
        val cmd = when (incoming) {
            "pitcher" -> Command("pitcher", playerID = op.id("playerID"))
            else -> Command("pitch", pitch = PitchAction.valueOf(incoming))
        }
        val draft = History.insert(this, History.draft(this), index, cmd).copy(reason = reason)
        return commitChecked(draft)
    }
    op.only("id", "at", "action", "target", "replacement", "reason")
    val old = journal[index].command
    require(old.kind == "pitch" && old.earnedRunVersion in setOf(null, 1))
    val replacement = Command("pitch", pitch = PitchAction.valueOf(incoming), earnedRunVersion = old.earnedRunVersion)
    val draft = History.draft(this)
    val edited = draft.records.toMutableList()
    edited[index] = edited[index].copy(command = replacement.copy(at = old.at), edited = true)
    return commitChecked(draft.copy(records = edited, reason = reason))
}

private fun Game.commitChecked(draft: CorrectionDraft): Game {
    // Report the earliest invalid downstream operation for a scorer to resolve.
    return try {
        History.commit(this, draft)
    } catch (failure: IllegalStateException) {
        History.preview(this, draft).conflictID?.let { throw StepConflict(it) }
        throw failure
    }
}

private fun Game.makeCommand(op: JsonObject, action: String): Command = when (action) {
    "pitcher", "batter" -> {
        op.only("id", "at", "action", "playerID")
        Command(action, playerID = op.id("playerID"))
    }
    "pinchRunner", "position" -> {
        op.only("id", "at", "action", "playerID", "position")
        Command(action, playerID = op.id("playerID"), position = op.integer("position"))
    }
    "method" -> {
        op.only("id", "at", "action", "method")
        Command("method", text = op.id("method"))
    }
    "command" -> {
        op.only("id", "at", "action", "command")
        submission(JsonObject(op - "action"))
    }
    else -> {
        op.only("id", "at", "action", "before")
        submission(op)
    }
}

/** An isolated replay owns its game until the complete batch validates. Only
 * uncomplicated pitches and end-of-game decisions bypass the JSON clone.
 * Session is the same reducer used by MatchEngine.apply and History.run. */
private val localEvents = setOf("pitch", "decision", "finish", "endHalf", "suspend", "clock")
private fun Game.ownedEvent(raw: Command, id: String): Game {
    check(raw.kind in localEvents && raw.playRuling == null)
    if (checkpoint == null) checkpoint = MatchEngine.checkpoint(this)
    val cmd = raw.withEarnedRunVersion(this)
    val record = RecordedCommand(id, cmd, batter.id, bases, context = HistoryContext.capture(this))
    Session(this, cmd, id, validateNewLineupReplacements = true).run()
    journal = journal.take(cursor) + record
    cursor = journal.size
    return this
}

internal class StepConflict(val operation: String) : IllegalStateException()

internal fun Game.consume(op: JsonObject): Game {
    val id = op.id("id")
    val at = op.field("at").jsonPrimitive
    require(!at.isString && at.long in updatedAt..MAX_TIME)
    val nextRevision = revision + 1
    val action = op.id("action")
    val result = when (action) {
        "undo", "redo" -> {
            op.only("id", "at", "action")
            if (action == "undo") MatchEngine.undo(this) else MatchEngine.redo(this)
        }
        "correct", "insert", "revert" -> change(op)
        else -> {
            val cmd = makeCommand(op, action).copy(at = at.long)
            require(journal.none { it.id == id })
            if (cmd.kind in localEvents && cmd.playRuling == null) ownedEvent(cmd, id)
            else MatchEngine.apply(this, cmd, id)
        }
    }
    return result.apply {
        revision = nextRevision
        updatedAt = at.long
        validateRulingCopies()
    }
}

internal fun MatchRecord.replay(start: Game = header.initial(), traceFrom: Int = steps.size,
                                collect: (JsonObject) -> Unit = {}): Game {
    var state = start
    require(state.id == header.gameID && state.revision in 0..steps.size.toLong())
    val ids = mutableSetOf<String>()
    val offset = state.revision
    for ((index, step) in steps.withIndex()) {
        val id = step.id("id")
        if (!ids.add(id)) reject("ID_CONFLICT")
        if (index < offset) continue
        try {
            state = state.consume(step)
        } catch (conflict: StepConflict) {
            throw conflict
        } catch (known: ProbeRejection) {
            throw known
        } catch (_: Exception) {
            throw StepConflict(id)
        }
        if (index >= traceFrom) collect(buildJsonObject {
            put("id", id)
            put("action", step.id("action"))
            state.frame().forEach { (k, v) -> put(k, v) }
        })
    }
    state.validate()
    return state
}
