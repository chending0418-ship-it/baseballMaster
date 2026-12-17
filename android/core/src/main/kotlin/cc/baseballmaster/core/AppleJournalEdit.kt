package cc.baseballmaster.core

import java.math.BigDecimal
import java.util.Base64
import kotlinx.serialization.json.*

/**
 * Source-backed v7 transactions. Keep all unrelated JSON, including the opaque checkpoint,
 * full prior journals, identity-bearing Player snapshots and event/log ID lists.
 */
internal class AppleJournalEdit(
    private val bytes: ByteArray,
    private val snapshot: JsonObject,
    gameID: String,
    operationID: String,
    atMillis: Long,
) {
    private val id = appleUUID(operationID)
    private val date = AppleLifecycleAppend.date(atMillis)
    private val game = AppleGameContinuation.create(bytes, gameID).preview()
    private val stored = snapshot.array("games").single { it.jsonObject.id() == game.id }.jsonObject
    private val state = stored.obj("state")
    private val journal = state.obj("historyJournal")
    private val operations = journal.array("operations")
    private val appearance = state.getValue("currentPlateAppearanceID")

    init {
        require(atMillis > 0 && id !in AppleGameContinuation.sourceIDs(snapshot)) { "操作编号重复或时间无效" }
        fun checkDates(value: JsonElement) {
            when (value) {
                is JsonObject -> value.forEach { (key, item) ->
                    if (item != JsonNull && key in setOf("updatedAt", "timestamp", "correctedAt", "reviewedAt", "date", "clockRunningSince"))
                        require(BigDecimal(date.content) >= BigDecimal(item.jsonPrimitive.content)) { "操作时间早于来源历史" }
                    checkDates(item)
                }
                is JsonArray -> value.forEach(::checkDates)
                is JsonPrimitive -> Unit
            }
        }
        checkDates(stored)
    }

    fun append(command: Command): AppleSourceBackup {
        require(command.kind in setOf("pitcher", "batter", "lineup", "runner", "play")) { "暂不能写回此操作" }
        require(command.benchAdditions.isEmpty() && command.playerUpdates.isNullOrEmpty() && !command.scheduleRosterOnly) {
            "来源比赛暂不支持同时更改名单资料"
        }
        val next = MatchEngine.apply(game, command, id)
        requireSameHalf(game, next)
        val eventID = AppleLifecycleAppend.stable(id, "event0")
        val logID = AppleLifecycleAppend.stable(id, "log0")
        val nextAppearance = if (command.kind == "play") JsonPrimitive(AppleLifecycleAppend.stable(id, "nextAppearance")) else appearance
        val generated = listOfNotNull(eventID, logID, nextAppearance.takeIf { it != appearance }?.jsonPrimitive?.content)
        val occupied = AppleGameContinuation.sourceIDs(snapshot)
        require(generated.distinct().size == generated.size && generated.none { appleUUID(it) == id || appleUUID(it) in occupied }) { "事件编号重复" }
        val updated = project(next, command).toMutableMap()
        val appearances = state.array("plateAppearances").map { raw ->
            val row = raw.jsonObject
            when {
                row["id"] != appearance -> row
                nextAppearance != appearance -> row.with("completed", JsonPrimitive(true))
                next.batter.id != game.batter.id -> row.with("batterIDs", JsonArray(row.array("batterIDs") + uid(next.batter.id)))
                else -> row
            }
        }.toMutableList()
        if (nextAppearance != appearance) appearances += buildJsonObject {
            put("id", nextAppearance); put("inning", next.inning); put("isTop", next.isTop)
            put("batterIDs", ids(listOf(next.batter.id))); put("completed", false); put("interrupted", false)
        }
        updated["currentPlateAppearanceID"] = nextAppearance
        updated["plateAppearances"] = JsonArray(appearances)
        val entry = next.entries.last()
        val event = buildJsonObject {
            put("id", eventID); put("logEntryID", logID); put("timestamp", date)
            put("inning", game.inning); put("isTop", game.isTop)
            put("beforeSituation", AppleLifecycleAppend.situation(state))
            put("afterSituation", AppleLifecycleAppend.situation(JsonObject(updated)))
            putAll(eventFields(command, game, next, entry, appearance))
        }
        val log = buildJsonObject {
            put("id", logID); put("timestamp", date); put("text", entry.text)
            put("inning", game.inning); put("isTop", game.isTop); put("isIncomplete", entry.needsReview)
        }
        val operation = buildJsonObject {
            put("id", uid(id)); put("context", AppleLifecycleAppend.context(state))
            put("timestamp", date); put("title", entry.text)
            put("eventIDs", ids(listOf(eventID))); put("logIDs", ids(listOf(logID)))
            put("nextAppearanceID", nextAppearance); put("errors", JsonArray(emptyList()))
            put("inserted", false); put("edited", false); put("acceptsNewContext", false)
            putAll(operationFields(command, game, next, entry, JsonObject(updated)))
        }
        updated["playLog"] = JsonArray(state.array("playLog") + log)
        updated["scoringEvents"] = JsonArray(state.array("scoringEvents") + event)
        updated["historyJournal"] = journal.with("operations", JsonArray(operations + operation))
        return save(updated)
    }

    /** A correction replaces one existing command, never its identity, timestamp, or opening. */
    fun correct(index: Int, replacement: Command, reason: String): AppleSourceBackup {
        require(reason.isNotBlank() && index in game.journal.indices) { "请选择要更正的记录并填写原因" }
        val old = game.journal[index]
        val command = replacement.copy(at = old.command.at)
        require(command.kind == old.command.kind && command.kind in setOf("play", "runner", "pitch")) { "暂只支持更正同类投球、击球或跑垒" }
        val records = game.journal.toMutableList()
        records[index] = old.copy(command = command, edited = true)
        val draft = CorrectionDraft(game.id, game.revision, requireNotNull(game.checkpoint), records, reason.trim())
        val preview = History.preview(game, draft)
        require(preview.canSave && preview.changes.isNotEmpty()) { preview.conflict ?: "尚未修改记录" }
        val next = requireNotNull(preview.game)
        val before = History.stateBefore(game, draft, index)
        val after = History.stateBefore(game, draft, index + 1)
        requireSameHalf(before, after)
        val prior = operations[index].jsonObject
        val events = state.array("scoringEvents")
        val owned = prior.array("eventIDs").toSet()
        val event = events.map { it.jsonObject }.singleOrNull { it["id"] in owned && it["category"]?.jsonPrimitive?.content != "clock" }
        require(event != null && after.batter.id == (if (command.kind == "play") before.battingOrder[(before.batterIndex + 1) % before.battingOrder.size] else before.batter.id)) {
            "此次更正会改变打席或事件数量，请在原设备核对"
        }
        require(next.batter.id == game.batter.id && preview.records.zip(records).all { (a,b) ->
            a.batterID == b.batterID && a.bases == b.bases && a.context == b.context
        }) { "更正会改变后续跑者或打者，请先核对后续操作" }
        val entry = after.entries.last()
        val updated = project(next, command).toMutableMap()
        val revised = buildJsonObject {
            putAll(prior - setOf("followUps", "runnerPitch", "battedBall"))
            putAll(operationFields(command, before, after, entry, state))
            // A follow-up correction must not rewrite the initial hit or its player snapshot.
            if (old.command.copy(followUps = command.followUps, includesPitch = command.includesPitch, pitch = command.pitch) == command &&
                command.kind != "pitch") put("command", prior.getValue("command"))
            put("edited", true); put("correctedAt", date); put("title", entry.text)
        }
        updated["historyJournal"] = journal.with("operations", JsonArray(operations.toMutableList().apply { set(index, revised) }))
        updated["correctionRevisions"] = JsonArray(state.array("correctionRevisions") + buildJsonObject {
            put("id", uid(id)); put("date", date); put("reason", draft.reason)
            put("previousJournal", journal); put("appliedOperationIDs", ids(records.map { it.id }))
            put("summary", GameJson.encodeToJsonElement(preview.changes))
        })
        val fields = eventFields(command, before, after, entry, event.getValue("plateAppearanceID"))
        val eventIDs = operations.drop(index).flatMap { op -> op.jsonObject.array("eventIDs").map { it to op.jsonObject.id() } }.toMap()
        val entries = next.entries.associateBy { it.id }
        updated["scoringEvents"] = JsonArray(events.map { raw ->
            val row = raw.jsonObject
            val current = entries[eventIDs[row["id"]]] ?: return@map row
            if (row["category"]?.jsonPrimitive?.content == "clock") return@map row
            val changed = row.toMutableMap()
            if (row == event) {
                changed.keys.removeAll(setOf("followUps", "runnerPitch", "battedBall", "resolvedOutcome", "primaryPlayerID", "secondaryPlayerID"))
                changed.putAll(fields)
                changed["reviewedAt"] = date
                changed["reviewNote"] = JsonPrimitive("历史纠错")
            }
            // Keep original fractional timestamps, runner snapshots and auxiliary event fields.
            for ((key, situation) in listOf("beforeSituation" to current.before, "afterSituation" to current.after)) {
                if (situation == null || row[key] !is JsonObject) continue
                val original = row.obj(key)
                if (row == event && key == "afterSituation") {
                    changed[key] = JsonObject(original + AppleLifecycleAppend.situation(project(after, command)))
                } else if (command.kind == "pitch") {
                    changed[key] = JsonObject(original + mapOf("balls" to JsonPrimitive(situation.balls), "strikes" to JsonPrimitive(situation.strikes)))
                }
            }
            JsonObject(changed)
        })
        updated["playLog"] = JsonArray(state.array("playLog").map { raw ->
            val row = raw.jsonObject
            if (row["id"] != event["logEntryID"]) row else JsonObject(row + mapOf(
                "text" to JsonPrimitive(entry.text), "isIncomplete" to JsonPrimitive(entry.needsReview)))
        })
        return save(updated)
    }

    private fun requireSameHalf(before: Game, after: Game) {
        require(!after.isFinal && after.pendingDecision == null && !after.halfEndedAwaitingDecision &&
            before.inning == after.inning && before.isTop == after.isTop) { "此操作涉及换边或终场决定，请在原设备处理" }
    }

    private fun save(updated: Map<String, JsonElement>): AppleSourceBackup {
        val edited = JsonObject(stored + mapOf("state" to JsonObject(updated), "updatedAt" to date, "revision" to JsonPrimitive(game.revision + 1)))
        val payload = snapshot.with("games", JsonArray(snapshot.array("games").map { if (it == stored) edited else it })).toString().toByteArray()
        val envelope = JsonObject(AppleWireJson.parse(bytes).jsonObject + mapOf(
            "payload" to JsonPrimitive(Base64.getEncoder().encodeToString(payload)), "checksum" to JsonPrimitive(AppleLifecycleAppend.hash(payload))))
        return AppleSourceBackup.prepare(envelope.toString().toByteArray()).also { it.requireContinuable(game.id) }
    }

    private fun operationFields(command: Command, before: Game, after: Game, entry: PitchEntry, updated: JsonObject) = buildJsonObject {
        val initial = command.decisions ?: entry.decisions
        // In v7, initial moves are associated values and any later legs live on the operation.
        val base = command.copy(followUps = emptyList(), includesPitch = false)
        val encoded = AppleHistoryCommandCodec.encodeForJournal(base, before, after, initial)
        if (command.kind == "lineup") {
            val side = if (command.homeSide == true) "home" else "away"
            val lineup = encoded.obj("lineup").obj("_0")
                .with("players", updated.obj("${side}Team").getValue("players"))
                .with("fieldingIDs", updated.getValue("${side}FieldingPlayerIDs"))
                .with("runners", updated.getValue("baseRunners"))
            put("command", buildJsonObject { put("lineup", buildJsonObject { put("_0", lineup) }) })
        } else put("command", encoded)
        details(command, entry)
    }

    private fun JsonObjectBuilder.details(command: Command, entry: PitchEntry) {
        if (command.followUps.isNotEmpty()) put("followUps", GameJson.encodeToJsonElement(command.followUps))
        if (command.hasRunnerPitch) put("runnerPitch", requireNotNull(command.pitch).title)
        AppleHistoryCommandCodec.observation(entry)?.let { put("battedBall", it) }
    }

    private fun eventFields(command: Command, before: Game, after: Game, entry: PitchEntry, appearanceID: JsonElement) = buildJsonObject {
        val pitch = command.kind == "pitch" || command.hasRunnerPitch
        val substitution = command.kind in setOf("pitcher", "batter", "lineup")
        val ball = command.kind == "play"
        val catcher = entry.decisions.firstNotNullOfOrNull { it.runnerDefense as? RunnerDefenseCredit.PassedBall }
        put("title", entry.text); put("needsReview", entry.needsReview)
        put("category", when {
            substitution -> "substitution"
            pitch -> "pitch"
            ball -> "battedBall"
            command.runnerKind == "caughtStealing" -> "out"
            else -> "runner"
        })
        when (command.kind) {
            "pitcher", "batter" -> {
                put("primaryPlayerID", uid(requireNotNull(command.playerID)))
                put("secondaryPlayerID", uid(if (command.kind == "pitcher") before.pitcher.id else before.batter.id))
            }
            "lineup" -> put("notation", "LINEUP")
            else -> {
                put("plateAppearanceID", appearanceID); put("plateAppearanceBatterID", uid(before.batter.id))
                put("primaryPlayerID", uid(if (ball) before.batter.id else before.pitcher.id))
                val secondary = when {
                    ball -> before.pitcher.id
                    pitch -> before.batter.id
                    else -> command.runnerErrorResponsibility?.fielderID ?: catcher?.catcherID
                }
                secondary?.let { put("secondaryPlayerID", uid(it)) }
                put("notation", when {
                    pitch -> when (command.pitch) {
                        PitchAction.ball -> "B"; PitchAction.calledStrike -> "C"; PitchAction.swingingStrike -> "S"; else -> "F"
                    }
                    catcher != null -> "PB"
                    else -> entry.notation
                })
                if (ball) put("resolvedOutcome", requireNotNull(command.outcome).title)
                details(command, entry)
            }
        }
        val scores = after.homeRuns + after.awayRuns - before.homeRuns - before.awayRuns
        val scorers = entry.decisions.filter { it.destination == 4 }.take(scores).map { it.playerID }
        if (ball || command.kind == "runner") put("effectiveScorerIDs", ids(scorers))
        put("runnerMovements", buildJsonArray { entry.decisions.forEach { move ->
            add(buildJsonObject {
                put("playerID", uid(move.playerID))
                put("origin", listOf("打者", "一垒跑者", "二垒跑者", "三垒跑者")[move.origin])
                put("destination", if (move.destination == 4 && move.playerID !in scorers) "回本垒（不计分）"
                    else listOf("出局", "停留", "到一垒", "到二垒", "到三垒", "得分")[move.destination + 1])
                move.runnerDefense?.let { put("defense", AppleHistoryCommandCodec.encodeRunnerDefense(it)) }
            })
        } })
    }

    /** Patch only the reducer-owned fields. Never rebuild players from display names. */
    private fun project(next: Game, command: Command): JsonObject {
        val changes = state.toMutableMap()
        val projected = AppleExportPrototype.state(next)
        val optional = setOf("walkResponsiblePitcherID", "strikeoutResponsibleBatterID", "homeDesignatedHitterID", "awayDesignatedHitterID")
        val numeric = setOf("inning", "isTop", "balls", "strikes", "outs", "homeRunsByInning", "awayRunsByInning",
            "homeHits", "awayHits", "homeErrors", "awayErrors", "homeBatterIndex", "awayBatterIndex", "plateAppearancePitchCount")
        for (key in numeric + optional) projected[key]?.let { changes[key] = it } ?: changes.remove(key)
        if (next.statisticsIncomplete) changes["statisticsIncomplete"] = JsonPrimitive(true)
        for (key in listOf("batting", "pitching", "fielding")) {
            val old = state.array(key).chunked(2).associate { appleUUID(it[0].jsonPrimitive.content) to it[1].jsonObject }
            changes[key] = buildJsonArray {
                projected.array(key).chunked(2).forEach { (id, line) ->
                    add(id); add(JsonObject(old[appleUUID(id.jsonPrimitive.content)].orEmpty() + line.jsonObject))
                }
            }
        }
        if (command.kind == "lineup") changes["recordsLineupSnapshots"] = JsonPrimitive(true)
        val players = mutableMapOf<String, JsonObject>()
        for (side in listOf("home", "away")) {
            val home = side == "home"
            val positions = requireNotNull(if (home) next.homePositions else next.awayPositions)
            val team = state.obj("${side}Team")
            val rows = team.array("players").map {
                val row = it.jsonObject
                val position = positions.entries.firstOrNull { (_, p) -> p == row.id() }?.key
                val person = if (position == null) row else row.with("primaryPosition", JsonPrimitive(position))
                players[row.id()] = person
                person
            }
            changes["${side}Team"] = team.with("players", JsonArray(rows))
            val pitcherKey = if (home) "activeHomePitcherID" else "activeAwayPitcherID"
            changes[pitcherKey] = projected.getValue(pitcherKey)
            changes["${side}BattingOrderIDs"] = projected.getValue("${side}BattingOrderIDs")
            val exited = "${side}ExitedPlayerIDs"
            if (state[exited] != null || projected.array(exited).isNotEmpty()) changes[exited] = projected.getValue(exited)
            val fielders = "${side}FieldingPlayerIDs"
            // Swift preserves fielding-array order on substitutions and replaces just the vacated slot.
            val previous = if (home) game.homePositions else game.awayPositions
            val original = state.array(fielders).map { appleUUID(it.jsonPrimitive.content) }
            val incoming = positions.values - original.toSet()
            val replacements = original.filter { it !in positions.values }.zip(incoming.sortedBy { positions.entries.first { p -> p.value == it }.key }).toMap()
            if (positions != previous) changes[fielders] = ids(original.map { replacements[it] ?: it })
        }
        state.array("baseRunners").chunked(2).forEach { (_, player) -> players[player.jsonObject.id()] = player.jsonObject }
        changes["baseRunners"] = buildJsonArray {
            next.bases.forEachIndexed { base, player -> if (player != null) { add(base + 1); add(players.getValue(player)) } }
        }
        if ("runnerPitcherIDs" in state || next.runnerPitcherIDs.isNotEmpty() || next.pitcher.id != game.pitcher.id ||
            command.kind in setOf("play", "runner")) changes["runnerPitcherIDs"] = projected.getValue("runnerPitcherIDs")
        if ("unearnedRunnerIDs" in state || next.unearnedRunnerIDs.isNotEmpty() || command.kind in setOf("play", "runner"))
            changes["unearnedRunnerIDs"] = projected.getValue("unearnedRunnerIDs")
        return JsonObject(changes)
    }

    private fun JsonObjectBuilder.putAll(fields: Map<String, JsonElement>) = fields.forEach { (k, v) -> put(k, v) }
    private fun uid(value: String) = JsonPrimitive(appleUUID(value).uppercase())
    private fun ids(values: Iterable<String>) = JsonArray(values.map(::uid))
    private fun JsonObject.id() = appleUUID(getValue("id").jsonPrimitive.content)
    private fun JsonObject.obj(key: String) = getValue(key).jsonObject
    private fun JsonObject.array(key: String) = get(key)?.takeUnless { it == JsonNull }?.jsonArray ?: JsonArray(emptyList())
    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))
}
