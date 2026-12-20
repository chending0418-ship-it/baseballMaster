package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

/** Offline read-only projection. No account state, persistable cache or callbacks. */
class SeasonEngine {
    fun evaluate(input: String): String = guardSeason(::failure) {
        val request = parse(input)
        render(SeasonIndex(request), request.field("query").jsonObject)
    }

    /** Prepare only an already-authorized snapshot. Hosts discard this object whenever
     * visible sources, revisions, permissions or group membership change. */
    fun prepare(input: String): PreparedSeason = guardSeason({ PreparedSeason(null, failure(it)) }) {
        PreparedSeason(SeasonIndex(parse(input)), null)
    }

    private fun parse(input: String): JsonObject {
        require(input.length <= 32 * 1024 * 1024 && input.hasBoundedDepth())
        val request = Json.parseToJsonElement(input).jsonObject
        if (request.integer("version") != 1) reject("UNSUPPORTED_VERSION")
        request.only("version", "teams", "cups", "sharedCups", "teamLinks", "playerLinks", "games", "query", "isolateSourceConflicts")
        return request
    }
}

/** One immutable index, fresh counters per query. No global cache across users or windows. */
class PreparedSeason internal constructor(private val index: SeasonIndex?, private val error: String?) {
    /** Choices are independent of date, mode and the checked subset of games. */
    fun cupIds(team: String): List<String> = index?.cupIds(team).orEmpty()

    /** Also works for an edit that has not yet been persisted. */
    fun participants(sources: List<String>, preferred: String?): CupParticipants =
        index?.participants(sources, preferred) ?: CupParticipants(emptyList(), null)

    fun evaluate(query: String): String = error ?: guardSeason(::failure) {
        require(query.length <= 32 * 1024 * 1024 && query.hasBoundedDepth())
        render(checkNotNull(index), Json.parseToJsonElement(query).jsonObject)
    }
}

class CupParticipants internal constructor(val teamIds: List<String>, val suggestedTeam: String?)

private fun render(index: SeasonIndex, request: JsonObject): String {
    val query = SeasonFilter(request, index)
    val result = SeasonResult(index, query)
    index.visit(query, result::visit)
    return buildJsonObject {
        put("ok", true)
        put("result", result.render())
    }.toString()
}

private inline fun <T> guardSeason(onError: (String) -> T, run: () -> T): T = try {
    run()
} catch (failure: ProbeRejection) {
    onError(failure.code)
} catch (_: IllegalArgumentException) {
    onError("INVALID_INPUT")
} catch (_: IllegalStateException) {
    onError("INVALID_INPUT")
}

private fun failure(code: String) = buildJsonObject {
    put("ok", false)
    put("error", code)
}.toString()

private class SeasonResult(private val index: SeasonIndex, private val query: SeasonFilter) {
    private val rows = mutableListOf<JsonObject>()
    private val selected = mutableListOf<String>()
    private val counted = mutableListOf<String>()
    private val excluded = mutableListOf<JsonObject>()
    private val players = linkedMapOf<String, SeasonPlayer>()
    private val totals = SeasonMetrics()
    private var wins = 0
    private var losses = 0
    private var ties = 0
    private var runs = 0
    private var allowed = 0
    private var pending = 0
    private var incomplete = 0

    fun visit(game: SeasonMatch) {
        rows += game.summary()
        val source = game.source
        if (!query.selected(source)) return
        selected += source
        if (game.status != "final" || game.homeRuns == null || game.awayRuns == null) {
            excluded += buildJsonObject {
                put("source", source)
                put("reason", if (game.status != "final") game.status else "missingScore")
            }
            return
        }
        counted += source
        pending += game.pending
        val team = query.team ?: return // a whole-cup query counts each game only once
        val home = team == game.home
        val scored = if (home) game.homeRuns else game.awayRuns
        val conceded = if (home) game.awayRuns else game.homeRuns
        runs += scored
        allowed += conceded
        when {
            scored > conceded -> wins++
            scored < conceded -> losses++
            else -> ties++
        }
        var hasDetails = false
        val people = game.row["players"]?.jsonArray.orEmpty()
        require(people.size <= 1024)
        for (entry in people) {
            val row = entry.jsonObject
            row.only("team", "id", "name", "number", "batting", "pitching", "fielding", "points")
            val side = index.team(row.id("team"))
            require(side == game.home || side == game.away)
            if (side != team) continue
            val id = index.player(team, row.id("id"))
            players.getOrPut(id) { SeasonPlayer(id, query.details(id)) }.add(source, row)
            totals.add(source, row)
            if (!hasDetails) hasDetails = listOf("batting", "pitching", "fielding").any { category ->
                row[category]?.jsonObject?.values?.any { it !is JsonNull } == true
            }
        }
        if (game.incomplete || !hasDetails || (game.coverage != null && team !in game.coverage)) incomplete++
    }

    fun render() = buildJsonObject {
        put("teams", index.teams())
        put("cups", index.cups)
        if (index.conflictingSources > 0) put("conflictingSources", index.conflictingSources)
        put("matches", JsonArray(rows))
        put("selectedIds", selected.strings())
        put("ids", counted.strings())
        put("excluded", JsonArray(excluded))
        put("wins", wins)
        put("losses", losses)
        put("ties", ties)
        put("runs", runs)
        put("allowed", allowed)
        put("pending", pending)
        put("incomplete", incomplete)
        put("players", JsonArray(players.values.map { it.result() }))
        put("totals", totals.values())
    }
}
