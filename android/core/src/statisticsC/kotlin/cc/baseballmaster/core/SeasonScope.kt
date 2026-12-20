package cc.baseballmaster.core

import cc.baseballmaster.scoring.live.statistics.SeasonEngine
import cc.baseballmaster.scoring.live.statistics.PreparedSeason
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class SeasonCup(val id: String, val name: String, val members: Set<String>)

@Serializable
data class SeasonLink(val team: String, val from: String, val to: String)

@Serializable
data class SeasonBook(
    val cups: List<SeasonCup> = emptyList(),
    val teamLinks: Map<String, String> = emptyMap(),
    val playerLinks: List<SeasonLink> = emptyList(),
) {
    init {
        require(cups.map { it.id }.distinct().size == cups.size)
        require(cups.all { it.name.isNotBlank() && it.id.isNotBlank() })
        val members = cups.flatMap { it.members }
        require(members.size == members.distinct().size)
        require(teamLinks.none { (from, to) -> from == to || to in teamLinks })
        val sources = playerLinks.mapTo(hashSetOf()) { it.team to it.from }
        require(sources.size == playerLinks.size)
        require(playerLinks.none { it.team to it.to in sources })
    }

    fun conflicting(cup: SeasonCup) = cups.filter { it.id != cup.id && it.members.any(cup.members::contains) }

    fun save(cup: SeasonCup, confirmed: Boolean = false): SeasonBook {
        require(confirmed || conflicting(cup).isEmpty()) { "比赛已在其他赛会，请确认转入" }
        return copy(cups = cups.filterNot { it.id == cup.id }.map {
            it.copy(members = it.members - cup.members)
        } + cup.copy(name = cup.name.trim()))
    }

    fun delete(id: String) = copy(cups = cups.filterNot { it.id == id })
    fun team(id: String) = teamLinks[id] ?: id
    fun player(team: String, id: String) = playerLinks.firstOrNull { it.team == team && it.from == id }?.to ?: id
}

@Serializable
data class SeasonQuery(
    val team: String? = null,
    val cup: String? = null,
    val from: String? = null,
    val to: String? = null,
    val mode: String? = null,
    val selected: Set<String>? = null,
    val summaryOnly: Boolean = false,
    val detailPlayer: String? = null,
) {
    fun forCup(id: String?) = SeasonQuery(team = team, cup = id)
    fun forPeriod(start: String?, end: String?) = if (start == from && end == to) this
        else copy(from = start, to = end, selected = null)
    fun forMode(value: String?) = if (value == mode) this else copy(mode = value, selected = null)
    val calendarYear: Int? get() = from?.take(4)?.toIntOrNull()?.takeIf {
        from == "$it-01-01" && to == "$it-12-31"
    }
}

fun JsonObject.seasonText(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
fun JsonObject.seasonRows(key: String) = this[key]?.jsonArray.orEmpty().map { it.jsonObject }
fun JsonObject.seasonIds(key: String) = this[key]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
fun JsonObject.seasonLine(key: String) = this[key]?.jsonObject ?: JsonObject(emptyMap())
fun JsonObject.seasonInt(key: String) = getValue(key).jsonPrimitive.int

class SeasonResult(val raw: JsonObject, val query: SeasonQuery) {
    val matches = raw.seasonRows("matches")
    val selected = raw.seasonIds("selectedIds")
    val ids = raw.seasonIds("ids")
    val excluded = raw.seasonRows("excluded").associate { it.getValue("source").jsonPrimitive.content to
        it.getValue("reason").jsonPrimitive.content }
    val counted = matches.associateBy { requireNotNull(it.seasonText("source")) }.let { index -> ids.map(index::getValue) }
    val players = raw.seasonRows("players")
    val totals = raw.seasonLine("totals")
    val conflictingSources = raw["conflictingSources"]?.jsonPrimitive?.int ?: 0
    val missing = raw.getValue("incomplete").jsonPrimitive.int
    val pending = raw.getValue("pending").jsonPrimitive.int
    val names = raw.seasonRows("teams").associate { it.getValue("id").jsonPrimitive.content to it.getValue("name").jsonPrimitive.content }
    fun name(id: String?) = names[id] ?: "未记录"
    val label get() = name(query.team)
    val title: String get() = buildList {
        query.cup?.let { id -> raw.seasonRows("cups").firstOrNull { it.seasonText("id") == id }?.seasonText("name")?.let(::add) }
        if (query.from != null || query.to != null) {
            add(if (query.from == query.to) query.from!! else "${query.from.orEmpty()} 至 ${query.to.orEmpty()}")
        }
        if (isEmpty()) add("全部时间")
        query.mode?.let { key -> GameMode.entries.find { it.seasonCode == key }?.let { add(it.title) } }
        if (query.selected != null) add("手选 ${selected.size} 场")
    }.joinToString(" · ")

    companion object {
        fun evaluate(input: JsonObject): SeasonResult {
            val answer = Json.parseToJsonElement(SeasonEngine().evaluate(input.toString())).jsonObject
            require(answer.getValue("ok").jsonPrimitive.boolean) { answer.seasonText("error") ?: "统计资料待核对" }
            return SeasonResult(answer.getValue("result").jsonObject,
                Json.decodeFromJsonElement<SeasonQuery>(input.getValue("query")))
        }
    }
}

val GameMode.seasonCode: String get() = if (this == GameMode.standard) "baseball" else name

/** The host strips all inaccessible or draft sources before the shared engine sees any data. */
class SeasonFacts private constructor(
    val teams: Map<String, Team>,
    private val games: List<Saved>,
    private val rows: JsonArray,
    val unavailable: Int,
    val publishedCups: List<SeasonCup>,
) {
    private data class Saved(val game: Game, val source: String, val archiveTeamID: String?)
    private val byID = games.asReversed().associateBy { it.game.id }
    private val bySource = games.asReversed().associateBy { it.source }
    private val bySpelling = games.associate { it.source.seasonKey() to it.source }

    /** Only a confirmed remote source opens the secured archive. A local original
     * takes precedence, matching KMP's duplicate resolution. */
    fun archiveTarget(source: String, team: String? = null): Pair<String, String>? {
        val primary = bySource[source] ?: return null
        val saved = if (team == null || team == primary.game.home.id || team == primary.game.away.id) primary
            else games.firstOrNull { it.source == source && (team == it.game.home.id || team == it.game.away.id) } ?: primary
        return saved.archiveTeamID?.let { it to saved.game.id }
    }

    fun confirmedSources(teamID: String): Map<String, String> =
        games.filter { it.archiveTeamID == teamID }.associate { it.game.id to it.source }

    fun years(team: String, book: SeasonBook): List<Int> =
        games.asSequence().map { it.game }.filter { book.team(it.home.id) == team || book.team(it.away.id) == team }
            .mapNotNull { MatchDates.localPlayedAt(if (it.isScheduled)
                it.copy(playedAt = it.scheduledAt, startedAt = null, createdAt = 0) else it)?.year }
            .distinct().sortedDescending().toList()

    fun overview(book: SeasonBook, query: SeasonQuery) =
        query(book, query.copy(summaryOnly = true, detailPlayer = null))

    /** Keep explicit queries strict. Only the team screen repairs an obsolete saved selection. */
    fun teamOverview(book: SeasonBook, query: SeasonQuery): Pair<SeasonResult, List<SeasonCup>> {
        val ids = index(book).cupIds(requireNotNull(query.team)).toHashSet()
        val current = if (query.cup != null && query.cup !in ids) query.copy(cup = null, selected = null) else query
        return overview(book, current) to (book.cups + publishedCups).filter { it.id in ids }
    }

    fun participants(book: SeasonBook, cup: SeasonCup, preferred: String?) =
        index(book).participants(cup.members.map { source -> bySpelling[source.seasonKey()] ?: source }, preferred)

    fun detail(view: SeasonResult, book: SeasonBook, player: String): SeasonResult {
        val full = query(book, view.query.copy(summaryOnly = false, detailPlayer = player))
        check(full.ids == view.ids && full.selected == view.selected)
        check(full.players.single { it.seasonText("id") == player }.seasonIds("ids") ==
            view.players.single { it.seasonText("id") == player }.seasonIds("ids"))
        return full
    }

    /** The original team, player and PDF screens consume one common selection. */
    fun summary(view: SeasonResult, book: SeasonBook): SeasonStatistics {
        val chosen = selectedGames(view, book)
        val roster = teams.getValue(requireNotNull(view.query.team))
        val current = roster.players.filter { book.player(roster.id, it.id) == it.id }.associateBy { it.id }
        val players = current.mapValues { SeasonPlayerStatistics(it.value, currentRoster = true) }.toMutableMap()
        for (row in view.players) {
            val id = requireNotNull(row.seasonText("id"))
            val player = current[id] ?: chosen.firstNotNullOfOrNull { game ->
                (if (game.home.id == roster.id) game.home else game.away).players.firstOrNull { it.id == id }
            } ?: Player(id, row.seasonText("name").orEmpty(), row.seasonText("number").orEmpty())
            players[id] = SeasonPlayerStatistics(
                player, id in current, row.seasonInt("games"),
                Json.decodeFromJsonElement(row.seasonLine("batting")),
                Json.decodeFromJsonElement(row.seasonLine("pitching")),
                Json.decodeFromJsonElement(row.seasonLine("fielding"))
            )
        }
        return with(view.raw) {
            SeasonStatistics(chosen, players.values.toList(), seasonInt("wins"), seasonInt("losses"), seasonInt("ties"),
                seasonInt("runs"), seasonInt("allowed"), view.pending, view.missing)
        }
    }

    fun analysis(view: SeasonResult, book: SeasonBook): AnalysisSource {
        require(view.missing == 0) { "个人记录有缺项，暂不能生成完整分析" }
        val roster = teams.getValue(requireNotNull(view.query.team))
        return AnalysisSource.season(roster, 0, summary(view, book), true, view.title)
    }

    // Cache only within this already-authorized, immutable roster and match snapshot.
    private var prepared: Pair<SeasonBook, PreparedSeason>? = null

    @Synchronized private fun index(book: SeasonBook): PreparedSeason {
        prepared?.takeIf { it.first == book }?.let { return it.second }
        val visible = bySpelling
        val links = book.teamLinks.filter { (a,b) -> a in teams && b in teams }
        val request = buildJsonObject {
            put("version", 1)
            put("isolateSourceConflicts", true)
            putJsonArray("teams") {
                for (team in teams.values) addJsonObject { put("id", team.id); put("name", team.name) }
            }
            put("games", rows)
            put("cups", Json.encodeToJsonElement(book.cups.map { cup ->
                cup.copy(members = cup.members.mapNotNullTo(linkedSetOf()) { visible[it.seasonKey()] })
            }))
            if (publishedCups.isNotEmpty()) put("sharedCups", Json.encodeToJsonElement(publishedCups))
            put("teamLinks", Json.encodeToJsonElement(links))
            put("playerLinks", Json.encodeToJsonElement(book.playerLinks.filter { it.team in teams }))
        }
        return SeasonEngine().prepare(request.toString()).also { prepared = book to it }
    }

    fun query(book: SeasonBook, query: SeasonQuery): SeasonResult {
        require(query.team == null || query.team in teams) { "已无法查看这支球队" }
        val answer = Json.parseToJsonElement(index(book).evaluate(Json.encodeToString(query))).jsonObject
        require(answer.getValue("ok").jsonPrimitive.boolean) { answer.seasonText("error") ?: "统计资料待核对" }
        return SeasonResult(answer.getValue("result").jsonObject, query)
    }

    fun dateLabel(row: JsonObject): String? = byID[row.seasonText("id")]?.game?.let(MatchDates::label)

    /** Resolve only the exact versions selected by KMP. Never mutate Room game instances. */
    fun selectedGames(view: SeasonResult, book: SeasonBook, player: JsonObject? = null): List<Game> {
        val ids = (player?.seasonIds("ids") ?: view.ids).toSet()
        val teamID = requireNotNull(view.query.team)
        return view.counted.filter { it.seasonText("source") in ids }.map { match ->
            val saved = byID.getValue(requireNotNull(match.seasonText("id")))
            check(saved.source == match.seasonText("source"))
            val game = saved.game
            val home = book.team(game.home.id) == teamID
            val side = if (home) game.home else game.away
            require(book.team(side.id) == teamID)
            val aliases = side.players.mapNotNull { member ->
                val mapped = book.player(teamID, member.id)
                if (mapped != member.id) member.id to mapped else null
            }.toMap()
            if (aliases.isEmpty() && teamID == side.id) {
                return@map if (game.id == saved.source && game.ourTeamID == teamID) game
                else game.copy(id = saved.source, ourTeamID = teamID)
            }
            fun mapped(id: String) = aliases[id] ?: id
            val normalized = side.copy(id = teamID, players = side.players.map {
                if (it.id in aliases) it.copy(id = mapped(it.id)) else it
            }.distinctBy { it.id })
            val linked = game.copy(
                id = saved.source, ourTeamID = teamID, home = if (home) normalized else game.home,
                away = if (home) game.away else normalized
            )
            if (aliases.isEmpty()) return@map linked
            linked.copy(
                homeOrder = game.homeOrder?.map(::mapped), awayOrder = game.awayOrder?.map(::mapped),
                homePositions = game.homePositions?.mapValues { mapped(it.value) },
                awayPositions = game.awayPositions?.mapValues { mapped(it.value) },
                exitedPlayers = game.exitedPlayers.mapTo(mutableSetOf(), ::mapped),
                batting = game.batting.mapKeys { mapped(it.key) }.toMutableMap(),
                pitching = game.pitching.mapKeys { mapped(it.key) }.toMutableMap(),
                fielding = game.fielding.mapKeys { mapped(it.key) }.toMutableMap(),
                entries = game.entries.map { entry ->
                    entry.copy(batterID = entry.batterID?.let(::mapped), decisions = entry.decisions.map { decision ->
                        val credit = when (val defense = decision.runnerDefense) {
                            is RunnerDefenseCredit.CaughtStealing -> defense.copy(
                                catcherID = mapped(defense.catcherID), receiverID = mapped(defense.receiverID))
                            is RunnerDefenseCredit.PassedBall -> defense.copy(catcherID = mapped(defense.catcherID))
                            else -> defense
                        }
                        decision.copy(runnerDefense = credit)
                    })
                }
            )
        }.also { require(it.map { g -> g.id }.toSet() == ids) }
    }

    companion object {
        fun read(rosters: List<Team>, local: List<Game>, state: TeamDirectoryState = TeamDirectoryState(),
                 writerGameIDs: Set<String> = emptySet(), sharedCups: List<AuthorizedCups> = emptyList()): SeasonFacts {
            val teams = linkedMapOf<String,Team>()
            LocalMatchSource.statisticsTeams(rosters, local).forEach { teams[it.id] = it }
            rosters.filter { it.source == "local" }.forEach { teams[it.id] = it }
            val saved = mutableListOf<Saved>()
            // Swift serializes UUIDs in upper case. The Android import uses canonical
            // lower case. Keep the exact ID of a local original when its archive arrives.
            val sourceIDs = mutableMapOf<String, String>()
            var unavailable = 0
            fun include(game: Game, source: String, archiveTeamID: String?) {
                listOf(game.away, game.home).forEach { team ->
                    val listed = if (archiveTeamID != null && team.id != game.ourTeamID) team.copy(source = "sharedOpponent") else team
                    teams.putIfAbsent(team.id, listed)
                }
                val identity = sourceIDs.getOrPut(source.seasonKey()) { source }
                saved += Saved(game, identity, archiveTeamID)
            }
            for (game in local) {
                if (game.practice || game.id in writerGameIDs || game.publishedScheduleTeamID != null) continue
                include(game, game.id, null)
            }
            val directory = state.directory?.takeIf { state.deviceID != null && !state.credentialExpired && !state.requiresRecoveryReview }
            if (directory != null) {
                val memberships = directory.teams.associateBy { it.id }
                memberships.values.forEach { member ->
                    val profile = state.profiles[member.id]?.takeIf {
                        it.memberID == member.memberID && it.accessEpoch == member.accessEpoch &&
                            it.recoveryEpoch == directory.recoveryEpoch && it.profile.id == member.id
                    }
                    val roster = member.statisticsRoster(profile?.profile)
                    teams[roster.id] = roster
                }
                for (entry in state.matches.values) {
                    val doc = entry.document
                    val member = memberships[doc.teamID] ?: continue
                    if (entry.memberID != member.memberID || entry.accessEpoch != member.accessEpoch ||
                        entry.recoveryEpoch != directory.recoveryEpoch || !doc.mayGroupInStatistics) continue
                    val game = projectSharedStatistics(listOf(doc), allTeams = true).games.singleOrNull()
                    if (game == null) { unavailable++; continue }
                    val receipt = state.finalArchiveReceipts.values.firstOrNull { it.document.id == doc.id &&
                        it.request.teamID == doc.teamID && it.request.memberID == member.memberID &&
                        it.request.accessEpoch == member.accessEpoch && it.request.recoveryEpoch == directory.recoveryEpoch }
                    val source = receipt?.request?.sourceID ?: doc.payload?.seasonText("id") ?: doc.id
                    include(game, source, doc.teamID)
                }
            }
            // Match real authorized document IDs first. A local game with the same source
            // must never suffice for a stale, unrelated, revoked or inaccessible group.
            val byTeam = saved.filter { it.archiveTeamID != null }.groupBy { it.archiveTeamID }
            val published = sharedCups.filter { it.validFor(state) }.distinctBy { it.list.teamID }.flatMap { snapshot ->
                val teamID = snapshot.list.teamID
                val sources = byTeam[teamID].orEmpty().associate { it.game.id to it.source }
                snapshot.list.cups.mapNotNull { cup ->
                    val members = cup.gameIDs.mapNotNullTo(linkedSetOf()) { sources[it] }
                    if (members.isEmpty()) null else SeasonCup("team:$teamID:${cup.id}", "球队 · ${cup.name}", members)
                }
            }
            return SeasonFacts(teams, saved, JsonArray(saved.map { it.row() }), unavailable, published)
        }

        private fun Saved.row() = buildJsonObject {
            val g = game
            put("id", g.id)
            put("source", source)
            put("revision", g.revision)
            put("access", if (archiveTeamID != null) "confirmed" else "local")
            val status = when { g.isScheduled -> "scheduled"; g.isFinal -> "final"; else -> "inProgress" }
            put("status", status)
            put("mode", g.rules.mode.seasonCode)
            put("zone", g.playedTimeZoneID)
            g.scheduledAt?.let { put("plannedMs", it) }
            if (!g.isScheduled) MatchDates.effectivePlayedAt(g)?.let { put("actualMs", it) }
            val dated = if (g.isScheduled) g.copy(playedAt = g.scheduledAt, startedAt = null, createdAt = 0) else g
            MatchDates.localPlayedAt(dated)?.let { put("date", it.toLocalDate().toString()) }
            put("away", g.away.id)
            put("home", g.home.id)
            put("observation", g.ourTeamID == null && g.home.isOpponent && g.away.isOpponent)
            put("pending", g.entries.count { it.needsReview })
            put("incomplete", g.statisticsIncomplete || g.incompletePrefix)
            if (status != "scheduled") { put("awayRuns", g.awayRuns); put("homeRuns", g.homeRuns) }
            if (status != "final") return@buildJsonObject
            val fielding = g.reportFielding
            val coverage = mutableListOf<String>()
            val contacts = PlayerContactProjection.byBatter(g)
            putJsonArray("players") {
                for (team in listOf(g.away, g.home)) {
                    val rows = ReportStatisticsProjection.gameParticipants(g, team.id)
                    if (!g.statisticsIncomplete && !g.incompletePrefix && rows.size >= g.rules.fielders &&
                        rows.any { it.player.id in g.batting }) coverage += team.id
                    for (row in rows) addJsonObject {
                        val p = row.player
                        put("team", team.id); put("id", p.id); put("name", p.name); put("number", p.number)
                        g.batting[p.id]?.let { put("batting", GameJson.encodeToJsonElement(it)) }
                        g.pitching[p.id]?.takeIf { g.rules.mode != GameMode.coachPitch }
                            ?.let { put("pitching", GameJson.encodeToJsonElement(it)) }
                        fielding[p.id]?.let { put("fielding", GameJson.encodeToJsonElement(it)) }
                        val points = contacts[p.id].orEmpty().filter { it.point != null }
                        if (points.isNotEmpty()) putJsonArray("points") {
                            for (item in points) addJsonObject {
                                put("x", item.point!!.x); put("y", item.point.y); put("label", item.result)
                            }
                        }
                    }
                }
            }
            put("coverage", Json.encodeToJsonElement(coverage))
        }
    }
}
