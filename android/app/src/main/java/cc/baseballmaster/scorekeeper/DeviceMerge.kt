package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.Game
import cc.baseballmaster.core.GameJson
import cc.baseballmaster.core.MatchDates
import cc.baseballmaster.core.Team
import cc.baseballmaster.core.SeasonBook
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Only known, local explanations may be surfaced to the user; never echo untrusted file contents. */
internal class MergeBlocked(val reason: String) : IllegalStateException(reason)

internal enum class MergeStatus(val label: String) {
    NEW("新增"), DUPLICATE("重复"), CONTINUATION("可接续"), SAME_DAY("同日双赛"), CONFLICT("待核对"), UNSUPPORTED("暂不兼容"),
}

internal data class MergeRow(
    val id: String, val title: String, val detail: String, val status: MergeStatus, val reason: String,
    val personal: Boolean = false, val identical: Boolean = false,
)

internal data class DeviceMergePreview(
    val sourceDigest: String, val localDigest: String, val rows: List<MergeRow>,
    val teamCount: Int, val playerCount: Int, val seasons: List<Int>, val unfinished: Int,
    val formatLabel: String = "Android 本机备份",
    val identities: List<MergeIdentity> = emptyList(),
    val choices: Map<String, String> = emptyMap(),
    val season: SeasonMerge? = null,
) {
    fun relations(selected: Set<String>) = season?.decide(rows, selected)
    val confirmations get() = rows.filter { it.status.needsConfirmation }.map { it.id }.toSet()
    val additions get() = rows.filter { it.status == MergeStatus.NEW }.map { it.id }.toSet()
    fun gameIDs(selected: Set<String>) = rows.filter { !it.personal && it.id in selected }.mapTo(hashSetOf()) { it.id }

    fun selectionLabel(selected: Set<String>, relations: SeasonDecision? = if (selected.isEmpty()) relations(selected) else null): String {
        if (selected.isEmpty() && relations?.changed == true) return "合并赛会与关联"
        val updates = rows.count { it.status == MergeStatus.CONTINUATION && it.id in selected }
        val personal = rows.count { it.personal && it.id in selected }
        val games = selected.size - updates - personal
        return listOfNotNull(
            if (games > 0 || selected.isEmpty()) "新增 $games 场" else null,
            if (updates > 0) "接续 $updates 场" else null,
            if (personal > 0) "新增 $personal 条个人记录" else null,
        ).joinToString(" · ")
    }
}

internal val MergeStatus.needsConfirmation get() = this == MergeStatus.CONTINUATION || this == MergeStatus.SAME_DAY
internal val MergeStatus.selectable get() = this == MergeStatus.NEW || needsConfirmation

internal fun DeviceGame.readGame() = GameRepository.decode(GameEntity(id, payload, revision, updatedAt, payloadVersion))
private fun Game.scoreLine() = "${inning}局${if (isTop) "上" else "下"} · ${awayRuns}∶${homeRuns} · " +
    "${balls}坏${strikes}好${outs}出局 · ${totalPitches}球 · 更正 ${historyRevisions.size} 次"
private fun Game.records() = journal + historyRevisions.flatMap { it.previousRecords }
internal fun Game.sharedOrLinked() = appleSourceID != null || historySourceID != null ||
    publishedScheduleTeamID != null || sharedRosterOrigin != null || postgameSharingChoice?.teamID != null ||
    postgameSharingChoice?.teamName != null || home.source != "local" || away.source != "local" || records().any { it.command.scheduleSnapshot != null }

internal fun DeviceMergePreview.protect(
    local: DeviceSnapshot, activeGameID: String?, writers: List<String>, book: SeasonBook = local.seasonBook ?: SeasonBook(),
): DeviceMergePreview {
    require(rows.distinctBy { it.id.lowercase() }.size == rows.size)
    val drafts = local.drafts.mapTo(hashSetOf()) { it.gameID.lowercase() }
    val bound = writers.mapTo(hashSetOf()) { it.lowercase() }
    val protected = rows.filter { it.id.equals(activeGameID, true) || it.id.lowercase() in drafts || it.id.lowercase() in bound }
        .mapTo(hashSetOf()) { it.id }
    return copy(season = season?.copy(current = book, blocked = protected,
        local = season.local.copy(games = season.local.games - writers.toSet())), rows = rows.map { row ->
        val reason = when {
            !row.status.selectable || row.personal -> null
            row.id.equals(activeGameID, true) -> "请先退出本机正在打开的比赛，再重新预览"
            row.id.lowercase() in drafts -> "请先处理本机纠错草稿，再重新预览"
            row.id.lowercase() in bound -> "本机已有球队赛程岗位，保留原记录"
            else -> null
        }
        if (reason == null) row else row.copy(status = MergeStatus.CONFLICT, reason = reason)
    })
}

internal fun ByteArray.mergeDigest(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

private fun Game.sameDayKey() = MatchDates.localPlayedAt(this)?.let {
    it.toLocalDate() to setOf(home.id.lowercase(), away.id.lowercase())
}

/** Group by stable identity. Names, dates and scores may raise a warning but never establish identity. */
internal class DeviceMerge(
    private val local: DeviceSnapshot, private val source: DeviceSnapshot,
    private val choices: Map<String, String> = emptyMap(),
) {
    private val original = source.games.associate { it.id to it.readGame() }
    private val requiredTeams = original.values.flatMap { listOf(it.home.id, it.away.id) }.toSet()
    private val teams = source.teams.filter { it.id in requiredTeams }.associate { it.id to GameJson.decodeFromString<Team>(it.payload) }
    val identities = MergeIdentities(local, teams.values.toList(), choices)
    private val existingTeams = local.teams.map { GameJson.decodeFromString<Team>(it.payload) }
    private val existing = local.games.map { it.readGame() }
    private val incoming = original.values.map(identities::resolveGame)
    private val existingIDs = existing.associateBy { it.id.lowercase() }
    private val sameDay = (existing + incoming).groupBy { it.sameDayKey() }
    private val incomingOperations = source.operations.groupBy { it.gameID }
    private val localOperations = local.operations.groupBy { it.gameID }
    private val operationOwners = mutableMapOf<String, MutableSet<String>>()
    private val playerOwners = mutableMapOf<String, MutableSet<String>>()

    init {
        fun owner(map: MutableMap<String, MutableSet<String>>, id: String, value: String) {
            map.getOrPut(id.lowercase()) { mutableSetOf() }.add(value.lowercase())
        }
        for (snapshot in listOf(local, source)) {
            require(snapshot.teams.distinctBy { it.id.lowercase() }.size == snapshot.teams.size &&
                snapshot.games.distinctBy { it.id.lowercase() }.size == snapshot.games.size &&
                snapshot.operations.distinctBy { it.id.lowercase() }.size == snapshot.operations.size) {
                "备份中存在大小写不同的重复编号，请先核对"
            }
            snapshot.operations.forEach { owner(operationOwners, it.id, it.gameID) }
        }
        fun register(team: Team) = team.players.forEach { owner(playerOwners, it.id, team.id) }
        (existingTeams + teams.values.mapNotNull(identities::resolved)).forEach(::register)
        for (game in existing + incoming) {
            register(game.home)
            register(game.away)
            game.records().forEach { owner(operationOwners, it.id, game.id) }
        }
    }

    private fun teamConflict(side: Team): String? {
        val sourceTeam = teams[side.id] ?: return "缺少关联球队，保留原备份"
        val team = identities.resolved(sourceTeam) ?: return "请先核对球队和球员身份"
        if (sourceTeam.source != "local" || team.source != "local" || team.id.isBlank() || team.isOpponent != side.isOpponent ||
            sourceTeam.players.distinctBy { it.id.lowercase() }.size != sourceTeam.players.size ||
            (sourceTeam.players + side.players).any {
                it.id.isBlank() || playerOwners[identities.mapped(it.id).lowercase()].orEmpty().any { owner -> !owner.equals(team.id, true) }
            }) return "球队或球员身份需要核对"
        return null
    }

    private fun classify(game: Game): MergeRow {
        val saved = existingIDs[game.id.lowercase()]
        val title = "${game.away.name} vs ${game.home.name}"
        val detail = "${MatchDates.label(game)} · ${game.scoreLine()}"
        fun row(status: MergeStatus, reason: String) = MergeRow(game.id, title, detail, status, reason)
        if (game.sharedOrLinked() || game.practice || game.incompletePrefix || game.id.isBlank())
            return row(MergeStatus.UNSUPPORTED, "共享、来源关联、练习或记录不完整的比赛不合并")
        val raw = original.getValue(game.id)
        val hasDraft = source.drafts.any { it.gameID == game.id }
        if (hasDraft && (saved != null || raw != game))
            return row(MergeStatus.CONFLICT, "传入比赛有纠错草稿，请在原设备处理后再试")
        if (saved == game) return row(MergeStatus.DUPLICATE, "本机已有相同比赛").copy(
            identical = teamConflict(raw.home) == null && teamConflict(raw.away) == null)
        if (existing.any { it.historySourceID.equals(game.id, true) })
            return row(MergeStatus.CONFLICT, "本机已有关联的历史比赛")
        for (side in listOf(raw.home, raw.away)) {
            teamConflict(side)?.let { return row(MergeStatus.CONFLICT, it) }
        }
        val operations = incomingOperations[game.id].orEmpty()
        val ids = game.records().map { it.id } + operations.map { it.id }
        if (ids.any { operationOwners.getValue(it.lowercase()).size != 1 })
            return row(MergeStatus.CONFLICT, "与另一场比赛共用操作编号")
        if (runCatching {
                raw.verifyOperationSignatures(operations)
                game.verifyNativeHistory()
            }.isFailure)
            return row(if (saved == null) MergeStatus.UNSUPPORTED else MergeStatus.CONFLICT,
                "阵容、逐球重放或更正校验未通过" + (saved?.let { "。本机 ${it.scoreLine()}" } ?: ""))
        if (saved != null) {
            val localLabel = "本机 ${saved.scoreLine()}"
            if (saved.id == game.id && !saved.sharedOrLinked() && !saved.practice && !saved.incompletePrefix &&
                runCatching { saved.verifyNativeHistory() }.isSuccess) {
                val old = localOperations[saved.id].orEmpty()
                val signatures = operations.map(identities::resolveOperation)
                if (saved.extendsNativeHistory(game) && old.toSet().containsAll(signatures))
                    return row(MergeStatus.DUPLICATE, "传入的是旧进度，$localLabel")
                if (game.extendsNativeHistory(saved) && signatures.toSet().containsAll(old))
                    return row(MergeStatus.CONTINUATION, "$localLabel。已核对开局、逐球和更正历史")
            }
            return row(MergeStatus.CONFLICT, "同场历史不一致，$localLabel")
        }
        val other = game.sameDayKey()?.let { key ->
            sameDay[key]?.firstOrNull { !it.id.equals(game.id, true) }
        }
        if (other != null)
            return row(MergeStatus.SAME_DAY, "同日还有一场 ${MatchDates.label(other)} · ${other.scoreLine()}，请确认是否另加")
        return row(MergeStatus.NEW, "只新增本场和缺少的关联资料")
    }

    private val rows by lazy { incoming.map(::classify) }

    fun preview(sourceDigest: String, localDigest: String) = DeviceMergePreview(
        sourceDigest, localDigest, rows, teams.size,
        teams.values.sumOf { it.players.size }, incoming.mapNotNull(MatchDates::year).distinct().sorted(),
        incoming.count { !it.isFinal && !it.isScheduled }, identities = identities.issues, choices = choices.toMap(),
        season = source.seasonBook?.let { seasonMerge(local, it, source.seasonSubjects(), listOf(identities)) },
    )

    fun selectedGames(selected: Set<String>) = incoming.filter { it.id in selected }

    /** Called inside the repository's Room transaction, after rechecking the user's exact preview. */
    suspend fun commit(db: LocalDatabase, selected: Set<String>) {
        val games = selectedGames(selected)
        check(games.size == selected.size && rows.none { it.id in selected && !it.status.selectable })
        val required = games.flatMap { listOf(it.home.id, it.away.id) }.toSet()
        val savedTeams = existingTeams.map { it.id }.toSet()
        fun Team.entity() = TeamEntity(id, name, GameJson.encodeToString(this), isOpponent)
        val dao = db.dao()
        for (team in teams.values.mapNotNull(identities::resolved).distinctBy { it.id }) {
            if (team.id in required && team.id !in savedTeams) dao.insertTeam(team.entity())
        }
        for (team in identities.linkedTeams) {
            if (team.id in required) dao.updateTeam(team.entity())
        }
        val payloads = source.games.associateBy { it.id }
        for (game in games) {
            currentCoroutineContext().ensureActive()
            val sourceRow = payloads.getValue(game.id)
            val payload = if (game == original[game.id]) sourceRow.payload else GameJson.encodeToString(game)
            val row = GameEntity(game.id, payload, game.revision, sourceRow.updatedAt, sourceRow.payloadVersion)
            if (game.id.lowercase() in existingIDs) dao.updateGame(row) else dao.insertGame(row)
        }
        val known = local.operations.mapTo(hashSetOf()) { it.id }
        for (raw in source.operations) if (raw.gameID in selected && raw.id !in known) {
            val op = identities.resolveOperation(raw)
            currentCoroutineContext().ensureActive()
            dao.insertOperation(OperationEntity(op.id, op.gameID, op.action, op.baseRevision, op.createdAt))
        }
        for (draft in source.drafts) if (draft.gameID in selected)
            dao.insertCorrectionDraft(CorrectionDraftEntity(draft.gameID, draft.payload, draft.updatedAt))
    }
}

/** Stored in the app's no-backup directory, separate from the immutable pre-upgrade SQLite archive. */
internal object MergeRecovery {
    fun files(root: File) = File(root, "pre-merge").listFiles().orEmpty()
        .filter { it.isFile && it.extension == "bmandroid" }.sortedByDescending { it.name }

    fun save(root: File, bytes: ByteArray) {
        val directory = File(root, "pre-merge")
        check(directory.isDirectory || directory.mkdirs()) { "无法创建合并前副本目录" }
        val temp = File.createTempFile("snapshot-", ".part", directory)
        try {
            FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            val readBack = temp.readBytes()
            check(bytes.contentEquals(readBack)) { "合并前副本校验失败" }
            AndroidDeviceBackup.decode(readBack)
            val target = File(directory, "${System.currentTimeMillis()}-${bytes.mergeDigest()}.bmandroid")
            check(!target.exists() && temp.renameTo(target)) { "无法保存合并前副本" }
        } finally {
            temp.delete()
        }
    }
}
