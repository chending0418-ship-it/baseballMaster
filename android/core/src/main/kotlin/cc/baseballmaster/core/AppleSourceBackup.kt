package cc.baseballmaster.core

import java.math.BigDecimal
import java.security.MessageDigest
import kotlinx.serialization.json.*

/** Source-backed local import. Read-only history is replay-checked; edits use the strict lossless subset.
 * The complete original envelope remains authoritative; this never calls the native wire exporter.
 */
class AppleSourceBackup private constructor(
    private val bytes: ByteArray,
    private val inspection: AppleBackupInspection,
    private val projected: List<Game>,
    private val rosters: List<Team>,
) {
    val digest: String = hash(bytes)
    val seasonBook: SeasonBook? get() = inspection.seasonBook
    val currentTeamID: String? get() = inspection.snapshot["currentTeamID"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.let(::appleUUID)
    val name: String get() = rosters.firstOrNull { it.id == currentTeamID }?.name ?: "iOS 比赛备份"
    fun export(): ByteArray = bytes.copyOf()
    fun games(sourceID: String = digest): List<Game> {
        require(Regex("[a-f0-9]{64}").matches(sourceID))
        return projected.map { GameJson.decodeFromString<Game>(GameJson.encodeToString(it)).copy(appleSourceID = sourceID) }
    }
    fun teams(): List<Team> = rosters.map { GameJson.decodeFromString(GameJson.encodeToString(it)) }

    /** Throws before the import UI offers editing for a source we cannot faithfully replay. */
    fun requireContinuable(gameID: String) {
        try {
            AppleGameContinuation.create(bytes, gameID)
        } catch (failure: Exception) {
            throw IllegalArgumentException(failure.message ?: "来源历史无法完整重放，请只读核对", failure)
        }
    }

    fun appendPitch(gameID: String, action: PitchAction, operationID: String, atMillis: Long, preserveVersion: Boolean = false): AppleSourceBackup {
        require(projected.any { it.id == appleUUID(gameID) }) { "来源中没有这场比赛" }
        val next = AppleGameContinuation.create(bytes, gameID).appendPitch(action, operationID, atMillis, preserveVersion).exportBackup()
        return prepare(next)
    }

    fun appendCommand(gameID: String, command: Command, operationID: String, preserveVersion: Boolean = false): AppleSourceBackup {
        require(projected.any { it.id == appleUUID(gameID) }) { "来源中没有这场比赛" }
        require(command.earnedRunVersion == null || command.earnedRunVersion == 1) { "不支持的自责分版本" }
        if (command.kind == "pitch" && command.playRuling == null) {
            require(command == Command("pitch", pitch = command.pitch, at = command.at, earnedRunVersion = command.earnedRunVersion)) { "来源投球含尚未支持的附加资料" }
            return appendPitch(gameID, requireNotNull(command.pitch), operationID, command.at, preserveVersion)
        }
        val original = projected.single { it.id == appleUUID(gameID) }
        val automaticRuling = command.kind == "play" && !preserveVersion &&
            (command.outcome == Outcome.doublePlay || command.outcome?.isHit == true && !original.isTop &&
                original.rules.regulationInnings?.let { original.inning >= it } == true)
        if (automaticRuling || command.playRuling != null || command.kind in setOf("pitcher", "batter", "lineup", "runner", "droppedThirdStrike") ||
            command.kind == "play" && (command.needsPlaySnapshot || command.observation != null || command.fielding != null)) {
            return AppleJournalEdit(bytes, inspection.snapshot, gameID, operationID, command.at).append(command, preserveVersion)
        }
        if (command.kind == "play") return prepare(ApplePlayAppend.append(bytes, gameID, command, operationID, preserveVersion))
        return prepare(AppleLifecycleAppend.append(bytes, gameID, command, operationID))
    }

    fun correct(gameID: String, index: Int, command: Command, reason: String, operationID: String, atMillis: Long): AppleSourceBackup =
        AppleJournalEdit(bytes, inspection.snapshot, gameID, operationID, atMillis).correct(index, command, reason)

    fun correctRecord(gameID: String, index: Int, record: RecordedCommand, reason: String, operationID: String, atMillis: Long): AppleSourceBackup =
        AppleJournalEdit(bytes, inspection.snapshot, gameID, operationID, atMillis)
            .correct(index, record.command, reason, record.statisticsRuling)

    companion object {
        fun prepare(input: ByteArray): AppleSourceBackup {
            val bytes = input.copyOf()
            val inspection = AppleBackupEnvelope.inspect(bytes)
            val snapshot = inspection.snapshot
            require(snapshot.keys.all { it in setOf("teams", "opponentTeams", "currentTeamID", "seasons", "playerGameRecords", "games", "archivedTeams", "seasonBook") }) { "备份含尚不支持的数据类别，未导入任何资料" }
            val rosters = AppleRosterBackup.decode(inspection)
            val members = rosters.flatMap { it.players }.map { it.id }.toSet()
            val seasons = snapshot.getValue("seasons").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet()
            val personal = snapshot.getValue("playerGameRecords").jsonArray
            personal.forEach { raw ->
                val row = raw.jsonObject
                require(appleUUID(row.getValue("playerID").jsonPrimitive.content) in members &&
                    row.getValue("seasonID").jsonPrimitive.content in seasons) { "个人记录缺少球员或赛季，原文件未修改" }
                require(row.getValue("date").jsonPrimitive.doubleOrNull?.isFinite() == true &&
                    row.getValue("opponent").jsonPrimitive.isString && row.getValue("result").jsonPrimitive.isString) { "个人记录资料不完整" }
            }
            val teams = rosters.map { it.id }.toSet()
            val ownTeams = rosters.filter { !it.isOpponent }.map { it.id }.toSet()
            val games = snapshot.getValue("games").jsonArray.map { raw ->
                val stored = raw.jsonObject
                val id = stored.getValue("id").jsonPrimitive.content
                require(stored.getValue("status").jsonPrimitive.int != 2) { "尚未开始的预告比赛暂不能完整导入，整批未写入" }
                require(stored["historySourceID"]?.takeUnless { it == JsonNull } == null) { "带历史来源关联的比赛暂不能安全去重，整批未写入" }
                val game = AppleReplayPrototype.replay(stored)
                require(game.ourTeamID in ownTeams && game.ourTeamID in listOf(game.home.id, game.away.id) && game.home.id in teams && game.away.id in teams) { "比赛的本队或对手不在备份名单中，未导入任何资料" }
                require(stored.getValue("isHome").jsonPrimitive.boolean == (game.ourTeamID == game.home.id)) { "本队与主客场标记不一致，整批未写入" }
                stored["opponentTeamID"]?.takeUnless { it == JsonNull }?.let { opponent -> require(appleUUID(opponent.jsonPrimitive.content) == (if (game.ourTeamID == game.home.id) game.away.id else game.home.id)) { "对手身份不一致，整批未写入" } }
                fun date(key: String) = stored[key]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.let {
                    BigDecimal(it).add(BigDecimal("978307200")).movePointRight(3).longValueExactOrFloor()
                }
                // Dates and clock values are source facts, not inferred from the last scoring command.
                game.copy(createdAt = requireNotNull(date("createdAt")), updatedAt = requireNotNull(date("updatedAt")),
                    scheduledAt = date("scheduledAt"), playedAt = date("playedAt"), startedAt = date("startedAt"),
                    statisticsIncomplete = game.statisticsIncomplete || stored.getValue("state").jsonObject["pitchingOutsReviewRequired"]?.jsonPrimitive?.booleanOrNull == true,
                    // Compatibility with current iOS StoredGame.yearID; do not change iOS policy.
                    playedTimeZoneID = stored["playedTimeZoneID"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content ?: "UTC",
                    endedAt = stored.getValue("state").jsonObject["endedAt"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.let { BigDecimal(it).add(BigDecimal("978307200")).movePointRight(3).longValueExactOrFloor() },
                    clockElapsedMs = stored.getValue("state").jsonObject["clockElapsedSeconds"]?.jsonPrimitive?.content?.let { BigDecimal(it).movePointRight(3).longValueExactOrFloor() } ?: 0,
                    clockRunningSince = stored.getValue("state").jsonObject["clockRunningSince"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.let { BigDecimal(it).add(BigDecimal("978307200")).movePointRight(3).longValueExactOrFloor() })
            }
            val originalOwners = mutableMapOf<String, String>()
            games.forEach { game -> (game.journal + game.historyRevisions.flatMap { it.previousRecords }).map { it.id.lowercase(java.util.Locale.ROOT) }.distinct().forEach { id ->
                require(originalOwners.put(id, game.id) == null) { "不同比赛的原始操作编号重复，整批未导入" }
            } }
            require(games.isNotEmpty() || personal.isNotEmpty() || inspection.seasonBook != null) { "备份中没有比赛或个人记录，请使用仅导入名单" }
            return AppleSourceBackup(bytes, inspection, games, rosters)
        }
        /** A restored source cannot rewrite old history under the same game identities. */
        fun validateLineage(original: ByteArray, current: ByteArray): AppleSourceBackup {
            if (original.contentEquals(current)) return prepare(original)
            val old = prepare(original); val next = prepare(current)
            val a = old.inspection.snapshot; val b = next.inspection.snapshot
            require(JsonObject(a - "games") == JsonObject(b - "games")) { "来源备份的球队或其他资料被改写" }
            val oldGames = a.getValue("games").jsonArray.map { it.jsonObject }
            val newGames = b.getValue("games").jsonArray.map { it.jsonObject }
            require(oldGames.map { it.getValue("id") } == newGames.map { it.getValue("id") }) { "来源比赛身份或顺序被改写" }
            var additions = 0
            var expected = old
            oldGames.zip(newGames).forEach { (before, after) ->
                if (before == after) return@forEach
                val id = appleUUID(before.getValue("id").jsonPrimitive.content)
                val target = next.projected.single { it.id == id }
                var prior = old.projected.single { it.id == id }
                val revisions = target.historyRevisions
                require(revisions.take(prior.historyRevisions.size) == prior.historyRevisions) { "来源原有更正记录被改写" }
                // Reconstruct each intermediate journal in chronological order. The next correction
                // stores the full journal that existed just before it, including intervening appends.
                fun extend(records: List<RecordedCommand>) {
                    require(records.take(prior.journal.size) == prior.journal) { "来源操作被改写或删除" }
                    for (record in records.drop(prior.journal.size)) {
                        require(++additions <= 10_000) { "来源续记过多，暂不能安全恢复" }
                        expected = expected.appendCommand(id, record.command, record.id, preserveVersion = record.command.earnedRunVersion == null)
                    }
                    prior = expected.projected.single { it.id == id }
                }
                for (i in prior.historyRevisions.size until revisions.size) {
                    val edit = revisions[i]
                    extend(edit.previousRecords)
                    val applied = (revisions.getOrNull(i + 1)?.previousRecords ?: target.journal).take(prior.journal.size)
                    require(applied.map { it.id } == prior.journal.map { it.id }) { "更正改变了来源操作身份" }
                    val index = applied.indices.singleOrNull {
                        applied[it].command != prior.journal[it].command ||
                            applied[it].statisticsRuling != prior.journal[it].statisticsRuling
                    }
                    require(index != null && ++additions <= 10_000) { "更正与原始操作不符" }
                    val record = applied[index]
                    expected = AppleJournalEdit(expected.bytes, expected.inspection.snapshot, id, edit.id, edit.at)
                        .correct(index, record.command, edit.reason, record.statisticsRuling, preserveVersion = true)
                    prior = expected.projected.single { it.id == id }
                }
                extend(target.journal)
                require(target.revision == prior.revision) { "来源修订与续记数量不一致" }
            }
            require(additions > 0) { "未续记的来源文件被重新编码或改写" }
            require(expected.inspection.snapshot == next.inspection.snapshot) { "来源续记与独立转换结果不一致" }
            require(JsonObject(AppleWireJson.parse(original).jsonObject - "payload" - "checksum") == JsonObject(AppleWireJson.parse(current).jsonObject - "payload" - "checksum")) { "来源文件元数据被改写" }
            return next
        }

        private fun BigDecimal.longValueExactOrFloor(): Long = setScale(0, java.math.RoundingMode.FLOOR).longValueExact()
        private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
