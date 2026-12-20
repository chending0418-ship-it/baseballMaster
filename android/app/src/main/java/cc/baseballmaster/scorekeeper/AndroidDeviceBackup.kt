package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.AppleSourceBackup
import cc.baseballmaster.core.AppleWireJson
import cc.baseballmaster.core.CorrectionDraft
import cc.baseballmaster.core.GameJson
import cc.baseballmaster.core.Roster
import cc.baseballmaster.core.Team
import cc.baseballmaster.core.SeasonBook
import cc.baseballmaster.core.SeasonBackup
import cc.baseballmaster.core.SeasonSubjects
import cc.baseballmaster.core.hasRelations
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.*

/** Android-local recovery snapshot; this is explicitly not an iOS .bmbackup. */
@Serializable internal data class DeviceTeam(val id: String, val name: String, val payload: String, val isOpponent: Boolean)
@Serializable internal data class DeviceGame(val id: String, val payload: String, val revision: Long, val updatedAt: Long, val payloadVersion: Int)
@Serializable internal data class DeviceOperation(val id: String, val gameID: String, val action: String, val baseRevision: Long, val createdAt: Long)
@Serializable internal data class DeviceDraft(val gameID: String, val payload: String, val updatedAt: Long)
@Serializable internal data class DeviceAppleBackup(val id: String, val name: String, val gameCount: Int, val original: String, val current: String)
@Serializable internal data class DeviceAppleSource(val gameID: String, val backupID: String)
@Serializable internal data class DeviceTeamArchive(val id: String, val original: String)
@Serializable internal data class DeviceSnapshot(val currentTeamID: String?, val teams: List<DeviceTeam>, val games: List<DeviceGame>, val operations: List<DeviceOperation>, val drafts: List<DeviceDraft>, val appleBackups: List<DeviceAppleBackup> = emptyList(), val appleSources: List<DeviceAppleSource> = emptyList(), val teamArchives: List<DeviceTeamArchive> = emptyList(), val seasonBook: SeasonBook? = null)
@Serializable private data class DeviceEnvelope(val format: String, val version: Int, val payload: String, val checksum: String)

internal object AndroidDeviceBackup {
    private const val LIMIT = 100_000_000
    private const val FORMAT = "BaseballMaster Android Device Backup"
    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }
    private fun hash(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    fun encode(snapshot: DeviceSnapshot): ByteArray {
        validate(snapshot)
        val version = if (snapshot.seasonBook != null) 4 else if (snapshot.teamArchives.isNotEmpty()) 3 else if (snapshot.appleBackups.isEmpty() && snapshot.appleSources.isEmpty()) 1 else 2
        val value = json.encodeToJsonElement(snapshot).jsonObject - "seasonBook"
        val fields = when (version) {
            1 -> value - "appleBackups" - "appleSources" - "teamArchives"
            2 -> value - "teamArchives"
            4 -> value + ("seasonBook" to SeasonBackup.encode(requireNotNull(snapshot.seasonBook)))
            else -> value
        }
        val payload = JsonObject(fields).toString().toByteArray(Charsets.UTF_8)
        val data = json.encodeToString(DeviceEnvelope(FORMAT, version, Base64.getEncoder().encodeToString(payload), hash(payload))).toByteArray(Charsets.UTF_8)
        require(data.size <= LIMIT) { "备份超过 100 MB" }
        return data
    }
    fun decode(bytes: ByteArray): DeviceSnapshot {
        require(bytes.size <= LIMIT) { "备份超过 100 MB" }
        val outer = json.decodeFromJsonElement<DeviceEnvelope>(AppleWireJson.parse(bytes))
        require(outer.format == FORMAT && outer.version in 1..4) { "备份格式或版本不受支持" }
        val payload = Base64.getDecoder().decode(outer.payload)
        require(hash(payload) == outer.checksum) { "备份校验失败" }
        val raw = AppleWireJson.parse(payload).jsonObject
        require(("seasonBook" in raw) == (outer.version == 4)) { "赛会资料需要 Android 备份格式 4" }
        val book = raw["seasonBook"]?.let(SeasonBackup::decode)
        val decoded = json.decodeFromJsonElement<DeviceSnapshot>(JsonObject(raw - "seasonBook"))
        return decoded.copy(seasonBook = book).let {
            require(outer.version >= 2 || it.appleBackups.isEmpty() && it.appleSources.isEmpty()) { "来源备份需要格式 2" }
            require(outer.version >= 3 || it.teamArchives.isEmpty()) { "球队档案需要格式 3" }
            val bound = validate(it)
            if (bound == book) it else it.copy(seasonBook = bound)
        }
    }
    private fun validate(snapshot: DeviceSnapshot): SeasonBook? {
        require(snapshot.teamArchives.size <= 100 && snapshot.teamArchives.map { it.id }.distinct().size == snapshot.teamArchives.size) { "档案过多或编号重复" }
        var archiveBytes = 0L
        snapshot.teamArchives.forEach {
            val bytes = Base64.getDecoder().decode(it.original)
            archiveBytes += bytes.size
            require(archiveBytes <= TeamArchiveBytes.libraryLimit) { "档案库超过 50 MB" }
            TeamArchiveBytes.validate(it.id, bytes)
        }
        require(snapshot.teams.map { it.id }.distinct().size == snapshot.teams.size && snapshot.games.map { it.id }.distinct().size == snapshot.games.size && snapshot.operations.map { it.id }.distinct().size == snapshot.operations.size && snapshot.drafts.map { it.gameID }.distinct().size == snapshot.drafts.size) { "备份编号重复" }
        val teams = snapshot.teams.map { entity ->
            val team = GameJson.decodeFromString<Team>(entity.payload)
            require(entity.id == team.id && entity.name == team.name && entity.isOpponent == team.isOpponent && team.name.isNotBlank()) { "球队资料不一致" }
            team.players.forEach(Roster::validate)
            team
        }
        require(snapshot.currentTeamID == null || teams.any { it.id == snapshot.currentTeamID && !it.isOpponent }) { "当前球队不存在" }
        val games = snapshot.games.associate { entity ->
            val game = GameRepository.decode(GameEntity(entity.id, entity.payload, entity.revision, entity.updatedAt, entity.payloadVersion))
            require(entity.id == game.id) { "比赛编号不一致" }
            game.id to game
        }
        require(snapshot.appleBackups.map { it.id }.distinct().size == snapshot.appleBackups.size && snapshot.appleSources.map { it.gameID }.distinct().size == snapshot.appleSources.size) { "来源备份编号重复" }
        val links = snapshot.appleSources.associate { it.gameID to it.backupID }
        val sourceIDs = snapshot.appleBackups.map { it.id }.toSet()
        require(games.filterValues { it.appleSourceID != null }.keys == links.keys && links.all { (gameID, sourceID) -> games[gameID]?.appleSourceID == sourceID }) { "比赛的来源标记或映射缺失" }
        require(links.values.all { it in sourceIDs } && links.keys.all { it in games }) { "比赛来源缺失" }
        val originalOperationOwners = mutableMapOf<String, String>()
        val personal = mutableSetOf<String>()
        snapshot.appleBackups.forEach { source ->
            val original = Base64.getDecoder().decode(source.original); val current = Base64.getDecoder().decode(source.current)
            val old = AppleSourceBackup.prepare(original)
            require(original.personalIDs().all(personal::add)) { "来源中有重复的个人记录编号" }
            require(old.digest == source.id) { "原始来源校验失败" }
            old.games(source.id).forEach { game ->
                (game.journal + game.historyRevisions.flatMap { it.previousRecords }).map { it.id.lowercase(java.util.Locale.ROOT) }.distinct().forEach { id ->
                    require(originalOperationOwners.put(id, game.id) == null) { "不同来源比赛的原始操作编号重复" }
                }
            }
            val next = AppleSourceBackup.validateLineage(original, current)
            require(source.name == old.name && source.gameCount == next.games().size) { "来源摘要不一致" }
            val imported = next.games(source.id)
            require(links.filterValues { it == source.id }.keys == imported.map { it.id }.toSet()) { "来源比赛映射不完整" }
            imported.forEach { game -> require(GameJson.encodeToJsonElement(game) == GameJson.encodeToJsonElement(games.getValue(game.id))) { "比赛与原始来源不一致" } }
            // The source snapshot keeps the lineup at game time. The current roster can have
            // new numbers or retired players. Unselected source teams need no local row.
            val participants = imported.flatMap { listOf(it.home.id, it.away.id) }.toSet()
            next.teams().filter { it.id in participants }.forEach { team ->
                require(teams.any { it.id == team.id && it.isOpponent == team.isOpponent && it.source == "local" }) {
                    "来源球队身份不一致"
                }
            }
        }
        require(snapshot.drafts.none { it.gameID in links }) { "来源比赛包含尚不支持的纠错草稿" }
        require(snapshot.operations.all { op ->
            originalOperationOwners[op.id.lowercase(java.util.Locale.ROOT)]?.let { owner ->
                val source = games.getValue(owner)
                owner == op.gameID && (source.journal + source.historyRevisions.flatMap { it.previousRecords }).any { record ->
                    record.id.equals(op.id, true) && runCatching {
                        val prior = if (record.command.kind == "pitch" && op.action == record.command.pitch?.name)
                            cc.baseballmaster.core.Command("pitch", pitch = record.command.pitch)
                        else GameJson.decodeFromString<cc.baseballmaster.core.Command>(op.action)
                        val timed = prior.copy(at = prior.at.takeIf { it != 0L } ?: record.command.at)
                        val submitted = if (record.command.earnedRunVersion == 1 && timed.earnedRunVersion == null)
                            timed.copy(earnedRunVersion = 1) else timed
                        record.copy(command = submitted).withExplicitPath() == record.withExplicitPath()
                    }.getOrDefault(false)
                }
            } ?: true
        }) { "本机操作编号与原始来源历史冲突" }
        snapshot.operations.forEach { require(it.gameID in games && it.baseRevision >= 0 && it.id.isNotBlank() && it.action.isNotEmpty()) { "操作记录无效" } }
        snapshot.drafts.forEach { draft ->
            val game = games[draft.gameID] ?: error("纠错草稿比赛不存在")
            val parsed = GameJson.decodeFromString<CorrectionDraft>(draft.payload)
            require(parsed.gameID == draft.gameID && parsed.baseRevision <= game.revision) { "纠错草稿无效" }
        }
        return snapshot.seasonBook?.let {
            require(it.hasRelations)
            SeasonSubjects.native(teams, games.values.toList()).resolve(it)
        }
    }
}
