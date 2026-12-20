package cc.baseballmaster.scoring.rules

import cc.baseballmaster.scoring.*
import kotlinx.serialization.json.*

internal fun JsonElement.strictBoolean(): Boolean {
    require(!jsonPrimitive.isString)
    return jsonPrimitive.boolean
}

/** Slots are one-based in the lab. Production identity and event history stay outside this adapter. */
internal fun opening(initial: JsonObject): Game {
    initial.only("mode", "inning", "innings", "top", "outs", "balls", "strikes", "bases", "batter",
        "awayRuns", "homeRuns", "halfRunLimit", "coachPitchLimit", "oneExtraFoul")
    val mode = GameMode.valueOf(initial.optionalId("mode") ?: "standard")
    val rules = Rules(
        mode = mode, innings = initial["innings"]?.integer() ?: 6,
        halfRunLimit = initial["halfRunLimit"]?.integer(),
        coachPitchLimit = initial["coachPitchLimit"]?.integer() ?: 6,
        oneExtraFoul = initial["oneExtraFoul"]?.strictBoolean() ?: true,
    )
    val inning = initial["inning"]?.integer() ?: 1
    val top = initial["top"]?.strictBoolean() ?: true
    val batter = initial["batter"]?.integer() ?: 1
    val bases = initial["bases"]?.jsonArray?.map { it.integer() } ?: listOf(0, 0, 0)
    val outs = initial["outs"]?.integer() ?: 0
    val home = initial["homeRuns"]?.integer() ?: 0
    val away = initial["awayRuns"]?.integer() ?: 0
    require(inning in 1..999 && outs in 0..2 && home in 0..9999 && away in 0..9999)
    require(batter in 1..rules.fielders && batter !in bases)
    require(bases.size == 3 && bases.all { it in 0..rules.fielders })
    fun team(id: String, name: String) = Team(id, name, (1..rules.fielders).map {
        Player("$id-$it", "第 $it 棒", "$it")
    })
    // Preloaded scores belong to a completed inning when one exists. They must
    // never deplete this half's run allowance or count as new RBIs.
    fun scores(total: Int) = List(maxOf(inning, rules.innings)) { if (it == 0) total else 0 }
    return MatchFactory.create("series", team("home", "海鹰"), team("away", "北岸"), rules).apply {
        this.inning = inning
        isTop = top
        this.outs = outs
        balls = initial["balls"]?.integer() ?: rules.initialBalls
        strikes = initial["strikes"]?.integer() ?: rules.initialStrikes
        if (isTop) awayBatterIndex = batter - 1 else homeBatterIndex = batter - 1
        this.bases = bases.map { if (it == 0) null else battingOrder[it - 1] }
        this.bases.filterNotNull().forEach { runnerPitcherIDs[it] = pitcher.id }
        homeRuns = home
        homeRunsByInning = scores(home)
        awayRuns = away
        awayRunsByInning = scores(away)
        require(remainingRuns > 0)
        validate()
    }
}

// Match historical commands only on the internal replay path. New bridge
// messages must not carry unrelated or contradictory fields that would be ignored.
private fun Game.command(raw: JsonObject): Command {
    val kind = raw.id("kind")
    when (kind) {
        "pitch" -> raw.only("kind", "pitch", "playRuling")
        "play" -> raw.only("kind", "outcome", "decisions", "fielding", "observation", "timingRunCounts",
            "followUps", "playRuling")
        "runner" -> raw.only("kind", "runnerKind", "decisions", "fielding", "runnerErrorResponsibility",
            "timingRunCounts", "pitch", "includesPitch", "followUps", "playRuling")
        "droppedThirdStrike" -> {
            require(strikes == 2)
            raw.only("kind", "decisions", "playRuling")
        }
        "violation" -> raw.only("kind", "runnerKind", "decisions")
        "adjudication" -> raw.only("kind", "runnerKind", "decisions", "adjudication")
        "illegal" -> {
            require(!("pitch" in raw && "outcome" in raw))
            raw.only("kind", "wasThrown", "penaltyApplied", "pitch", "outcome", "decisions",
                "observation", "fielding", "timingRunCounts")
        }
        "decision" -> {
            raw.only("kind", "flag")
            raw.field("flag").strictBoolean()
        }
        "finish", "clock" -> raw.only("kind", "text")
        "extraInning", "enableTB" -> raw.only("kind", "flag", "runnerBases")
        "placeTB" -> raw.only("kind", "position", "playerID")
        "hitByPitch", "intentionalWalk", "foulBunt", "endHalf", "reopen", "skipTB", "suspend" -> raw.only("kind")
        else -> reject("INVALID_ACTION")
    }
    val cmd = GameJson.decodeFromJsonElement<Command>(raw)
    if (kind == "runner" && cmd.pitch != null) require(cmd.hasRunnerPitch)
    if (kind == "extraInning" && !cmd.flag) require("runnerBases" !in raw)
    if (kind == "enableTB" || kind == "extraInning")
        require(cmd.runnerBases.isNotEmpty() && cmd.runnerBases.distinct() == cmd.runnerBases)
    if (kind == "play" && cmd.playRuling?.thirdOut == "tag" && MatchEngine.needsTiming(this, cmd)) {
        val touched = cmd.finalDecisions().filter { it.destination == 4 }.sortedByDescending { it.origin }
        if (touched.any { it.scoredBeforeThirdOut == null }) reject("TIMING_REQUIRED")
        require(touched.zipWithNext().none { (lead, next) ->
            lead.scoredBeforeThirdOut == false && next.scoredBeforeThirdOut == true
        })
        require(cmd.timingRunCounts == null || cmd.timingRunCounts == touched.any { it.scoredBeforeThirdOut == true })
    }
    return cmd
}

internal fun Game.submission(step: JsonObject): Command {
    val action = step.optionalId("action")
    require((action == null) == ("command" in step))
    require("before" !in step || action == "timingTag")
    val cmd = when (action) {
        null -> command(step.field("command").jsonObject)
        "ball", "calledStrike", "swingingStrike", "foul" -> Command("pitch", pitch = PitchAction.valueOf(action))
        "single", "double", "triple", "homeRun", "groundOut", "flyOut" -> Command("play", outcome = Outcome.valueOf(action))
        "hitByPitch", "intentionalWalk", "foulBunt", "endHalf", "reopen", "extraInning" -> Command(action)
        "fourthBallWP", "fourthBallPB" -> {
            require(bases.all { it != null } && balls == 3 && rules.mode == GameMode.standard)
            Command("pitch", pitch = PitchAction.ball,
                playRuling = PlayRuling(pitchCase = action, pitchAdvances = listOf(2, 4)))
        }
        "timingTag", "timingForce" -> timingPlay(step, action == "timingTag")
        "confirm" -> Command("decision", flag = pending() != "extra")
        "continue" -> Command("decision", flag = false)
        else -> reject("INVALID_ACTION")
    }
    if (isFinal && cmd.kind != "reopen") reject("FINAL_GAME")
    if (pendingDecision != null && cmd.kind != "decision") reject("PENDING_DECISION")
    if (requiresTiebreakPlacement && cmd.kind !in setOf("placeTB", "skipTB")) reject("PLACE_RUNNER")
    return cmd
}

/** Loaded, two outs. Distinguish a forced out at second from a tag after the
 * runner has safely reached second. No touch is inferred from an omitted answer. */
private fun Game.timingPlay(step: JsonObject, tag: Boolean): Command {
    require(outs == 2 && bases.all { it != null })
    val before = step["before"]?.jsonArray?.map { it.integer() }
    if (tag && before == null) reject("TIMING_REQUIRED")
    if (before != null) {
        require(before.distinct().size == before.size && before.all { it == 2 || it == 3 })
        require(2 !in before || 3 in before)
    }
    return Command(
        "play", outcome = if (tag) Outcome.single else Outcome.fieldersChoice,
        decisions = listOf(
            Decision(bases[2]!!, 3, 4, scoredBeforeThirdOut = before?.contains(3)),
            Decision(bases[1]!!, 2, 4, scoredBeforeThirdOut = before?.contains(2)),
            Decision(bases[0]!!, 1, if (tag) 2 else -1),
            Decision(batter.id, 0, 1),
        ),
        followUps = if (tag) listOf(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(1, 2, -1)), listOf(9, 5), 3))
            else emptyList(),
        playRuling = PlayRuling(thirdOut = if (tag) "tag" else "force"),
        timingRunCounts = !before.isNullOrEmpty(),
    )
}

private fun Game.pending() = when (pendingDecision) {
    null -> ""
    "runLimit" -> "half"
    "regulationHalf" -> if (homeRuns == awayRuns) "extra" else "finish"
    "walkOff" -> "finish"
    else -> error("Unknown decision")
}

private val Game.rbi get() = batting.values.sumOf { it.runsBattedIn }

internal fun Game.eventSince(old: Game, action: String, raw: Command, full: Boolean) = buildJsonObject {
    val event = entries.last()
    put("id", event.id)
    put("at", raw.at)
    put("action", action)
    put("runs", homeRuns + awayRuns - old.homeRuns - old.awayRuns)
    put("rbi", rbi - old.rbi)
    put("notation", event.notation)
    if (full) {
        put("input", Json.encodeToJsonElement(raw))
        put("decision", Json.encodeToJsonElement(event))
    }
}

internal fun Game.summary(events: List<JsonObject>, full: Boolean) = buildJsonObject {
    put("inning", inning)
    put("top", isTop)
    put("outs", outs)
    put("balls", balls)
    put("strikes", strikes)
    put("bases", JsonArray(bases.map { JsonPrimitive(if (it == null) 0 else battingOrder.indexOf(it) + 1) }))
    put("batter", batterIndex + 1)
    put("awayRuns", awayRuns)
    put("homeRuns", homeRuns)
    put("pitches", totalPitches)
    put("rbi", rbi)
    put("walks", batting.values.sumOf { it.walks })
    put("wildPitches", pitching.values.sumOf { it.wildPitches })
    put("passedBalls", reportFielding.values.sumOf { it.passedBalls ?: 0 })
    put("pending", pending())
    put("final", isFinal)
    put("revision", revision)
    put("lastRuns", events.lastOrNull()?.integer("runs") ?: 0)
    put("events", JsonArray(events))
    if (full) put("state", GameJson.encodeToJsonElement(this@summary))
}
