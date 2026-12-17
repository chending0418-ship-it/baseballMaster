package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.Game
import cc.baseballmaster.core.GameJson
import cc.baseballmaster.core.History
import cc.baseballmaster.core.MatchDates
import cc.baseballmaster.core.Roster
import cc.baseballmaster.core.Team
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Only known, local explanations may be surfaced to the user; never echo untrusted file contents. */
internal class MergeBlocked(val reason: String) : IllegalStateException(reason)

internal enum class MergeStatus(val label: String) {
    NEW("新增"), DUPLICATE("重复"), CONTINUATION("可续记"), CONFLICT("待核对"), UNSUPPORTED("暂不兼容"),
}

internal data class MergeRow(
    val id: String, val title: String, val detail: String, val status: MergeStatus, val reason: String,
)

internal data class DeviceMergePreview(
    val sourceDigest: String, val localDigest: String, val rows: List<MergeRow>,
    val teamCount: Int, val playerCount: Int, val seasons: List<Int>, val unfinished: Int,
) {
    val additions get() = rows.filter { it.status == MergeStatus.NEW }.map { it.id }.toSet()
}

internal fun DeviceGame.readGame() = GameRepository.decode(GameEntity(id, payload, revision, updatedAt, payloadVersion))
private fun Game.scoreLine() = "${inning}局${if (isTop) "上" else "下"} · ${awayRuns}∶${homeRuns}"
private fun Game.records() = journal + historyRevisions.flatMap { it.previousRecords }
private fun Game.sharedOrLinked() = appleSourceID != null || historySourceID != null ||
    publishedScheduleTeamID != null || sharedRosterOrigin != null || postgameSharingChoice?.teamID != null ||
    home.source != "local" || away.source != "local" || records().any { it.command.scheduleSnapshot != null }

// A strict common history prefix is evidence for a review suggestion only. No existing row
// is ever updated by this importer, including when the source is a proven continuation.
private fun Game.continues(prior: Game): Boolean {
    if (checkpoint == null || checkpoint != prior.checkpoint || historyRevisions != prior.historyRevisions ||
        cursor != journal.size || prior.cursor != prior.journal.size || cursor <= prior.cursor ||
        journal.take(prior.cursor) != prior.journal) return false
    val before = History.stateBefore(this, History.draft(this), prior.cursor)
    return before.situation() == prior.situation() && before.batting == prior.batting &&
        before.pitching == prior.pitching && before.fielding == prior.fielding && before.entries == prior.entries
}

internal fun ByteArray.mergeDigest(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

/** Group by stable identity. Names, dates and scores may raise a warning but never establish identity. */
internal class DeviceMerge(private val local: DeviceSnapshot, private val source: DeviceSnapshot) {
    private val teams = source.teams.associate { it.id to GameJson.decodeFromString<Team>(it.payload) }
    private val existingTeams = local.teams.map { GameJson.decodeFromString<Team>(it.payload) }
    private val existing = local.games.map { it.readGame() }
    private val incoming = source.games.map { it.readGame() }
    private val existingIDs = existing.associateBy { it.id.lowercase() }
    private val incomingOperations = source.operations.groupBy { it.gameID }
    private val operationOwners = mutableMapOf<String, MutableSet<String>>()
    private val playerOwners = mutableMapOf<String, MutableSet<String>>()

    init {
        fun owner(map: MutableMap<String, MutableSet<String>>, id: String, value: String) {
            map.getOrPut(id.lowercase()) { mutableSetOf() }.add(value)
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
        (existingTeams + teams.values).forEach(::register)
        for (game in existing + incoming) {
            register(game.home)
            register(game.away)
            game.records().forEach { owner(operationOwners, it.id, game.id) }
        }
    }

    private fun teamConflict(side: Team): String? {
        val team = teams[side.id] ?: return "缺少关联球队，保留原备份"
        if (team.source != "local" || team.id.isBlank() || team.isOpponent != side.isOpponent ||
            team.players.distinctBy { it.id.lowercase() }.size != team.players.size ||
            (team.players + side.players).any { it.id.isBlank() || playerOwners.getValue(it.id.lowercase()).size != 1 })
            return "球队或球员身份需要核对"
        val saved = existingTeams.firstOrNull { it.id.equals(team.id, true) }
        if (saved != null && saved != team) return "本机已有同编号的不同名单"
        if (saved == null && existingTeams.any { it.name.trim().equals(team.name.trim(), true) })
            return "同名球队编号不同，需先核对球队和球员"
        return null
    }

    private fun classify(game: Game): MergeRow {
        val saved = existingIDs[game.id.lowercase()]
        val title = "${game.away.name} vs ${game.home.name}"
        val detail = "${MatchDates.label(game)} · ${game.scoreLine()}"
        fun row(status: MergeStatus, reason: String) = MergeRow(game.id, title, detail, status, reason)
        if (saved == game) return row(MergeStatus.DUPLICATE, "本机已有相同比赛")
        if (game.sharedOrLinked() || game.practice || game.incompletePrefix || game.id.isBlank())
            return row(MergeStatus.UNSUPPORTED, "共享、来源关联、练习或记录不完整的比赛不合并")
        if (saved != null) {
            val localLabel = "本机 ${saved.scoreLine()}"
            if (saved.id == game.id && !saved.sharedOrLinked() && saved.id !in local.drafts.map { it.gameID }) {
                if (runCatching { saved.continues(game) }.getOrDefault(false))
                    return row(MergeStatus.DUPLICATE, "传入的是旧进度，$localLabel")
                if (runCatching { game.continues(saved) }.getOrDefault(false))
                    return row(MergeStatus.CONTINUATION, "有后续记录，须另行确认。$localLabel")
            }
            return row(MergeStatus.CONFLICT, "同一比赛的内容不同，$localLabel")
        }
        if (existing.any { it.historySourceID.equals(game.id, true) })
            return row(MergeStatus.CONFLICT, "本机已有关联的历史比赛")
        for (side in listOf(game.home, game.away)) {
            teamConflict(side)?.let { return row(MergeStatus.CONFLICT, it) }
        }
        val time = game.playedAt ?: game.scheduledAt
        if (time != null && (existing + incoming).any { other ->
                other.id != game.id && (other.playedAt ?: other.scheduledAt) == time &&
                    setOf(other.home.id, other.away.id) == setOf(game.home.id, game.away.id)
            }) return row(MergeStatus.CONFLICT, "相同球队和比赛时间，需确认是否为两场")
        val ids = game.records().map { it.id } + incomingOperations[game.id].orEmpty().map { it.id }
        if (ids.any { operationOwners.getValue(it.lowercase()).size != 1 })
            return row(MergeStatus.CONFLICT, "与另一场比赛共用操作编号")
        if (runCatching {
                (game.home.players + game.away.players).forEach(Roster::validate)
                require(game.cursor in 0..game.journal.size && game.correctionBoundary in 0..game.cursor)
                require(game.home.id.lowercase() != game.away.id.lowercase())
                require(game.journal.distinctBy { it.id.lowercase() }.size == game.journal.size)
                require(game.journal.all { it.id.isNotBlank() })
                require(game.ourTeamID == null || game.ourTeamID in setOf(game.home.id, game.away.id))
                if (!game.scheduledSetupPending) {
                    val replay = History.stateBefore(game, History.draft(game), game.cursor)
                    require(!replay.sharedOrLinked() && replay.situation() == game.situation() &&
                        replay.entries == game.entries && replay.totalPitches == game.totalPitches &&
                        replay.homeErrors == game.homeErrors && replay.awayErrors == game.awayErrors &&
                        replay.homeHits == game.homeHits && replay.awayHits == game.awayHits &&
                        replay.homeRunsByInning == game.homeRunsByInning && replay.awayRunsByInning == game.awayRunsByInning &&
                        replay.batting == game.batting && replay.pitching == game.pitching && replay.fielding == game.fielding)
                }
            }.isFailure) return row(MergeStatus.UNSUPPORTED, "本场阵容、逐球重放或统计校验未通过")
        return row(MergeStatus.NEW, "只新增本场和缺少的关联资料")
    }

    fun preview(sourceDigest: String, localDigest: String) = DeviceMergePreview(
        sourceDigest, localDigest, incoming.map(::classify), teams.size,
        teams.values.sumOf { it.players.size }, incoming.mapNotNull(MatchDates::year).distinct().sorted(),
        incoming.count { !it.isFinal && !it.isScheduled },
    )

    fun additions(selected: Set<String>): DeviceSnapshot {
        val required = incoming.filter { it.id in selected }.flatMap { listOf(it.home.id, it.away.id) }.toSet()
        val existingTeamIDs = existingTeams.map { it.id }.toSet()
        return DeviceSnapshot(null, source.teams.filter { it.id in required && it.id !in existingTeamIDs },
            source.games.filter { it.id in selected }, source.operations.filter { it.gameID in selected },
            source.drafts.filter { it.gameID in selected })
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
