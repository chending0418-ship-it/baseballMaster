package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.util.Base64
import kotlinx.serialization.json.*

private fun JsonObject.rows(key: String) = get(key)?.takeUnless { it == JsonNull }?.jsonArray.orEmpty()
private fun JsonObject.id(key: String = "id") = getValue(key).jsonPrimitive.content.lowercase()
private fun Game.recordsForImport() = journal + historyRevisions.flatMap { it.previousRecords }
private fun JsonObject.personal() = rows("playerGameRecords").associate { it.jsonObject.id() to it.jsonObject }
private fun ByteArray.withPayload(snapshot: JsonObject): ByteArray {
    val payload = snapshot.toString().toByteArray()
    val envelope = AppleWireJson.parse(this).jsonObject
    val version = if ("seasonBook" in snapshot) mapOf("version" to JsonPrimitive(7)) else emptyMap()
    return JsonObject(envelope + version + mapOf(
        "payload" to JsonPrimitive(Base64.getEncoder().encodeToString(payload)),
        "checksum" to JsonPrimitive(payload.mergeDigest()))).toString().toByteArray()
}

/** Project the current local book into this one file only. Never rewrite the immutable source. */
internal fun ByteArray.withSeasonBook(book: SeasonBook): ByteArray {
    val info = AppleBackupEnvelope.inspect(this)
    if (info.seasonBook == null && !book.hasRelations) return this
    val originalCups = info.seasonBook?.cups.orEmpty().mapTo(hashSetOf()) { it.id.seasonKey() }
    val subset = book.copy(cups = book.cups.filter { it.members.isNotEmpty() || it.id.seasonKey() in originalCups })
    val scoped = SeasonSubjects.apple(info.snapshot).resolve(subset, strict = false).takeIf { it.hasRelations }
    if (scoped == info.seasonBook) return this
    val values = (info.snapshot - "seasonBook").toMutableMap()
    if (scoped != null) values["seasonBook"] = SeasonBackup.encode(scoped)
    return withPayload(JsonObject(values)).also { check(AppleBackupEnvelope.inspect(it).seasonBook == scoped) }
}

internal fun ByteArray.personalIDs() = AppleBackupEnvelope.inspect(this).snapshot.personal().keys

/** The envelope is retained verbatim for whole imports. A partial import creates a self-contained
 * source containing just the selected games and associated records, never dangling source links. */
private class SourceFile(val original: ByteArray, val current: ByteArray) {
    val inspection = AppleBackupEnvelope.inspect(current)
    val snapshot = inspection.snapshot
    val stored = snapshot.rows("games").associate { it.jsonObject.id() to it.jsonObject }
    val records = snapshot.personal()
    val allIDs = stored.keys + records.keys
    init { require(allIDs.size == stored.size + records.size) { "个人记录与比赛编号冲突，请核对原备份" } }
    val teams = AppleRosterBackup.decode(inspection)
    val memberTeams = teams.flatMap { team -> team.players.map { it.id to team } }.toMap()
    val games = runCatching { AppleSourceBackup.prepare(current).games() }.getOrNull()?.associateBy { it.id }

    fun game(id: String): Game = games?.get(id) ?: select(setOf(id)).games().single()

    fun select(ids: Set<String>, identities: MergeIdentities? = null): AppleSourceBackup {
        require(ids.isNotEmpty() && allIDs.containsAll(ids))
        fun subset(data: ByteArray): ByteArray {
            val snapshot = if (data === current) this.snapshot else AppleBackupEnvelope.inspect(data).snapshot
            val games = snapshot.rows("games").filter { it.jsonObject.id() in ids }
            val records = snapshot.rows("playerGameRecords").filter { it.jsonObject.id() in ids }
            val teams = games.flatMap { record ->
                val state = record.jsonObject.getValue("state").jsonObject
                listOf("homeTeam", "awayTeam").map { state.getValue(it).jsonObject.id() }
            }.toSet() + records.map { memberTeams.getValue(it.jsonObject.id("playerID")).id }
            val roster = listOf("teams", "opponentTeams", "archivedTeams").associateWith { key ->
                JsonArray(snapshot.rows(key).filter { it.jsonObject.id() in teams })
            }
            val seasons = (games + records).mapNotNull { it.jsonObject["seasonID"] }.toSet()
            val own = roster.getValue("teams")
            val selectedTeam = own.firstOrNull { it.jsonObject["id"] == snapshot["currentTeamID"] } ?: own.firstOrNull()
            val filtered = if (ids == allIDs) snapshot else JsonObject(snapshot + roster + mapOf(
                "games" to JsonArray(games), "currentTeamID" to (selectedTeam?.jsonObject?.get("id") ?: JsonNull),
                "playerGameRecords" to JsonArray(records),
                "seasons" to JsonArray(snapshot.rows("seasons").filter { it.jsonObject["id"] in seasons })))
            // A selected subset or identity rewrite no longer represents the original envelope.
            // Commit its relations independently through the reviewed top-level plan, then project
            // the accepted subset back on export. Never rewrite a cup ID as if it were a player ID.
            val facts = JsonObject(filtered - "seasonBook")
            val mapped = identities?.remap(facts, apple = true) ?: facts
            return if (ids == allIDs && mapped == facts) data else data.withPayload(mapped.jsonObject)
        }
        val before = subset(original)
        val after = if (original.contentEquals(current)) before else subset(current)
        return AppleSourceBackup.validateLineage(before, after)
    }

    fun originalFor(ids: Set<String>, latest: AppleSourceBackup, identities: MergeIdentities? = null) =
        if (original.contentEquals(current)) latest else SourceFile(original, original).select(ids, identities)
}

private fun Game.restrictedForImport() = practice || publishedScheduleTeamID != null || sharedRosterOrigin != null ||
    historySourceID != null || postgameSharingChoice?.teamID != null || postgameSharingChoice?.teamName != null ||
    home.source != "local" || away.source != "local" || recordsForImport().any { it.command.scheduleSnapshot != null }

private fun Game.line() = "${inning}局${if (isTop) "上" else "下"} · $awayRuns∶$homeRuns · " +
    "${balls}坏${strikes}好${outs}出局 · ${journal.size} 条 · ${historyRevisions.size} 次更正"

internal class AppleMerge private constructor(
    private val local: DeviceSnapshot,
    private val sources: List<SourceFile>,
    private val device: DeviceSnapshot?,
    private val choices: Map<String,String>,
) {
    companion object {
        fun open(bytes: ByteArray, local: DeviceSnapshot, choices: Map<String,String> = emptyMap()): AppleMerge? {
            require(bytes.size <= 100_000_000)
            val envelope = AppleWireJson.parse(bytes).jsonObject
            if (envelope["format"]?.jsonPrimitive?.content == "BaseballMaster Backup")
                return AppleMerge(local, listOf(SourceFile(bytes, bytes)), null, choices)
            if (envelope["version"]?.jsonPrimitive?.intOrNull == 1) return null
            val decoded = AndroidDeviceBackup.decode(bytes)
            if (decoded.appleBackups.isEmpty()) return null
            val decoder = Base64.getDecoder()
            return AppleMerge(local, decoded.appleBackups.map { SourceFile(decoder.decode(it.original), decoder.decode(it.current)) }, decoded, choices)
        }
    }

    private val native = device?.let { source ->
        val linked = source.appleSources.map { it.gameID }.toSet()
        val only = source.games.filterNot { it.id in linked }
        val teams = only.flatMap { it.readGame().let { g -> listOf(g.home.id, g.away.id) } }.toSet()
        if (only.isEmpty()) null else DeviceMerge(local, source.copy(games = only, currentTeamID = null,
            teams = source.teams.filter { it.id in teams }, operations = source.operations.filterNot { it.gameID in linked },
            drafts = source.drafts.filterNot { it.gameID in linked }, appleBackups = emptyList(), appleSources = emptyList(), seasonBook = null), choices)
    }
    private val existing = local.games.map { it.readGame() }.associateBy { it.id.lowercase() }
    private val owners = buildMap<String,String> {
        local.operations.forEach { put(it.id.lowercase(), it.gameID) }
        existing.values.forEach { game -> game.recordsForImport().forEach { put(it.id.lowercase(), game.id) } }
    }
    private val games = sources.flatMap { file -> file.stored.keys.mapNotNull { key ->
        runCatching { file.game(key) }.getOrNull()
    } }.associateBy { it.id }
    private val records = sources.flatMap { it.records.entries }.associate { it.key to it.value }
    private val memberTeams = sources.flatMap { it.memberTeams.entries }.associate { it.key to it.value }
    private val savedRecords by lazy { local.appleBackups.flatMap {
        AppleBackupEnvelope.inspect(Base64.getDecoder().decode(it.current)).snapshot.personal().entries
    }.associate { it.key to it.value } }
    private val teamIDs = games.values.flatMap { listOf(it.home.id, it.away.id) }.toSet() +
        records.values.mapNotNull { memberTeams[it.id("playerID")]?.id }
    private val teams = sources.flatMap { it.teams }.filter { it.id in teamIDs }.distinctBy { it.id }
    private val identities = MergeIdentities(local, teams, choices)
    private val resolved = games.mapValues { identities.resolveGame(it.value) }

    private fun personalRow(file: SourceFile, id: String): MergeRow {
        val input = file.records.getValue(id)
        val member = input.id("playerID")
        val team = file.memberTeams[member]
        val player = team?.players?.find { it.id == member }
        val title = "个人记录 · ${player?.name ?: id.take(8)}"
        val detail = "${input["seasonID"]?.jsonPrimitive?.content.orEmpty()} · 对手 ${input["opponent"]?.jsonPrimitive?.content.orEmpty()}"
        fun row(status: MergeStatus, reason: String) = MergeRow(id, title, detail, status, reason, personal = true)
        if (id in existing) return row(MergeStatus.DUPLICATE, "本机已有同编号的完整比赛，跳过个人记录")
        if (team == null || team.isOpponent || runCatching { file.select(setOf(id), identities) }.isFailure)
            return row(MergeStatus.UNSUPPORTED, "请核对球员、赛季和个人数据")
        if (identities.resolved(team) == null) return row(MergeStatus.CONFLICT, "请先核对球队和球员身份")
        val saved = savedRecords[id] ?: return row(MergeStatus.NEW, "保留原始统计，单独计入个人记录")
        fun facts(raw: JsonObject) = JsonObject((raw - "backupLinks") + mapOf(
            "id" to JsonPrimitive(id), "playerID" to JsonPrimitive(raw.id("playerID"))))
        return if (facts(saved) == facts(identities.remap(input, apple = true).jsonObject))
            row(MergeStatus.DUPLICATE, "本机已有相同个人记录")
        else row(MergeStatus.CONFLICT, "同编号个人记录的内容不同，保留本机")
    }

    private fun classify(file: SourceFile, id: String): MergeRow {
        val input = games[id] ?: return MergeRow(id, "比赛 ${id.take(8)}", "保留原始文件", MergeStatus.UNSUPPORTED,
            "预告、共享来源或逐球历史暂不能完整重放")
        val game = resolved.getValue(id)
        val saved = existing[id]
        val title = "${game.away.name} vs ${game.home.name}"
        val detail = "${MatchDates.label(game)} · 传入 ${game.line()}"
        fun row(status: MergeStatus, reason: String) = MergeRow(id, title, detail, status, reason)
        if (game.restrictedForImport() || saved?.restrictedForImport() == true || saved?.id?.let { it != id } == true ||
            file.stored.getValue(id)["schedulePublication"]?.let { it != JsonNull } == true)
            return row(MergeStatus.UNSUPPORTED, "关联来源、共享授权或比赛编号需要核对")
        if (identities.resolved(input.home) == null || identities.resolved(input.away) == null)
            return row(MergeStatus.CONFLICT, "请先核对球队和球员身份")
        if (game.recordsForImport().any { owners[it.id.lowercase()]?.let { owner -> owner != id } == true })
            return row(MergeStatus.CONFLICT, "其他比赛已使用相同操作编号")
        if (saved != null) {
            val relation = compareHistory(saved, game)
            if (relation != MergeStatus.CONTINUATION) return row(relation,
                if (relation == MergeStatus.DUPLICATE) "相同记录或较旧进度，保留本机" else "本机 ${saved.line()}，开局、操作或改判历史不同")
                .copy(identical = relation == MergeStatus.DUPLICATE && saved.journal.size == game.journal.size &&
                    saved.historyRevisions.size == game.historyRevisions.size)
        }
        if (!game.isFinal) {
            val available = runCatching { file.select(setOf(id), identities).requireContinuable(id) }
            if (available.isFailure) return row(MergeStatus.UNSUPPORTED, "无法无损续记，请保留原文件并用原设备核对规则、阵容和逐球记录")
        }
        if (saved != null) return row(MergeStatus.CONTINUATION, "本机 ${saved.line()}。已核对开局、逐球及更正前历史")
        val date = MatchDates.localPlayedAt(game)?.toLocalDate()
        if (date != null && (existing.values + resolved.values).any {
                it.id != id && setOf(it.home.id, it.away.id) == setOf(game.home.id, game.away.id) &&
                    date == MatchDates.localPlayedAt(it)?.toLocalDate()
            }) return row(MergeStatus.SAME_DAY, "同日已有相同两队的比赛，请确认是另一场")
        return row(MergeStatus.NEW, if (game.isFinal) "新增完赛记录并保留原始历史" else "新增比赛，保留来源供续记回传")
    }

    fun preview(sourceDigest: String, localDigest: String): DeviceMergePreview {
        val android = native?.preview(sourceDigest, localDigest)
        val rows = sources.flatMap { source ->
            source.stored.keys.map { classify(source, it) } + source.records.keys.map { personalRow(source, it) }
        } + android?.rows.orEmpty()
        require(rows.map { it.id.lowercase() }.distinct().size == rows.size)
        return DeviceMergePreview(sourceDigest, localDigest, rows, device?.teams?.size ?: teams.size,
            device?.teams?.sumOf { GameJson.decodeFromString<Team>(it.payload).players.size } ?: teams.sumOf { it.players.size },
            (resolved.values.mapNotNull(MatchDates::year) + android?.seasons.orEmpty() +
                records.values.mapNotNull { it["seasonID"]?.jsonPrimitive?.intOrNull }).distinct().sorted(),
            resolved.values.count { !it.isFinal } + (android?.unfinished ?: 0),
            if (device == null) "iOS 本机备份" else "Android 本机备份（含 iOS 来源）",
            (identities.issues + android?.identities.orEmpty()).distinctBy { it.id }, choices,
            if (device != null) device.seasonBook?.let {
                seasonMerge(local, it, device.seasonSubjects(), listOfNotNull(identities, native?.identities))
            } else sources.single().inspection.seasonBook?.let {
                seasonMerge(local, it, SeasonSubjects.apple(sources.single().snapshot), listOf(identities))
            })
    }

    suspend fun commit(db: LocalDatabase, selected: Set<String>): Map<String, String> {
        val dao = db.dao()
        val relinked = mutableMapOf<String, String>()
        val nativeIDs = selected - games.keys - records.keys
        if (nativeIDs.isNotEmpty()) requireNotNull(native).commit(db, nativeIDs)
        val selectedTeams = selected.mapNotNull { resolved[it] }.flatMap { listOf(it.home.id, it.away.id) }.toSet() +
            selected.mapNotNull { records[it]?.id("playerID")?.let(memberTeams::get)?.let(identities::resolved)?.id }
        for (team in teams.mapNotNull { identities.resolved(it) }.filter { it.id in selectedTeams }) {
            val row = TeamEntity(team.id, team.name, GameJson.encodeToString(team), team.isOpponent)
            val old = dao.team(team.id)
            if (old == null) dao.insertTeam(row)
            else if (team in identities.linkedTeams) {
                val current = GameJson.decodeFromString<Team>(old.payload)
                dao.updateTeam(old.copy(payload = GameJson.encodeToString(current.copy(backupLinks = current.backupLinks + team.backupLinks))))
            }
        }
        for (file in sources) {
            val accepted = file.allIDs intersect selected
            for (raw in device?.operations.orEmpty().filter { it.gameID in accepted }) {
                val op = identities.resolveOperation(raw)
                val saved = dao.operation(op.id)
                if (saved == null) dao.insertOperation(OperationEntity(op.id, op.gameID, op.action, op.baseRevision, op.createdAt))
                else require(saved.gameID == op.gameID && saved.action == op.action && saved.baseRevision == op.baseRevision)
            }
            val ids = accepted - advanceLinked(dao, file, accepted, relinked)
            if (ids.isEmpty()) continue
            val previous = ids.mapNotNull { dao.appleGameSource(it)?.backupID }.toSet()
            val current = file.select(ids, identities)
            val baseline = file.originalFor(ids, current, identities)
            val original = baseline.export()
            val sourceID = baseline.digest
            val advance = current.games(sourceID)
            val source = AppleBackupEntity(sourceID, baseline.name, advance.size, original, current.export())
            require(advance.map { it.id }.toSet() == ids.intersect(file.stored.keys))
            val priorSource = dao.appleBackup(sourceID)
            if (priorSource == null) dao.insertAppleBackup(source) else {
                require(priorSource.original.contentEquals(original))
                dao.updateAppleBackup(source)
            }
            for (game in advance) {
                val row = GameEntity(game.id, GameJson.encodeToString(game), game.revision, game.updatedAt, 4)
                if (existing[game.id] == null) dao.insertGame(row) else {
                    dao.deleteGameSource(game.id)
                    dao.deleteGameOriginalOperations(game.id)
                    dao.updateGame(row)
                }
                dao.insertAppleGameSource(AppleGameSourceEntity(game.id, sourceID))
            }
            for (game in baseline.games()) {
                game.recordsForImport().map { it.id.lowercase() }.distinct().forEach {
                    dao.insertAppleOriginalOperation(AppleOriginalOperationEntity(it, game.id))
                }
            }
            previous.filterNot { it == sourceID }.forEach { old ->
                dao.deleteUnusedAppleBackup(old)
                if (dao.appleBackup(old) != null)
                    throw MergeBlocked("该场与其他本机比赛共用来源，请保留原文件并分别核对。")
            }
        }
        return relinked
    }

    // For a multi-game source, only replace the selected game in current. Keep the original
    // bytes, source digest, sibling games, personal records and original operation index intact.
    private suspend fun advanceLinked(dao: LocalDao, file: SourceFile, accepted: Set<String>,
                                      relinked: MutableMap<String, String>): Set<String> {
        val advanced = mutableSetOf<String>()
        for ((key, ids) in accepted.groupBy { dao.appleGameSource(it)?.backupID }) {
            val old = dao.appleBackup(key ?: continue) ?: error("比赛来源缺失")
            val prior = AppleBackupEnvelope.inspect(old.current).snapshot
            val updated = JsonArray(prior.rows("games").map { row ->
                val id = row.jsonObject.id()
                if (id in ids) identities.remap(file.stored.getValue(id), apple = true) else row
            })
            val bytes = old.current.withPayload(JsonObject(prior + ("games" to updated)))
            val verified = runCatching { AppleSourceBackup.validateLineage(old.original, bytes) }.getOrNull()
            if (verified == null) {
                // A native Apple writer may assign different event IDs or add unknown fields.
                // Keep those bytes as a new source after verifying the common history in preview.
                // Split off siblings without changing any of their game or operation facts.
                if (old.gameCount != ids.size || prior.personal().isNotEmpty()) {
                    val previous = SourceFile(old.original, old.current)
                    val retained = previous.allIDs - ids.toSet()
                    val latest = previous.select(retained)
                    val baseline = previous.originalFor(retained, latest)
                    val rest = latest.games(baseline.digest)
                    dao.insertAppleBackup(AppleBackupEntity(baseline.digest, baseline.name, rest.size,
                        baseline.export(), latest.export()))
                    for (game in rest) {
                        val row = requireNotNull(dao.game(game.id))
                        require(GameRepository.decode(row).copy(appleSourceID = baseline.digest) == game)
                        dao.deleteGameSource(game.id)
                        dao.updateGame(row.copy(payload = GameJson.encodeToString(game)))
                        dao.insertAppleGameSource(AppleGameSourceEntity(game.id, baseline.digest))
                        relinked[game.id] = baseline.digest
                    }
                }
                continue
            }
            dao.updateAppleBackup(old.copy(current = bytes))
            for (game in verified.games(key).filter { it.id in ids }) {
                dao.updateGame(GameEntity(game.id, GameJson.encodeToString(game), game.revision, game.updatedAt, 4))
                advanced += game.id
            }
        }
        return advanced
    }
}
