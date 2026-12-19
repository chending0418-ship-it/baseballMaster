package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

private data class PlayerKey(val team: String, val player: String)
private data class Batting(val hits: Int, val atBats: Int)

// The host resolves permissions, aliases, time zones and source identities first.
// No "our team" flag: a completed observation has the very same two participants.
private data class GameFacts(
    val source: String, val date: String, val cup: String?, val status: String,
    val away: String, val home: String, val awayRuns: Int, val homeRuns: Int,
    val observation: Boolean, val batting: Map<PlayerKey, Batting>
)

internal fun localDate(value: String): String {
    require(value.length == 10 && value[4] == '-' && value[7] == '-')
    require(value.withIndex().all { (i, c) -> i == 4 || i == 7 || c in '0'..'9' })
    val year = value.take(4).toInt()
    val month = value.substring(5, 7).toInt()
    val day = value.takeLast(2).toInt()
    require(year > 0 && month in 1..12)
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val days = when (month) {
        2 -> if (leap) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    require(day in 1..days)
    return value
}

private fun game(row: JsonObject): GameFacts {
    row.only("id", "date", "cup", "status", "away", "home", "awayRuns", "homeRuns", "observation", "batting")
    val away = row.id("away")
    val home = row.id("home")
    require(away != home)
    val status = row.id("status")
    require(status in setOf("final", "scheduled", "inProgress", "practice"))
    val batting = mutableMapOf<PlayerKey, Batting>()
    for (entry in row.field("batting").jsonArray) {
        val line = entry.jsonObject
        line.only("team", "player", "hits", "atBats")
        val key = PlayerKey(line.id("team"), line.id("player"))
        require(key.team == away || key.team == home)
        val hits = line.integer("hits")
        val atBats = line.integer("atBats")
        require(atBats in 0..10000 && hits in 0..atBats)
        require(batting.put(key, Batting(hits, atBats)) == null)
    }
    val observed = row.field("observation").jsonPrimitive
    require(!observed.isString)
    return GameFacts(
        row.id("id"), localDate(row.id("date")), row.optionalId("cup"), status,
        away, home, row.integer("awayRuns").also { require(it in 0..10000) },
        row.integer("homeRuns").also { require(it in 0..10000) },
        requireNotNull(observed.booleanOrNull), batting
    )
}

// Integer half-up rounding across JVM and Native. Keep the unrounded counts as well.
private fun battingAverage(hits: Int, atBats: Int): JsonElement {
    if (atBats == 0) return JsonNull
    val milli = (hits.toLong() * 1000 + atBats / 2) / atBats
    return JsonPrimitive(if (milli == 1000L) "1.000" else "." + milli.toString().padStart(3, '0'))
}

internal fun statistics(request: JsonObject): JsonObject {
    request.only("version", "kind", "games", "query")
    val query = request.field("query").jsonObject
    query.only("team", "cup", "player", "from", "to")
    val team = query.optionalId("team")
    val cup = query.optionalId("cup")
    val player = query.optionalId("player")?.let { PlayerKey(requireNotNull(team), it) }
    val from = query.optionalId("from")?.let(::localDate)
    val to = query.optionalId("to")?.let(::localDate)
    require(from == null || to == null || from <= to)

    val games = linkedMapOf<String, GameFacts>()
    val rows = request.field("games").jsonArray
    require(rows.size <= 4096)
    for (row in rows) {
        val current = game(row.jsonObject)
        val prior = games.put(current.source, current)
        if (prior != null && prior != current) reject("SOURCE_CONFLICT")
    }
    val selected = games.values.filter { g ->
        g.status == "final" && (team == null || team == g.away || team == g.home) &&
            (cup == null || cup == g.cup) && (from == null || g.date >= from) && (to == null || g.date <= to)
    }
    return buildJsonObject {
        putJsonArray("ids") { selected.forEach { add(it.source) } }
        if (team != null) {
            var wins = 0
            var losses = 0
            var runs = 0
            var allowed = 0
            var hits = 0
            var atBats = 0
            for (g in selected) {
                val scored = if (team == g.away) g.awayRuns else g.homeRuns
                val conceded = if (team == g.away) g.homeRuns else g.awayRuns
                runs += scored
                allowed += conceded
                if (scored > conceded) wins++ else if (scored < conceded) losses++
                if (player != null) g.batting[player]?.let {
                    hits += it.hits
                    atBats += it.atBats
                }
            }
            put("wins", wins)
            put("losses", losses)
            put("ties", selected.size - wins - losses)
            put("runs", runs)
            put("allowed", allowed)
            if (player != null) {
                put("hits", hits)
                put("atBats", atBats)
                put("average", battingAverage(hits, atBats))
            }
        }
    }
}
