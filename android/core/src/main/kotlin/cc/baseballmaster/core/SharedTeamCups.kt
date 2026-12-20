package cc.baseballmaster.core

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Membership uses shared document IDs. Never serialize these groups as a personal SeasonBook. */
@Serializable
data class SharedTeamCup(val id: String, val name: String, val gameIDs: List<String>, val revision: Long) {
    init {
        require(id == appleUUID(id) && revision > 0 && name.isNotBlank() && name.length <= 80)
        require(gameIDs.all { it == appleUUID(it) })
    }
}

@Serializable
data class TeamCupList(val teamID: String, val cups: List<SharedTeamCup>, val addableGameIDs: List<String>) {
    init {
        require(teamID == appleUUID(teamID))
        require(cups.distinctBy { it.id }.size == cups.size)
        require(addableGameIDs.all { it == appleUUID(it) })
        val games = cups.flatMap { it.gameIDs } + addableGameIDs
        require(games.toHashSet().size == games.size)
    }
}

/** Bind reads and submissions to the device, access grant and recovery epoch that provided the list. */
@ConsistentCopyVisibility
data class AuthorizedCups internal constructor(
    val list: TeamCupList, val member: RemoteTeam, internal val deviceID: String, internal val recoveryEpoch: String,
) {
    fun validFor(state: TeamDirectoryState): Boolean =
        !state.credentialExpired && !state.requiresRecoveryReview && state.deviceID == deviceID &&
            state.directory?.recoveryEpoch == recoveryEpoch && state.directory.teams.contains(member) && member.id == list.teamID

    fun mutation(id: String, name: String, gameIDs: Set<String>, deleted: Boolean = false): TeamCupChange {
        val prior = list.cups.firstOrNull { it.id == appleUUID(id) }
        val title = name.trim()
        require(title.isNotBlank() && title.length <= 80 && title.none { it.code < 32 || it.code == 127 })
        val previous = prior?.gameIDs.orEmpty().toSet()
        require(if (deleted) prior != null && gameIDs.isEmpty() && title == prior.name
            else list.addableGameIDs.toSet().containsAll(gameIDs - previous))
        when (member.role) {
            TeamRole.admin -> Unit
            TeamRole.scorer -> require(prior != null && !deleted && title == prior.name &&
                gameIDs.size > previous.size && gameIDs.containsAll(previous))
            TeamRole.member -> error("仅管理员和负责记分的成员可修改球队赛会")
        }
        return TeamCupChange(this, buildJsonObject {
            put("operationID", UUID.randomUUID().toString())
            put("id", appleUUID(id))
            put("name", title)
            putJsonArray("gameIDs") { gameIDs.sorted().forEach { add(it) } }
            put("expectedRevision", prior?.revision ?: 0L)
            put("deleted", deleted)
        })
    }
}

/** Retain this object for retries after an uncertain reply, including the original operationID. */
class TeamCupChange internal constructor(internal val original: AuthorizedCups, internal val body: JsonObject)

fun TeamDirectorySession.teamCups(teamID: String): AuthorizedCups = readTeamCups(appleUUID(teamID), null)
fun TeamDirectorySession.saveTeamCups(change: TeamCupChange): AuthorizedCups =
    readTeamCups(change.original.member.id, change)

private fun TeamDirectorySession.readTeamCups(id: String, change: TeamCupChange?): AuthorizedCups =
    synchronized(storage.monitor) {
        if (change != null) {
            check(change.original.validFor(snapshot())) { "球队授权已变化，请刷新" }
            refresh()
        }
        val before = snapshot()
        check(before.deviceID != null && !before.credentialExpired && !before.requiresRecoveryReview)
        val member = before.directory?.teams?.singleOrNull { it.id == id } ?: error("当前设备无法访问这支球队")
        check(change == null || change.original.validFor(before)) { "球队授权已变化，请刷新" }
        val answer = client.transport.request(if (change == null) "GET" else "POST", "teams/$id/cups", change?.body)
        val list = TeamDirectoryJson.format.decodeFromJsonElement<TeamCupList>(answer)
        require(list.teamID == id)
        val result = AuthorizedCups(list, member, before.deviceID, before.directory.recoveryEpoch)
        // Like the match directory, never hand an older grant to the UI after membership changes.
        refresh()
        check(result.validFor(snapshot())) { "球队权限变化，请重新读取" }
        result
    }
