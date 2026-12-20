package cc.baseballmaster.scoring.rules

import cc.baseballmaster.scoring.*
import kotlinx.serialization.json.*

/** Read an already authorized game snapshot. No checkpoint replay, storage access or score changes. */
class ResponsibilityEngine {
    fun evaluate(input: String): String = try {
        require(input.length <= 32 * 1024 * 1024 && input.hasBoundedDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        request.only("version", "state", "source", "access", "observation")
        if (request.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        val access = request.optionalId("access") ?: "local"
        if (access !in setOf("local", "confirmed")) reject("ACCESS_DENIED")
        val game = GameJson.decodeFromJsonElement<Game>(request.field("state"))
        val observation = if ("observation" in request) request.flag("observation")
            else game.ourTeamID == null && game.home.isOpponent && game.away.isOpponent
        val result = game.responsibilityFacts(request.optionalId("source") ?: game.id, access, observation)
        buildJsonObject {
            put("ok", true)
            put("result", result)
        }.toString()
    } catch (e: ProbeRejection) {
        failure(e.code)
    } catch (_: Exception) {
        failure("INVALID_INPUT")
    }

    private fun failure(code: String) = buildJsonObject {
        put("ok", false)
        put("error", code)
    }.toString()
}

private fun Game.validateResponsibility(source: String) {
    validate()
    validateRulingCopies()
    require(revision >= 0 && cursor in 0..journal.size && inning in 1..999)
    require(homeRuns <= 10_000 && awayRuns <= 10_000 && !(isFinal && isScheduled))
    require(homeRunsByInning.size <= 999 && awayRunsByInning.size <= 999)
    require(homeRunsByInning.sumOf { it.toLong() } == homeRuns.toLong())
    require(awayRunsByInning.sumOf { it.toLong() } == awayRuns.toLong())
    require(entries.size <= 100_000)
    val players = home.players + away.players
    val ids = players.mapTo(mutableSetOf()) { it.id }
    require(ids.size <= 1_024)
    require((listOf(source, id, home.id, away.id, playedTimeZoneID) + ids).all { it.isNotBlank() && it.length <= 128 })
    require(players.all { it.name.length <= 256 && it.number.length <= 256 })
    require(ids.containsAll(batting.keys + pitching.keys + reportFielding.keys + exitedPlayers + pitcherInnings.keys))
    require(ids.containsAll(runnerPitcherIDs.values))
    listOfNotNull(walkResponsiblePitcherID, strikeoutResponsibleBatterID).forEach { require(it in ids) }
    require(listOfNotNull(rules.pitchLimit, rules.pitchWarningRemaining, rules.pitcherInningsLimit).all { it >= 0 })
    require(pitcherInnings.values.all { used -> used.all { it in 1..inning } } || !pitcherInningUsageCurrent)
    val active = journal.take(cursor).associateBy { it.id }
    require(active.size == cursor && entries.map { it.id }.distinct().size == entries.size)
    for (event in entries) {
        require(event.inning in 1..999 && event.id.isNotBlank())
        active[event.id]?.let { require(it.command.earnedRunVersion == event.earnedRunVersion) }
    }
}

private fun Game.ownerFacts() = buildJsonObject {
    val active = bases.filterNotNull().toSet()
    put("batterID", batter.id)
    if (rules.mode != GameMode.coachPitch) {
        put("pitcherID", pitcher.id)
        walkResponsiblePitcherID?.let { put("walkResponsiblePitcherID", it) }
        put("runnerPitcherIDs", JsonObject(runnerPitcherIDs
            .filterKeys { it in active }.mapValues { JsonPrimitive(it.value) }))
    }
    strikeoutResponsibleBatterID?.let { put("strikeoutResponsibleBatterID", it) }
    put("automaticRunnerIDs", automaticRunnerIDs.filter { it in active }.sorted().strings())
    put("unearnedRunnerIDs", unearnedRunnerIDs.filter { it in active }.sorted().strings())
}

private fun Game.halfFacts() = buildJsonArray {
    if (isScheduled) return@buildJsonArray
    val byHalf = entries.groupBy { it.inning to it.isTop }
    for (number in 1..inning) for (top in listOf(true, false)) {
        if (number == inning && isTop && !top) continue
        val events = byHalf[number to top].orEmpty()
        val runs = (if (top) awayRunsByInning else homeRunsByInning).getOrNull(number - 1)
        addJsonObject {
            put("inning", number)
            put("top", top)
            if (runs != null) put("runs", runs)
            put("pending", events.count { it.needsReview })
        }
    }
}

internal fun Game.responsibilityFacts(
    source: String = id,
    access: String = "local",
    observation: Boolean = ourTeamID == null && home.isOpponent && away.isOpponent,
): JsonObject {
    val teams = when (access) {
        "local" -> listOf(away, home)
        "confirmed" -> listOf(listOf(away, home).singleOrNull { it.id == ourTeamID } ?: reject("ACCESS_DENIED"))
        else -> reject("ACCESS_DENIED")
    }
    validateResponsibility(source)
    val visible = teams.mapTo(mutableSetOf()) { it.id }
    val facts = seasonParticipants(teams)
    val usage = pitcherUsage()
    return buildJsonObject {
        put("game", seasonGame(source, access, observation, facts))
        put("teams", JsonArray(facts.map { it.totals(source) }))
        put("usage", JsonArray(usage.filter { it.jsonObject.id("team") in visible }))
        if (access == "local" && !isScheduled) put("owners", ownerFacts())
        put("halves", halfFacts())
        putJsonArray("pending") {
            for (event in entries.filter { it.needsReview }) addJsonObject {
                put("id", event.id)
                put("inning", event.inning)
                put("top", event.isTop)
                put("catcher", event.catcherAttributionPending)
                put("earnedRuns", event.needsEarnedRunReview)
                put("split", event.needsSplitEarnedReview)
                if (access == "local" && event.needsEarnedRunReview)
                    put("charges", GameJson.encodeToJsonElement(event.earnedReviewPitchers))
            }
        }
    }
}
