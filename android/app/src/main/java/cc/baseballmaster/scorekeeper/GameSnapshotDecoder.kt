package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.Game
import cc.baseballmaster.core.GameJson
import cc.baseballmaster.core.Team
import kotlinx.coroutines.CancellationException

internal data class LocalSnapshot(
    val teams: List<Team>, val games: List<Game>,
    val skippedTeams: Int, val skippedGames: Int,
)

/** Strict decoding remains mandatory for edits and backups. Only the display snapshot isolates rows. */
internal class GameSnapshotDecoder(private val decode: (GameEntity) -> Game = GameRepository::decode) {
    private val cache = mutableMapOf<String, Pair<GameEntity, Game>>()
    private inline fun <T> isolate(read: () -> T): T? = try {
        read()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

    fun snapshot(teams: List<TeamEntity>, games: List<GameEntity>): LocalSnapshot {
        val usableTeams = teams.mapNotNull { row ->
            isolate { GameJson.decodeFromString<Team>(row.payload).also { check(it.id == row.id) } }
        }
        val usableGames = decode(games)
        return LocalSnapshot(usableTeams, usableGames, teams.size - usableTeams.size, games.size - usableGames.size)
    }

    fun decode(rows: List<GameEntity>): List<Game> {
        cache.keys.retainAll(rows.mapTo(mutableSetOf()) { it.id })
        return rows.mapNotNull { row ->
            cache[row.id]?.takeIf { it.first == row }?.second ?: run {
                cache.remove(row.id)
                isolate { decode(row).also { check(it.id == row.id) } }?.also { cache[row.id] = row to it }
            }
        }
    }
}
