package cc.baseballmaster.core

import kotlinx.serialization.json.*

/** UUID spelling is a wire detail. Other native IDs are case-sensitive opaque values. */
private val seasonUUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
fun String.seasonKey(): String = if (length == 36 && seasonUUID.matches(this)) lowercase() else this

val SeasonBook.hasRelations: Boolean get() = cups.isNotEmpty() || teamLinks.isNotEmpty() || playerLinks.isNotEmpty()

/** Decode before converting arrays to sets. A repeated ID must never disappear during decoding. */
object SeasonBackup {
    private fun key(value: String): String {
        require(value.length in 1..128 && value == value.trim() && value.none { it.isISOControl() } &&
            !value.startsWith("shared:", ignoreCase = true)) { "赛会或身份关联编号无效" }
        return value.seasonKey()
    }
    private fun JsonElement.id() = key(jsonPrimitive.also { require(it.isString) }.content)
    fun decode(value: JsonElement): SeasonBook {
        val raw = value.jsonObject
        require(raw.keys == setOf("version", "cups", "teamLinks", "playerLinks") &&
            raw.getValue("version").jsonPrimitive == JsonPrimitive(1)) { "赛会备份格式或版本不受支持" }
        require(raw.getValue("cups").jsonArray.size <= 10_000 && raw.getValue("teamLinks").jsonObject.size <= 10_000 &&
            raw.getValue("playerLinks").jsonArray.size <= 100_000) { "赛会资料超过备份上限" }
        var count = 0
        val cups = raw.getValue("cups").jsonArray.map { item ->
            val row = item.jsonObject
            require(row.keys == setOf("id", "name", "members"))
            val name = row.getValue("name").jsonPrimitive
            require(name.isString && name.content.isNotBlank() && name.content.length <= 128 &&
                name.content == name.content.trim() && name.content.none { it.isISOControl() }) { "赛会名称无效" }
            count += row.getValue("members").jsonArray.size
            require(count <= 10_000) { "赛会中的比赛数量超过上限" }
            val ids = row.getValue("members").jsonArray.map { it.id() }
            require(ids.distinct().size == ids.size) { "赛会中的比赛编号重复" }
            SeasonCup(row.getValue("id").id(), name.content, ids.toSet())
        }
        val teams = raw.getValue("teamLinks").jsonObject
        val links = teams.entries.associate { key(it.key) to it.value.id() }
        require(teams.size == links.size) { "球队关联编号重复" }
        val players = raw.getValue("playerLinks").jsonArray.map { item ->
            val row = item.jsonObject
            require(row.keys == setOf("team", "from", "to"))
            SeasonLink(row.getValue("team").id(), row.getValue("from").id(), row.getValue("to").id())
        }
        return SeasonBook(cups, links, players).also { require(it.hasRelations) { "赛会备份内容为空" } }
    }

    fun encode(book: SeasonBook): JsonObject = buildJsonObject {
        put("version", 1)
        putJsonArray("cups") {
            for (cup in book.cups) addJsonObject {
                put("id", key(cup.id))
                put("name", cup.name)
                putJsonArray("members") { cup.members.forEach { add(key(it)) } }
            }
        }
        putJsonObject("teamLinks") {
            for ((from, to) in book.teamLinks) put(key(from), key(to))
        }
        putJsonArray("playerLinks") {
            for (link in book.playerLinks) addJsonObject {
                put("team", key(link.team))
                put("from", key(link.from))
                put("to", key(link.to))
            }
        }
    }.also {
        val verified = decode(it)
        require(verified.teamLinks.size == book.teamLinks.size)
    }
}

data class SeasonSide(val team: String, val players: Set<String>)
data class SeasonMatchSides(val away: SeasonSide, val home: SeasonSide)

/** Bind only to the actual subjects in this backup. No membership, writer or broadcast grant is portable. */
data class SeasonSubjects(
    val rosters: Map<String, Set<String>>,
    val games: Map<String, SeasonMatchSides>,
) {
    private fun index(ids: Iterable<String>): Map<String, String> = buildMap {
        for (id in ids) {
            val old = put(id.seasonKey(), id)
            require(old == null || old == id) { "本机有大小写不同的重复编号，请核对赛会关联" }
        }
    }
    private val gameIDs = index(games.keys)
    private val teams = index(rosters.keys + games.values.flatMap { listOf(it.away.team, it.home.team) })
    private val people = buildMap<String, MutableSet<String>> {
        rosters.forEach { (id, members) -> getOrPut(id) { linkedSetOf() }.addAll(members) }
        for (game in games.values) for (side in listOf(game.home, game.away)) {
            getOrPut(side.team) { linkedSetOf() }.addAll(side.players)
        }
    }

    private val owners by lazy {
        buildMap<String, MutableSet<String>> {
            for ((id, players) in people) for (member in players) getOrPut(member) { hashSetOf() }.add(id)
        }
    }
    fun knowsTeam(id: String) = teams[id.seasonKey()] == id
    fun owns(link: SeasonLink, links: Map<String, String>): Boolean {
        fun belongs(id: String) = owners[id]?.all { (links[it] ?: it) == link.team } == true
        return knowsTeam(link.team) && belongs(link.from) && belongs(link.to)
    }

    /** Resolve wire UUIDs back to the exact local spelling. Filtering is only for export/subsets.
     * A received whole backup must bind every relationship, otherwise reject it atomically. */
    fun resolve(book: SeasonBook, strict: Boolean = true, keepEmpty: Boolean = true): SeasonBook {
        fun team(id: String) = teams[id.seasonKey()]
        val cups = book.cups.mapNotNull { cup ->
            val members = cup.members.mapNotNullTo(linkedSetOf()) { gameIDs[it.seasonKey()] }
            require(!strict || members.size == cup.members.size) { "赛会引用了备份以外或不可导入的比赛" }
            if (members.isEmpty() && !(keepEmpty && cup.members.isEmpty())) null
            else cup.copy(id = cup.id.seasonKey(), members = members)
        }
        val links = mutableMapOf<String, String>()
        for ((from, to) in book.teamLinks) {
            val a = team(from)
            val b = team(to)
            if (a == null || b == null) {
                require(!strict) { "赛会关联的球队不在备份内" }
                continue
            }
            require(links.put(a, b) == null)
        }
        val grouped = mutableMapOf<String, MutableSet<String>>()
        for ((id, players) in people) grouped.getOrPut(links[id] ?: id) { linkedSetOf() }.addAll(players)
        val playerIDs = mutableMapOf<String, Map<String, String>>()
        val players = book.playerLinks.mapNotNull { link ->
            val id = team(link.team)?.let { links[it] ?: it }
            val members = id?.let { playerIDs.getOrPut(it) { index(grouped[it].orEmpty()) } }
            val from = members?.get(link.from.seasonKey())
            val to = members?.get(link.to.seasonKey())
            val edge = if (id != null && from != null && to != null) SeasonLink(id, from, to) else null
            if (edge == null || !owns(edge, links)) {
                require(!strict) { "赛会关联的球员不属于已确认球队" }
                null
            } else edge
        }
        return SeasonBook(cups, links, players).also { validate(it) }
    }

    fun validate(book: SeasonBook) {
        if (book.teamLinks.isEmpty() && book.playerLinks.isEmpty()) return
        val aliases = book.playerLinks.groupBy { it.team }.mapValues { (_, links) -> links.associate { it.from to it.to } }
        for (game in games.values) {
            require(book.team(game.away.team) != book.team(game.home.team)) { "不能将同场对阵的两队关联为同一队" }
            for (side in listOf(game.away, game.home)) {
                val links = aliases[book.team(side.team)] ?: continue
                require(side.players.map { links[it] ?: it }.distinct().size == side.players.size) {
                    "不能合并同场上阵的不同球员"
                }
            }
        }
    }

    companion object {
        fun native(rosters: List<Team>, games: List<Game>, writers: Set<String> = emptySet()): SeasonSubjects {
            fun side(team: Team) = SeasonSide(team.id, team.players.mapTo(linkedSetOf()) { it.id })
            val local = rosters.filter { it.source == "local" && !it.id.startsWith("shared:", true) }
            return SeasonSubjects(local.associate { it.id to side(it).players }, games.filter {
                !it.practice && it.id !in writers && it.publishedScheduleTeamID == null &&
                    it.historySourceID == null && it.sharedRosterOrigin == null &&
                    it.postgameSharingChoice?.teamID == null && it.postgameSharingChoice?.teamName == null &&
                    it.home.source == "local" && it.away.source == "local" &&
                    !it.home.id.startsWith("shared:", true) && !it.away.id.startsWith("shared:", true) &&
                    it.journal.none { record -> record.command.scheduleSnapshot != null } &&
                    it.historyRevisions.none { revision -> revision.previousRecords.any { record -> record.command.scheduleSnapshot != null } }
            }.associate { it.id to SeasonMatchSides(side(it.away), side(it.home)) })
        }

        fun apple(snapshot: JsonObject): SeasonSubjects {
            fun JsonObject.rows(key: String) = this[key]?.takeUnless { it == JsonNull }?.jsonArray.orEmpty().map { it.jsonObject }
            fun JsonObject.id() = appleUUID(getValue("id").jsonPrimitive.content)
            fun side(row: JsonObject) = SeasonSide(row.id(), row.rows("players").mapTo(linkedSetOf()) { it.id() })
            val teams = listOf("teams", "opponentTeams", "archivedTeams").flatMap { snapshot.rows(it) }
                .map(::side).groupBy { it.team }.mapValues { (_, rows) -> rows.flatMap { it.players }.toSet() }
            val restricted = setOf("sharedTeamID", "sharedGameID", "sharedPlayerLinks", "historySourceID", "minimumWriterFormat",
                "publicationState", "pendingPublicationRevisions", "postgameUploadTeamID", "schedulePublication",
                "scheduleReceivedEpoch", "lastScheduleProposal")
            val games = snapshot.rows("games").filter { row ->
                restricted.none { row[it] != null && row[it] != JsonNull } &&
                    row["isPractice"]?.jsonPrimitive?.booleanOrNull != true
            }.associate { game ->
                val state = game.getValue("state").jsonObject
                game.id() to SeasonMatchSides(side(state.getValue("awayTeam").jsonObject), side(state.getValue("homeTeam").jsonObject))
            }
            return SeasonSubjects(teams, games)
        }
    }
}
