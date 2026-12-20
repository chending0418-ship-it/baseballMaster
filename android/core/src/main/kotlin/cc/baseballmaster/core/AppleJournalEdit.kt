package cc.baseballmaster.core

import cc.baseballmaster.scoring.live.withEarnedRunVersion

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

    fun append(input: Command, preserveVersion: Boolean): AppleSourceBackup {
        val command = if (preserveVersion) input else input.withEarnedRunVersion(game)
        require(command.kind in setOf("pitcher", "batter", "lineup", "runner", "play", "pitch", "droppedThirdStrike")) { "暂不能写回此操作" }
        require(command.benchAdditions.isEmpty() && command.playerUpdates.isNullOrEmpty() && !command.scheduleRosterOnly) {
            "来源比赛暂不支持同时更改名单资料"
        }
        val next = MatchEngine.apply(game, command, id, preserveVersion = preserveVersion)
        require(!next.isFinal && next.pendingDecision in setOf(null, "walkOff") &&
            (!next.halfEndedAwaitingDecision || next.pendingDecision == "walkOff")) { "此操作需终场确认，请在原设备处理" }
        val actual = next.journal.last().command
        val completed = command.kind in setOf("play", "droppedThirdStrike") || command.kind == "pitch" && game.balls == 3
        val switched = next.inning != game.inning || next.isTop != game.isTop
        val eventID = AppleLifecycleAppend.stable(id, "event0")
        val logID = AppleLifecycleAppend.stable(id, "log0")
        val nextAppearance = if (completed || switched) JsonPrimitive(AppleLifecycleAppend.stable(id, "nextAppearance")) else appearance
        val generated = listOfNotNull(eventID, logID, nextAppearance.takeIf { it != appearance }?.jsonPrimitive?.content)
        val occupied = AppleGameContinuation.sourceIDs(snapshot)
        require(generated.distinct().size == generated.size && generated.none { appleUUID(it) == id || appleUUID(it) in occupied }) { "事件编号重复" }
        val updated = project(next, command).toMutableMap()
        val appearances = state.array("plateAppearances").map { raw ->
            val row = raw.jsonObject
            when {
                row["id"] != appearance -> row
                nextAppearance != appearance -> row.with("completed", JsonPrimitive(completed)).with("interrupted", JsonPrimitive(!completed))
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
            putAll(eventFields(actual, game, next, entry, appearance))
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
            putAll(operationFields(actual, game, next, entry, JsonObject(updated)))
        }
        updated["playLog"] = JsonArray(state.array("playLog") + log)
        updated["scoringEvents"] = JsonArray(state.array("scoringEvents") + event)
        updated["historyJournal"] = journal.with("operations", JsonArray(operations + operation))
        return save(updated)
    }

    /** A correction replaces one existing command, never its identity, timestamp, or opening. */
    fun correct(
        index: Int,
        replacement: Command,
        reason: String,
        statistics: StatisticsRuling? = game.journal.getOrNull(index)?.statisticsRuling,
        preserveVersion: Boolean = false,
    ): AppleSourceBackup {
        require(reason.isNotBlank() && index in game.journal.indices) { "请选择要更正的记录并填写原因" }
        val old = game.journal[index]
        val requested = replacement.copy(at = old.command.at)
        val attach = old.command.kind == "pitch" && index == game.cursor - 1 && requested.hasRunnerPitch &&
            game.attachablePitch() == requested.pitch
        val manualReview = requested.kind == "adjudication" && requested.earnedRunVersion == 1 &&
            requested == old.command && statistics != null && statistics != old.statisticsRuling
        require(attach || manualReview || requested.kind == old.command.kind &&
            requested.kind in setOf("play", "runner", "pitch", "droppedThirdStrike")) { "请选择同类操作或明确补入最近一球" }
        val records = game.journal.toMutableList()
        records[index] = old.copy(command = requested, edited = true, statisticsRuling = statistics)
        val draft = CorrectionDraft(game.id, game.revision, requireNotNull(game.checkpoint), records, reason.trim())
        val preview = History.preview(game, draft, preserveVersion)
        require(preview.canSave && preview.changes.isNotEmpty()) { preview.conflict ?: "尚未修改记录" }
        val next = requireNotNull(preview.game)
        val normalized = draft.copy(records = preview.records)
        val command = preview.records[index].command
        val before = History.stateBefore(game, normalized, index)
        val after = History.stateBefore(game, normalized, index + 1)
        val originalAfter = History.stateBefore(game, History.draft(game), index + 1)
        require(after.isTop == originalAfter.isTop && after.inning == originalAfter.inning &&
            after.pendingDecision == originalAfter.pendingDecision && after.batter.id == originalAfter.batter.id) {
            "更正会改变打席或换边，请先核对后续操作"
        }
        val prior = operations[index].jsonObject
        val events = state.array("scoringEvents")
        val owned = prior.array("eventIDs").toSet()
        val ownedEvents = events.map { it.jsonObject }.filter { it["id"] in owned && it["category"]?.jsonPrimitive?.content !in setOf("clock", "game") }
        val fourth = before.balls == 3 && old.command.kind == "pitch" && old.command.pitch == PitchAction.ball &&
            command.kind == "pitch" && command.pitch == PitchAction.ball
        val event = ownedEvents.singleOrNull() ?: ownedEvents.singleOrNull { it["playRuling"] != null }
            ?: if (fourth && ownedEvents.size == 2 && ownedEvents[0]["notation"] == JsonPrimitive("B") &&
                ownedEvents[1]["notation"] == JsonPrimitive("BB")) ownedEvents[1] else null
        require(event != null) {
            "此次更正会改变打席或事件数量，请在原设备核对"
        }
        require(next.batter.id == game.batter.id && preview.records.zip(records).all { (a,b) ->
            a.batterID == b.batterID && a.context == b.context &&
                (a.bases == b.bases || b.command.kind == "pitch" && b.command.playRuling == null)
        }) { "更正会改变后续跑者或打者，请先核对后续操作" }
        val entry = after.entries.last()
        val updated = project(next, command, correcting = true).toMutableMap()
        val revised = buildJsonObject {
            putAll(prior - setOf("followUps", "runnerPitch", "playRuling", "earnedRunVersion", "statisticsRuling", "battedBall"))
            putAll(operationFields(command, before, after, entry, state))
            statistics?.let { ruling ->
                put("statisticsRuling", buildJsonObject {
                    put("runsBattedIn", ruling.runsBattedIn)
                    put("earnedRuns", buildJsonArray {
                        for ((pitcher, runs) in ruling.earnedRuns.toSortedMap()) {
                            add(uid(pitcher)); add(runs)
                        }
                    })
                    put("unearnedRunnerIDs", ids(ruling.unearnedRunnerIDs))
                })
            }
            // A follow-up correction must not rewrite the initial hit or its player snapshot.
            if (old.command.copy(followUps = command.followUps, includesPitch = command.includesPitch, pitch = command.pitch, playRuling = command.playRuling, earnedRunVersion = command.earnedRunVersion) == command &&
                command.kind != "pitch") put("command", prior.getValue("command"))
            put("edited", true); put("correctedAt", date); put("title", entry.text)
        }
        val revisedOps = operations.toMutableList()
        revisedOps[index] = revised
        val changedRunners = mutableMapOf<String, Pair<JsonObject, JsonObject>>()
        for (i in index + 1 until records.size) {
            if (preview.records[i].bases == records[i].bases) continue
            val original = operations[i].jsonObject
            val start = project(History.stateBefore(game, normalized, i), command)
            val end = project(History.stateBefore(game, normalized, i + 1), command)
            val context = original.obj("context").with("runners", AppleLifecycleAppend.context(start).getValue("runners"))
            revisedOps[i] = original.with("context", context)
            changedRunners[records[i].id] = AppleLifecycleAppend.situation(start) to AppleLifecycleAppend.situation(end)
        }
        updated["historyJournal"] = journal.with("operations", JsonArray(revisedOps))
        updated["correctionRevisions"] = JsonArray(state.array("correctionRevisions") + buildJsonObject {
            put("id", uid(id)); put("date", date); put("reason", draft.reason)
            put("previousJournal", journal); put("appliedOperationIDs", ids(records.map { it.id }))
            put("summary", GameJson.encodeToJsonElement(preview.changes))
        })
        val fields = if (manualReview) null else eventFields(command, before, after, entry, event.getValue("plateAppearanceID"))
        val eventIDs = operations.drop(index).flatMap { op -> op.jsonObject.array("eventIDs").map { it to op.jsonObject.id() } }.toMap()
        val entries = next.entries.associateBy { it.id }
        val scoredSide = if (before.isTop) "awayRunsByInning" else "homeRunsByInning"
        val runDelta = (after.homeRuns + after.awayRuns) - (originalAfter.homeRuns + originalAfter.awayRuns)
        val switches = before.inning != after.inning || before.isTop != after.isTop
        var reachedPlay = false
        updated["scoringEvents"] = JsonArray(events.map { raw ->
            val row = raw.jsonObject
            val current = entries[eventIDs[row["id"]]] ?: return@map row
            if (!reachedPlay && row != event) return@map row
            reachedPlay = true
            val changed = row.toMutableMap()
            if (row == event && manualReview) {
                // A statistics-only review leaves the violation, original player
                // snapshots and effective scoring sequence intact.
                changed["needsReview"] = JsonPrimitive(entry.needsReview)
                changed["reviewedAt"] = date
                changed["reviewNote"] = JsonPrimitive(entry.reviewNote ?: "历史纠错，打点与投手责任已人工复核")
                return@map JsonObject(changed)
            }
            if (row == event) {
                changed.keys.removeAll(setOf("followUps", "runnerPitch", "playRuling", "battedBall", "resolvedOutcome", "primaryPlayerID", "secondaryPlayerID"))
                changed.putAll(requireNotNull(fields))
                changed["reviewedAt"] = date
                changed["reviewNote"] = JsonPrimitive("历史纠错")
            }
            // Keep original fractional timestamps, runner snapshots and auxiliary event fields.
            for ((key, situation) in listOf("beforeSituation" to current.before, "afterSituation" to current.after)) {
                if (situation == null || row[key] !is JsonObject) continue
                val original = row.obj(key)
                if (row == event && key == "beforeSituation") continue
                val snapshots = changedRunners[current.id]
                val adjusted = when {
                    // The separate HALF-END event owns the side change.
                    row == event && !switches -> AppleLifecycleAppend.situation(project(after, command))
                    snapshots != null -> if (key == "beforeSituation") snapshots.first else snapshots.second
                    command.kind == "pitch" && command.playRuling == null && !switches ->
                        mapOf("balls" to JsonPrimitive(situation.balls), "strikes" to JsonPrimitive(situation.strikes))
                    else -> emptyMap()
                }
                val patched = (original + adjusted).toMutableMap()
                if (runDelta != 0 && scoredSide !in adjusted && original[scoredSide] is JsonArray) {
                    val line = original.array(scoredSide).toMutableList()
                    val slot = before.inning - 1
                    require(slot in line.indices) { "后续逐球局分缺失" }
                    line[slot] = JsonPrimitive(line[slot].jsonPrimitive.int + runDelta)
                    patched[scoredSide] = JsonArray(line)
                }
                changed[key] = JsonObject(patched)
            }
            JsonObject(changed)
        })
        updated["playLog"] = JsonArray(state.array("playLog").map { raw ->
            val row = raw.jsonObject
            if (row["id"] != event["logEntryID"]) row else JsonObject(row + mapOf(
                "text" to JsonPrimitive(entry.text), "isIncomplete" to JsonPrimitive(entry.needsReview)))
        })
        if (fourth) updateWalkEvents(updated, index, before, after, ownedEvents, command.playRuling == null)
        return save(updated)
    }

    /** A plain walk has a pitch and an award in Swift. BB WP/PB owns just one event.
     * Keep the same journal operation and change only that operation's event/log span. */
    private fun updateWalkEvents(
        updated: MutableMap<String, JsonElement>, index: Int, before: Game, after: Game,
        owned: List<JsonObject>, plain: Boolean,
    ) {
        require(owned.size in 1..2)
        if (!plain && owned.size == 1) return
        val events = updated.getValue("scoringEvents").jsonArray.map { it.jsonObject }
        val logs = updated.getValue("playLog").jsonArray.map { it.jsonObject }
        val first = owned.first()
        val terminal = events.single { it["id"] == owned.last()["id"] }
        val log = logs.single { it["id"] == terminal["logEntryID"] }
        val beforeSituation = first.obj("beforeSituation")
        val intermediate = beforeSituation.with("balls", JsonPrimitive(4))
        val pitchTitle = "${before.batter.name}，第四坏球"
        val generated = AppleGameContinuation.sourceIDs(snapshot)
        fun extra(component: String) = uid(AppleLifecycleAppend.stable(id, component)).also {
            require(appleUUID(it.content) !in generated) { "保送事件编号重复" }
        }
        val replacements = if (plain) {
            val pitch = JsonObject(first - setOf("playRuling", "effectiveScorerIDs", "automaticRunnerRuns", "reviewedAt",
                "reviewNote", "followUps", "resolvedOutcome", "battedBall") + mapOf(
                "category" to JsonPrimitive("pitch"), "notation" to JsonPrimitive("B"), "title" to JsonPrimitive(pitchTitle),
                "primaryPlayerID" to uid(before.pitcher.id), "secondaryPlayerID" to uid(before.batter.id),
                "runnerMovements" to JsonArray(emptyList()), "afterSituation" to intermediate))
            val scores = after.homeRuns + after.awayRuns - before.homeRuns - before.awayRuns
            val scorers = after.entries.last().decisions.filter { it.destination == 4 }.take(scores).map { it.playerID }
            val award = JsonObject(terminal + mapOf(
                "id" to (if (owned.size == 2) terminal.getValue("id") else extra("walk-award")),
                "logEntryID" to (if (owned.size == 2) terminal.getValue("logEntryID") else extra("walk-log")),
                "category" to JsonPrimitive("battedBall"), "notation" to JsonPrimitive("BB"),
                "primaryPlayerID" to uid(before.batter.id), "secondaryPlayerID" to uid(before.pitcher.id),
                "effectiveScorerIDs" to ids(scorers), "beforeSituation" to intermediate))
            listOf(pitch, award)
        } else listOf(JsonObject(terminal + mapOf("id" to first.getValue("id"),
            "logEntryID" to first.getValue("logEntryID"), "beforeSituation" to beforeSituation)))
        val newLogs = replacements.map { row -> JsonObject(log + mapOf(
            "id" to row.getValue("logEntryID"), "text" to row.getValue("title"))) }
        fun <T> splice(rows: List<T>, previous: List<T>, next: List<T>): List<T> {
            val start = rows.indexOf(previous.first())
            require(start >= 0 && rows.subList(start, start + previous.size) == previous) { "原保送记录顺序不一致" }
            return rows.take(start) + next + rows.drop(start + previous.size)
        }
        val eventIDs = owned.map { it.getValue("id") }
        val logIDs = owned.map { it.getValue("logEntryID") }
        updated["scoringEvents"] = JsonArray(splice(events, events.filter { it["id"] in eventIDs }, replacements))
        updated["playLog"] = JsonArray(splice(logs, logs.filter { it["id"] in logIDs }, newLogs))
        val history = updated.getValue("historyJournal").jsonObject
        val ops = history.array("operations").toMutableList()
        val op = ops[index].jsonObject
        ops[index] = op.with("eventIDs", JsonArray(splice(op.array("eventIDs"), eventIDs, replacements.map { it.getValue("id") })))
            .with("logIDs", JsonArray(splice(op.array("logIDs"), logIDs, newLogs.map { it.getValue("id") })))
        updated["historyJournal"] = history.with("operations", JsonArray(ops))
    }

    private fun save(updated: Map<String, JsonElement>): AppleSourceBackup {
        val edited = JsonObject(stored + mapOf("state" to JsonObject(updated - "earnedRunHalf"), "updatedAt" to date, "revision" to JsonPrimitive(game.revision + 1)))
        val payload = snapshot.with("games", JsonArray(snapshot.array("games").map { if (it == stored) edited else it })).toString().toByteArray()
        val envelope = JsonObject(AppleWireJson.parse(bytes).jsonObject + mapOf(
            "payload" to JsonPrimitive(Base64.getEncoder().encodeToString(payload)), "checksum" to JsonPrimitive(AppleLifecycleAppend.hash(payload))))
        return AppleSourceBackup.prepare(envelope.toString().toByteArray()).also {
            if (updated["pendingDecision"] == JsonPrimitive("walkOff")) {
                require(it.games().single { match -> match.id == game.id }.pendingDecision == "walkOff")
            } else it.requireContinuable(game.id)
        }
    }

    private fun operationFields(command: Command, before: Game, after: Game, entry: PitchEntry, updated: JsonObject) = buildJsonObject {
        command.earnedRunVersion?.let { put("earnedRunVersion", it) }
        val initial = command.decisions ?: if (command.kind == "play")
            MatchEngine.suggested(before, requireNotNull(command.outcome)) else entry.decisions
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
        command.playRuling?.let { put("playRuling", GameJson.encodeToJsonElement(it)) }
        if (command.followUps.isNotEmpty()) put("followUps", GameJson.encodeToJsonElement(command.followUps))
        if (command.hasRunnerPitch) put("runnerPitch", requireNotNull(command.pitch).title)
        AppleHistoryCommandCodec.observation(entry)?.let { put("battedBall", it) }
    }

    private fun eventFields(command: Command, before: Game, after: Game, entry: PitchEntry, appearanceID: JsonElement) = buildJsonObject {
        val pitch = command.kind in setOf("pitch", "droppedThirdStrike") || command.hasRunnerPitch
        val substitution = command.kind in setOf("pitcher", "batter", "lineup")
        val ball = command.kind == "play"
        val catcher = entry.decisions.firstNotNullOfOrNull { it.runnerDefense as? RunnerDefenseCredit.PassedBall }
        put("title", entry.text); put("needsReview", entry.needsReview)
        put("category", when {
            substitution -> "substitution"
            command.playRuling?.pitchCase?.startsWith("fourthBall") == true -> "battedBall"
            command.playRuling?.pitchCase?.startsWith("thirdStrike") == true -> "out"
            command.playRuling?.pitchCase?.startsWith("rundown") == true && entry.decisions.any { it.destination == -1 } -> "out"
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
                val completed = ball || command.playRuling?.pitchCase?.let {
                    it.startsWith("thirdStrike") || it.startsWith("fourthBall")
                } == true
                put("primaryPlayerID", uid(if (completed) before.batter.id else before.pitcher.id))
                val secondary = when {
                    completed -> before.pitcher.id
                    pitch -> before.batter.id
                    else -> command.runnerErrorResponsibility?.fielderID ?: catcher?.catcherID
                }
                secondary?.let { put("secondaryPlayerID", uid(it)) }
                put("notation", when {
                    command.playRuling?.pitchCase != null -> entry.notation
                    pitch -> when (command.pitch) {
                        PitchAction.ball -> "B"; PitchAction.calledStrike -> "C"; PitchAction.swingingStrike -> "S"; else -> "F"
                    }
                    catcher != null -> "PB"
                    else -> entry.notation
                })
                if (ball) entry.outcome?.let { put("resolvedOutcome", it.title) }
                details(command, entry)
            }
        }
        val scores = after.homeRuns + after.awayRuns - before.homeRuns - before.awayRuns
        val scorers = entry.decisions.filter { it.destination == 4 && it.scoredBeforeThirdOut != false }
            .sortedByDescending { it.origin }.take(scores).map { it.playerID }
        require(scorers.size == scores) { "有效得分与跑者不一致" }
        if (ball || command.kind == "runner" || command.playRuling != null) put("effectiveScorerIDs", ids(scorers))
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
    private fun project(next: Game, command: Command, correcting: Boolean = false): JsonObject {
        // Swift rebuilds its half-inning cache from the returned journal.
        val changes = (state - "earnedRunHalf").toMutableMap()
        val projected = AppleExportPrototype.state(next)
        val optional = setOf("halfEndedAwaitingDecision", "pendingDecision", "walkResponsiblePitcherID", "strikeoutResponsibleBatterID", "homeDesignatedHitterID", "awayDesignatedHitterID")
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
        // Swift clears the optional responsibility map on a half change. Its
        // replay distinguishes a missing map from an explicitly empty one.
        val switched = next.inning != game.inning || next.isTop != game.isTop
        for (key in listOf("runnerPitcherIDs", "unearnedRunnerIDs")) {
            val values = projected.array(key)
            if (values.isEmpty() && (switched || correcting && key !in state)) changes.remove(key)
            else if (key in state || values.isNotEmpty() ||
                key == "runnerPitcherIDs" && next.pitcher.id != game.pitcher.id ||
                command.kind in setOf("play", "runner")) changes[key] = values
        }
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
