package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

internal fun Iterable<String>.strings() = JsonArray(map { JsonPrimitive(it) })

internal fun JsonObject.textOrEmpty(key: String): String {
    val str = this[key]?.jsonPrimitive ?: return ""
    require(str.isString && str.content.length <= 256)
    return str.content
}

internal fun JsonObject.flag(key: String): Boolean {
    val value = this[key]?.jsonPrimitive ?: return false
    require(!value.isString)
    return requireNotNull(value.booleanOrNull)
}

private fun JsonObject.ids(key: String) = this[key]?.jsonArray?.map { it.identifier() }?.toSet()

private class Identities(private val edges: Map<String, String>) {
    private val resolved = mutableMapOf<String, String>()

    init {
        for (id in edges.keys) {
            require(id.isNotBlank() && id.length <= 128)
            val path = mutableSetOf<String>()
            var cursor = id
            while (cursor in edges && cursor !in resolved) {
                if (!path.add(cursor)) reject("IDENTITY_CYCLE")
                cursor = edges.getValue(cursor)
            }
            val target = resolved[cursor] ?: cursor
            for (item in path) resolved[item] = target
        }
    }

    operator fun get(id: String) = resolved[id] ?: id
}

/** One immutable projection of a visible, confirmed source. No roster or play history on a list row. */
internal class SeasonMatch(val row: JsonObject, val source: String, calendar: VenueCalendar, team: (String) -> String) {
    val away = team(row.id("away"))
    val home = team(row.id("home"))
    val status = row.id("status")
    val mode = row.optionalId("mode") ?: "baseball"
    val date = calendar.matchDay(row, status == "scheduled")
    val awayRuns = row["awayRuns"]?.integer()
    val homeRuns = row["homeRuns"]?.integer()
    val pending = row["pending"]?.integer() ?: 0
    val coverage = row.ids("coverage")?.mapTo(mutableSetOf(), team)
    val incomplete = row.flag("incomplete")

    init {
        row.only("id", "source", "revision", "access", "date", "zone", "actualMs", "plannedMs", "mode", "status",
            "observation", "away", "home", "awayRuns", "homeRuns", "players", "pending", "incomplete", "coverage")
        if (away == home) reject("IDENTITY_CONFLICT")
        require(status in setOf("final", "scheduled", "inProgress", "practice"))
        require((row.longValue("revision") ?: 0L) >= 0)
        require(pending in 0..100_000)
        require(awayRuns == null || awayRuns in 0..10000)
        require(homeRuns == null || homeRuns in 0..10000)
        require(coverage == null || coverage.all { it == home || it == away })
    }

    fun summary() = buildJsonObject {
        put("id", row.id("id"))
        put("source", source)
        put("revision", row.longValue("revision") ?: 0L)
        put("away", away)
        put("home", home)
        put("status", status)
        put("mode", mode)
        put("observation", row.flag("observation"))
        date?.let { put("date", it) }
        awayRuns?.let { put("awayRuns", it) }
        homeRuns?.let { put("homeRuns", it) }
    }
}

/**
 * Identities are scoped to this invocation. In particular, a player number or a
 * team name is never an identity, and a cup never confers access to a source.
 */
internal class SeasonIndex(request: JsonObject) {
    private val teamIds = Identities(request["teamLinks"]?.jsonObject.orEmpty().mapValues { it.value.identifier() })
    private val playerIds: Map<String, Identities>
    private val names = linkedMapOf<String, String>()
    private val memberOf = mutableMapOf<String, String>()
    val matches: List<SeasonMatch>
    val cups: JsonArray

    fun team(id: String) = teamIds[id]
    fun player(team: String, id: String) = playerIds[team]?.get(id) ?: id
    fun cup(source: String) = memberOf[source]
    fun teams() = JsonArray(names.map { (id, name) -> buildJsonObject { put("id", id); put("name", name) } })

    init {
        val links = mutableMapOf<String, MutableMap<String, String>>()
        for (edge in request["playerLinks"]?.jsonArray.orEmpty()) {
            val row = edge.jsonObject
            row.only("team", "from", "to")
            val byPlayer = links.getOrPut(team(row.id("team"))) { mutableMapOf() }
            if (byPlayer.put(row.id("from"), row.id("to")) != null) reject("PLAYER_CONFLICT")
        }
        playerIds = links.mapValues { Identities(it.value) }
        for (entry in request["teams"]?.jsonArray.orEmpty()) {
            val row = entry.jsonObject
            row.only("id", "name")
            val id = row.id("id")
            val key = team(id)
            if (id == key || key !in names) names[key] = row.textOrEmpty("name")
        }

        val rows = request.field("games").jsonArray
        require(rows.size <= 10000)
        val visible = linkedMapOf<String, JsonObject>()
        val byId = mutableMapOf<String, String>()
        val metadata = setOf("id", "source", "access", "revision")
        for (item in rows) {
            val row = item.jsonObject
            when (row.id("access")) {
                "draft", "revoked" -> continue
                "local", "confirmed" -> Unit
                else -> reject("INVALID_ACCESS")
            }
            val id = row.id("id")
            val source = row.optionalId("source") ?: id
            val owner = byId.put(id, source)
            if (owner != null && owner != source) reject("SOURCE_CONFLICT")
            val previous = visible[source]
            if (previous != null) {
                // An explicit source link de-duplicates an unchanged copy. Never pick
                // a winner between contradictory official results by arrival time.
                if (previous - metadata != row - metadata) reject("SOURCE_CONFLICT")
                if (previous.id("access") == "local" || row.id("access") != "local") continue
            }
            visible[source] = row
        }

        val clock = VenueCalendar()
        matches = visible.map { (source, row) ->
            val game = SeasonMatch(row, source, clock, ::team)
            names.getOrPut(game.away) { "" }
            names.getOrPut(game.home) { "" }
            game
        }
        val known = mutableSetOf<String>()
        cups = buildJsonArray {
            for (item in request["cups"]?.jsonArray.orEmpty()) {
                val cup = item.jsonObject
                cup.only("id", "name", "members")
                val id = cup.id("id")
                require(known.add(id))
                val members = requireNotNull(cup.ids("members")).filter { it in visible }
                for (source in members) if (memberOf.put(source, id) != null) reject("CUP_CONFLICT")
                addJsonObject {
                    put("id", id)
                    put("name", cup.id("name"))
                    put("members", members.strings())
                }
            }
        }
    }
}

internal class SeasonFilter(query: JsonObject, private val index: SeasonIndex) {
    val team = query.optionalId("team")?.let(index::team)
    private val cup = query.optionalId("cup")
    private val mode = query.optionalId("mode")
    private val from = query.optionalId("from")?.let(::localDate)
    private val to = query.optionalId("to")?.let(::localDate)
    private val selected = query.ids("selected")
    private val summaryOnly = query.flag("summaryOnly")
    private val detailPlayer = query.optionalId("detailPlayer")

    init {
        query.only("team", "cup", "mode", "from", "to", "selected", "summaryOnly", "detailPlayer")
        require(from == null || to == null || from <= to)
        require(detailPlayer == null || (team != null && !summaryOnly))
    }

    fun accepted(game: SeasonMatch): Boolean {
        if (team != null && team != game.away && team != game.home) return false
        if (cup != null && cup != index.cup(game.source)) return false
        if (mode != null && mode != game.mode) return false
        if (from != null && (game.date == null || game.date < from)) return false
        if (to != null && (game.date == null || game.date > to)) return false
        return true
    }

    fun selected(source: String) = selected == null || source in selected
    fun details(id: String) = !summaryOnly && (detailPlayer == null || detailPlayer == id)
}
