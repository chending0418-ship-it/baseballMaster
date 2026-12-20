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
    // Team publications are a separate, read-only projection. A local group
    // never moves a game out of a team's tournament or duplicates its totals.
    private val published = mutableMapOf<String, Set<String>>()
    private val matches: List<SeasonMatch>
    private val archives = mutableMapOf<String, Map<String, SeasonMatch>>()
    val conflictingSources: Int
    val cups: JsonArray

    fun visit(query: SeasonFilter, consume: (SeasonMatch) -> Unit) {
        for (original in matches) {
            // Resolve one representation before filtering. Even an opponent who appears
            // on both copies, and an unfiltered cup, receive exactly one game.
            val game = query.team?.let { archives[original.source]?.get(it) } ?: original
            if (query.accepted(game)) consume(game)
        }
    }

    fun team(id: String) = teamIds[id]
    fun player(team: String, id: String) = playerIds[team]?.get(id) ?: id
    fun includes(cup: String, source: String) = memberOf[source] == cup || published[cup]?.contains(source) == true
    fun teams() = JsonArray(names.map { (id, name) -> buildJsonObject { put("id", id); put("name", name) } })

    // Only accepted sources and their authorized per-game aliases can supply a
    // participant. Never infer one from the active scoring team or a display name.
    private val sidesBySource by lazy {
        matches.associate { game ->
            game.source to buildList {
                add(game.away)
                add(game.home)
                archives[game.source]?.let { addAll(it.keys) }
            }
        }
    }
    private val cupsByTeam by lazy {
        val ids = mutableMapOf<String, MutableSet<String>>()
        for ((source, cup) in memberOf) {
            for (side in sidesBySource[source].orEmpty()) ids.getOrPut(side) { linkedSetOf() }.add(cup)
        }
        for ((cup, sources) in published) for (source in sources) {
            for (side in sidesBySource[source].orEmpty()) ids.getOrPut(side) { linkedSetOf() }.add(cup)
        }
        ids
    }

    fun cupIds(team: String) = cupsByTeam[teamIds[team]].orEmpty().toList()

    fun participants(sources: List<String>, preferred: String?): CupParticipants {
        val counts = linkedMapOf<String, Int>()
        var games = 0
        for (source in sources.distinct()) {
            val sides = sidesBySource[source] ?: continue
            games++
            for (side in sides) counts[side] = (counts[side] ?: 0) + 1
        }
        val suggestion = preferred?.let(::team)?.takeIf { it in counts }
            ?: counts.entries.singleOrNull { it.value == games }?.key
        return CupParticipants(counts.keys.toList(), suggestion)
    }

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
        val confirmed = mutableSetOf<String>()
        val copies = mutableMapOf<String, MutableList<JsonObject>>()
        val conflicts = mutableSetOf<String>()
        val isolate = request.flag("isolateSourceConflicts")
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
            if (row.id("access") == "confirmed") confirmed += source
            val owner = byId.put(id, source)
            if (owner != null && owner != source) {
                if (!isolate) reject("SOURCE_CONFLICT")
                conflicts += owner
                conflicts += source
            }
            val previous = visible[source]
            if (previous == null) visible[source] = row
            else {
                // A published final can use the shared roster's team and player IDs.
                // Keep those aliases scoped to this source, never the whole directory.
                val localFirst = previous.id("access") != "local" && row.id("access") == "local"
                if (localFirst) visible[source] = row
                copies.getOrPut(source) { mutableListOf() }.add(if (localFirst) previous else row)
            }
        }

        val clock = VenueCalendar()
        matches = visible.mapNotNull { (source, row) ->
            if (source in conflicts) return@mapNotNull null
            val game = SeasonMatch(row, source, clock, ::team)
            val variants = copies[source]
            if (variants != null) {
                val alternatives = mutableMapOf<String, SeasonMatch>()
                for (copy in variants) {
                    if (row - metadata == copy - metadata) continue
                    val other = SeasonMatch(copy, source, clock, ::team)
                    // Identity remapping is meaningful only for an explicitly linked,
                    // completed archive. A matching date or team name alone is never a link.
                    val linked = copy.id("access") == "confirmed" && copy.optionalId("source") == source &&
                        row.id("id") != copy.id("id") && game.status == "final" && other.status == "final" &&
                        game.date == other.date && game.mode == other.mode &&
                        row.flag("observation") == copy.flag("observation") &&
                        game.homeRuns != null && game.awayRuns != null &&
                        game.homeRuns == other.homeRuns && game.awayRuns == other.awayRuns &&
                        (game.home == other.home || game.away == other.away) &&
                        (row.id("access") == "local" || game.home != other.home || game.away != other.away)
                    if (!linked) { conflicts += source; break }
                    for (side in listOf(other.away, other.home)) {
                        if (side == game.home || side == game.away) continue
                        if (side in alternatives) { conflicts += source; break }
                        alternatives[side] = other
                    }
                }
                if (source in conflicts) {
                    if (!isolate) reject("SOURCE_CONFLICT")
                    return@mapNotNull null
                }
                if (alternatives.isNotEmpty()) {
                    archives[source] = alternatives
                    for (side in alternatives.keys) names.getOrPut(side) { "" }
                }
            }
            names.getOrPut(game.away) { "" }
            names.getOrPut(game.home) { "" }
            game
        }
        conflictingSources = conflicts.size
        val known = mutableSetOf<String>()
        cups = buildJsonArray {
            fun appendGroups(key: String, shared: Boolean) {
                for (item in request[key]?.jsonArray.orEmpty()) {
                    val cup = item.jsonObject
                    cup.only("id", "name", "members")
                    val id = cup.id("id")
                    require(known.add(id))
                    val members = requireNotNull(cup.ids("members")).filter {
                        it in visible && it !in conflicts && (!shared || it in confirmed)
                    }
                    if (shared) {
                        published[id] = members.toSet()
                    } else {
                        for (source in members) if (memberOf.put(source, id) != null) reject("CUP_CONFLICT")
                    }
                    addJsonObject {
                        put("id", id)
                        put("name", cup.id("name"))
                        put("members", members.strings())
                    }
                }
            }
            appendGroups("cups", false)
            appendGroups("sharedCups", true)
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
        if (cup != null && !index.includes(cup, game.source)) return false
        if (mode != null && mode != game.mode) return false
        if (from != null && (game.date == null || game.date < from)) return false
        if (to != null && (game.date == null || game.date > to)) return false
        return true
    }

    fun selected(source: String) = selected == null || source in selected
    fun details(id: String) = !summaryOnly && (detailPlayer == null || detailPlayer == id)
}
