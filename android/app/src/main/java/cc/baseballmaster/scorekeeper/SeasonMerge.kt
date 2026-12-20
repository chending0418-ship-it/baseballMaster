package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*

internal fun DeviceSnapshot.seasonSubjects(writers: Set<String> = emptySet()) = SeasonSubjects.native(
    teams.map { GameJson.decodeFromString<Team>(it.payload) }, games.map { it.readGame() }, writers,
)

internal data class SeasonDecision(val book: SeasonBook, val changed: Boolean, val summary: String)

/**
 * The plan is part of the exact preview rechecked in the Room transaction. Never infer matches
 * from names, timestamps, foreign identity hints, or a bare game ID. Both identities and games
 * must have passed the normal import review before their links become eligible.
 */
internal data class SeasonMerge(
    val current: SeasonBook,
    val incoming: SeasonBook,
    val local: SeasonSubjects,
    val source: SeasonSubjects,
    val replacements: Map<String, String>,
    val verified: Set<String>,
    val blocked: Set<String> = emptySet(),
) {
    fun decide(rows: List<MergeRow>, selected: Set<String>): SeasonDecision {
        val allowed = rows.filter { !it.personal && it.id !in blocked &&
            (it.status == MergeStatus.DUPLICATE && it.identical || it.status.selectable && it.id in selected) }.mapTo(hashSetOf()) { it.id }
        val games = source.games.filterKeys { it in allowed }
        val participants = games.values.flatMapTo(hashSetOf()) { listOf(it.home.team, it.away.team) }
        val unselected = (source.games - allowed).values.flatMapTo(hashSetOf()) { listOf(it.home.team, it.away.team) }
        fun mapped(id: String) = replacements[id] ?: id
        val eligible = source.rosters.filterKeys { id ->
            id in verified && (id in participants || id !in unselected && mapped(id) in local.rosters)
        }
        val accepted = SeasonSubjects(eligible, games)
        val eligibleBook = accepted.resolve(incoming, strict = false, keepEmpty = false)
        fun side(team: SeasonSide) = SeasonSide(mapped(team.team), team.players.mapTo(hashSetOf(), ::mapped))
        val additions = games.filterKeys { it in selected }.mapValues { (_, match) ->
            SeasonMatchSides(side(match.away), side(match.home))
        }
        val rosters = eligible.entries.filter { it.key in participants }.associate {
            mapped(it.key) to it.value.mapTo(hashSetOf(), ::mapped)
        }
        val target = SeasonSubjects(rosters + local.rosters, local.games + additions)
        val cups = current.cups.associateByTo(linkedMapOf()) { it.id.seasonKey() }
        val names = current.cups.mapTo(hashSetOf()) { it.name }
        val owners = current.cups.flatMap { cup -> cup.members.map { it.seasonKey() to cup.id.seasonKey() } }.toMap()
        var conflicts = 0
        var changedCups = 0
        var changedMatches = 0
        for (cup in eligibleBook.cups) {
            val existing = cups[cup.id]
            if ((existing != null && existing.name != cup.name) || (existing == null && cup.name in names)) {
                conflicts++
                continue
            }
            val new = cup.members.filter { member ->
                val owner = owners[member.seasonKey()]
                if (owner != null && owner != cup.id) conflicts++
                owner == null
            }
            if (new.isEmpty()) continue
            names += cup.name
            cups[cup.id] = (existing ?: cup).copy(members = existing?.members.orEmpty() + new)
            changedCups++
            changedMatches += new.size
        }
        val teams = current.teamLinks.toMutableMap()
        val destinations = teams.values.toMutableSet()
        val players = current.playerLinks.toMutableList()
        val playerTeams = players.mapTo(hashSetOf()) { it.team }
        for ((from, to) in eligibleBook.teamLinks.toSortedMap()) {
            val a = mapped(from)
            val b = mapped(to)
            if (a == b || teams[a] == b) continue
            if (a in teams || a in destinations || b in teams || a in playerTeams ||
                !target.knowsTeam(a) || !target.knowsTeam(b)) {
                conflicts++
                continue
            }
            teams[a] = b
            destinations += b
        }
        val linked = players.toMutableSet()
        val from = players.mapTo(hashSetOf()) { it.team to it.from }
        val to = players.mapTo(hashSetOf()) { it.team to it.to }
        for (link in eligibleBook.playerLinks) {
            val edge = SeasonLink(mapped(link.team), mapped(link.from), mapped(link.to))
            if (edge.from == edge.to || edge in linked) continue
            val key = edge.team to edge.from
            val value = edge.team to edge.to
            if (edge.team in teams || key in from || value in from || key in to || !target.owns(edge, teams)) {
                conflicts++
                continue
            }
            players.add(edge)
            linked += edge
            from += key
            to += value
        }
        var result = SeasonBook(cups.values.toList(), teams, players)
        var links = teams.size + players.size - current.teamLinks.size - current.playerLinks.size
        if (links > 0 && runCatching { target.validate(result) }.isFailure) {
            // A valid association from another device may collapse opponents or appearances here.
            // Keep every local identity and all independently confirmed tournament memberships.
            conflicts += links
            links = 0
            result = current.copy(cups = result.cups)
        }
        val skipped = incoming.cups.sumOf { it.members.size } - eligibleBook.cups.sumOf { it.members.size } +
            incoming.teamLinks.size + incoming.playerLinks.size - eligibleBook.teamLinks.size - eligibleBook.playerLinks.size
        val summary = listOfNotNull(
            if (changedCups > 0) "合并 $changedCups 个赛会（新增 $changedMatches 场归属）" else null,
            if (links > 0) "新增 $links 条身份关联" else null,
            if (conflicts > 0) "$conflicts 项冲突保留本机" else null,
            if (skipped > 0) "$skipped 项未确认，暂不合并" else null,
        ).joinToString("，").ifEmpty { "赛会和身份关联与本机一致" }
        return SeasonDecision(result, result != current, summary)
    }
}

internal fun seasonMerge(
    local: DeviceSnapshot, book: SeasonBook, source: SeasonSubjects, identities: List<MergeIdentities>,
): SeasonMerge {
    val ids = source.rosters.flatMap { (team, players) -> players + team }.toSet()
    val replacements = ids.mapNotNull { id ->
        val matches = identities.map { it.mapped(id) }.filterNot { it == id }.distinct()
        require(matches.size <= 1) { "身份对应不一致，请分别核对来源" }
        matches.firstOrNull()?.let { id to it }
    }.toMap()
    val saved = local.teams.associate { it.id to GameJson.decodeFromString<Team>(it.payload) }
    val participants = source.games.values.flatMapTo(hashSetOf()) { listOf(it.away.team, it.home.team) }
    val verified = source.rosters.keys.filterTo(hashSetOf()) { id ->
        identities.any { it.hasResolved(id) } || id !in participants && saved[id]?.source == "local"
    }
    return SeasonMerge(local.seasonBook ?: SeasonBook(), book, local.seasonSubjects(), source, replacements, verified)
}
