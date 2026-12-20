package cc.baseballmaster.scoring.rules

import cc.baseballmaster.scoring.SeasonMetrics
import cc.baseballmaster.scoring.strings
import kotlinx.serialization.json.*

internal data class TeamParticipation(
    val team: String,
    val players: List<JsonObject>,
    val covered: Boolean,
    val hits: Int,
    val errors: Int,
    val runs: Int,
) {
    fun totals(source: String) = buildJsonObject {
        put("team", team)
        put("runs", runs)
        put("hits", hits)
        put("errors", errors)
        val metrics = SeasonMetrics()
        for (person in players) metrics.add(source, person)
        put("totals", metrics.values())
    }
}

/** Keep only observed point locations. A named region has no measured coordinates. */
private fun Game.pointsByBatter() = entries.mapNotNull { entry ->
    val player = entry.batterID ?: return@mapNotNull null
    if (entry.kind != "play" && !(entry.kind == "illegal" && entry.outcome != null)) return@mapNotNull null
    val point = entry.observation ?: return@mapNotNull null
    if (point.precision != "point") return@mapNotNull null
    point.validate(rules)
    player to buildJsonObject {
        put("x", requireNotNull(point.x))
        put("y", requireNotNull(point.y))
        put("label", entry.outcome?.title ?: entry.notation.ifBlank { "结果未注明" })
    }
}.groupBy({ it.first }, { it.second })

/** Match the native participant policy, including retired players who no longer occupy a slot. */
internal fun Game.seasonParticipants(teams: List<Team>): List<TeamParticipation> {
    val defense = reportFielding
    val points = pointsByBatter()
    val recorded = batting.keys + pitching.keys + defense.keys + exitedPlayers
    val played = !isScheduled && (openingPitchRecorded || recorded.isNotEmpty() || totalPitches > 0 || points.isNotEmpty())
    return teams.map { team ->
        val atHome = team.id == home.id
        val order = (if (atHome) homeOrder else awayOrder) ?: team.players.map { it.id }
        val positions = (if (atHome) homePositions else awayPositions)?.values
            ?: team.players.take(rules.fielders).map { it.id }
        val roster = team.players.associateBy { it.id }
        val ids = if (!played) emptyList() else
            (order + roster.keys.filter { it in recorded || it in positions }).distinct()
        val people = ids.map { id ->
            val person = roster.getValue(id)
            buildJsonObject {
                put("team", team.id)
                put("id", id)
                put("name", person.name)
                put("number", person.number)
                batting[id]?.let { put("batting", GameJson.encodeToJsonElement(it)) }
                if (rules.mode != GameMode.coachPitch)
                    pitching[id]?.let { put("pitching", GameJson.encodeToJsonElement(it)) }
                defense[id]?.let { put("fielding", GameJson.encodeToJsonElement(it)) }
                points[id]?.let { put("points", JsonArray(it)) }
            }
        }
        TeamParticipation(
            team.id, people,
            !statisticsIncomplete && !incompletePrefix && ids.size >= rules.fielders && ids.any { it in batting },
            if (atHome) homeHits else awayHits,
            if (atHome) homeErrors else awayErrors,
            if (atHome) homeRuns else awayRuns,
        )
    }
}

/** A single C games[] object. Query scope, identity links and cups belong to the authorized host. */
internal fun Game.seasonGame(
    source: String,
    access: String,
    observation: Boolean,
    teams: List<TeamParticipation>,
): JsonObject = buildJsonObject {
    val status = when {
        practice -> "practice"
        isScheduled -> "scheduled"
        isFinal -> "final"
        else -> "inProgress"
    }
    put("id", id)
    put("source", source)
    put("revision", revision)
    put("access", access)
    put("status", status)
    put("mode", if (rules.mode == GameMode.standard) "baseball" else rules.mode.name)
    put("zone", playedTimeZoneID)
    scheduledAt?.let { put("plannedMs", it) }
    if (!isScheduled) {
        (playedAt ?: startedAt ?: scheduledAt ?: createdAt.takeIf { it > 0 })?.let { put("actualMs", it) }
        put("awayRuns", awayRuns)
        put("homeRuns", homeRuns)
    }
    put("away", away.id)
    put("home", home.id)
    put("observation", observation)
    put("pending", entries.count { it.needsReview })
    put("incomplete", statisticsIncomplete || incompletePrefix)
    if (status == "final") {
        put("coverage", teams.filter { it.covered }.map { it.team }.strings())
        val players = teams.flatMap { it.players }
        if (players.isNotEmpty()) put("players", JsonArray(players))
    }
}
