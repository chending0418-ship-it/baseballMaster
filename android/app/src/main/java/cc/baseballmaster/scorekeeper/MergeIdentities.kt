package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.util.Base64
import kotlinx.serialization.json.*

internal data class MergeIdentity(val id: String, val label: String, val candidates: Map<String, String>)

/** Only the receiving library is trusted to remember choices. Foreign links never grant identity. */
internal class MergeIdentities(local: DeviceSnapshot, incoming: List<Team>, private val choices: Map<String, String>) {
    private val saved = local.teams.map { GameJson.decodeFromString<Team>(it.payload) }
    private val members = saved.flatMap { t -> t.players.map { it.id.lowercase() to t.id } }.toMap()
    private val sourceIDs = incoming.flatMap { t -> listOf(t.id) + t.players.map { it.id } }.toSet()
    private val resolved = mutableMapOf<String, Team>()
    private val replacements = mutableMapOf<String, String>()
    private val used = mutableSetOf<String>()
    val issues = mutableListOf<MergeIdentity>()
    val linkedTeams = mutableListOf<Team>()

    init {
        for (team in incoming.distinctBy { it.id }) resolve(team.copy(backupLinks = emptyMap()))
    }

    private fun choose(id: String, label: String, candidates: Map<String, String>, occupied: Boolean = false): String? {
        if (candidates.isEmpty() && !occupied) return id
        val options = candidates + (id to "保留独立身份")
        issues += MergeIdentity(id, label, options)
        return choices[id]?.takeIf { it in options && it !in used }
    }

    private fun resolve(team: Team) {
        val linked = saved.filter { it.backupLinks[team.id] == it.id }
        val exact = saved.singleOrNull { it.id.equals(team.id, true) }
        if (linked.size > 1 || exact != null && linked.any { it.id != exact.id }) return
        val pool = saved.filter { it.source == "local" && it.isOpponent == team.isOpponent }
        var target = exact ?: linked.singleOrNull()
        if (target == null) {
            val matches = pool.filter { it.name.trim().equals(team.name.trim(), true) && it.id !in sourceIDs }
            val choice = choose(team.id, "${team.name} · ${team.players.size} 人 · ${team.id.take(8)}",
                matches.associate { it.id to "对应 ${it.name} · ${it.players.size} 人 · ${it.id.take(8)}" },
                pool.any { it.id in sourceIDs && it.name.trim().equals(team.name.trim(), true) }) ?: return
            if (choice != team.id) target = matches.single { it.id == choice }
        }
        if (target == null) {
            if (team.players.any { it.id.lowercase() in members }) return
            resolved[team.id] = team
            return
        }
        if (target !in pool || target.id in used || target.id != team.id && target.id in sourceIDs) return
        val teamLinks = mutableMapOf<String,String>()
        if (target.id != team.id) teamLinks[team.id] = target.id
        val players = target.players.associateBy { it.id }
        val taken = mutableSetOf<String>()
        var missing = false
        for (player in team.players) {
            if (members[player.id.lowercase()]?.let { it != target.id } == true) return
            val exactPlayer = target.players.singleOrNull { it.id.equals(player.id, true) }
            val known = target.backupLinks[player.id]
            val id = when {
                exactPlayer != null -> exactPlayer.id
                known == player.id || known in players -> known!!
                else -> {
                    val matches = target.players.filter { p ->
                        p.id !in sourceIDs && (p.name.trim().equals(player.name.trim(), true) ||
                            player.englishName.isNotBlank() && p.englishName.equals(player.englishName, true) ||
                            p.jerseyNumbers.any { it in player.jerseyNumbers })
                    }
                    val choice = choose(player.id, "${team.name} · #${player.number} ${player.name}",
                        matches.associate { it.id to "对应 #${it.number} ${it.name} · ${it.id.take(8)}" })
                    if (choice == null) { missing = true; continue }
                    choice
                }
            }
            if (id != player.id && id in sourceIDs || !taken.add(id) || id in used) {
                missing = true
                continue
            }
            if (id != player.id || player.id in choices) teamLinks[player.id] = id
        }
        if (missing) return
        used += target.id
        used += taken
        replacements.putAll(teamLinks.filter { it.key != it.value })
        // Do not change the current roster to reflect a historical lineup. Missing members live
        // in their original game snapshots and are included by the season statistics projection.
        val localTeam = target.copy(backupLinks = target.backupLinks + teamLinks)
        if (localTeam != target) linkedTeams += localTeam
        resolved[team.id] = localTeam
    }

    fun hasResolved(teamID: String) = teamID in resolved

    fun resolved(team: Team): Team? = resolved[team.id]

    fun resolveGame(game: Game): Game {
        val stripped = game.copy(home = game.home.copy(backupLinks = emptyMap()), away = game.away.copy(backupLinks = emptyMap()))
        if (replacements.isEmpty() && stripped.checkpoint?.contains("backupLinks") != true &&
            stripped.historyRevisions.none { it.previousCheckpoint.contains("backupLinks") }) return stripped
        return GameJson.decodeFromJsonElement(remap(GameJson.encodeToJsonElement(stripped)))
    }

    fun mapped(id: String): String = replacements[id.lowercase()] ?: replacements[id] ?: id

    fun resolveOperation(op: DeviceOperation): DeviceOperation {
        if (replacements.isEmpty() || !op.action.startsWith("{")) return op
        val raw = GameJson.parseToJsonElement(op.action)
        val mapped = remap(raw)
        return if (raw == mapped) op else op.copy(action = mapped.toString())
    }

    /** Both platforms store checkpoints as encoded documents. Only complete identity tokens change. */
    fun remap(value: JsonElement, key: String = "", apple: Boolean = false): JsonElement {
        if (replacements.isEmpty() && apple) return value
        return when (value) {
            is JsonObject -> {
                val source = if (apple) value else value - "backupLinks"
                val fields = source.entries.associate { (name, child) -> mapped(name) to remap(child, name, apple) }
                require(fields.size == source.size) { "对应关系造成编号冲突" }
                JsonObject(fields)
            }
            is JsonArray -> JsonArray(value.map { remap(it, key, apple) })
            is JsonPrimitive -> when {
                !value.isString -> value
                key in setOf("checkpoint","previousCheckpoint") -> {
                    val raw = if (apple) Base64.getDecoder().decode(value.content) else value.content.toByteArray()
                    val result = remap(AppleWireJson.parse(raw), apple = apple).toString()
                    JsonPrimitive(if (apple) Base64.getEncoder().encodeToString(result.toByteArray()) else result)
                }
                key in setOf("text","title","summary","reason","name","chineseName","englishName","note") -> value
                else -> mapped(value.content).let { if (it == value.content) value else JsonPrimitive(if (apple) it.uppercase() else it) }
            }
        }
    }
}
