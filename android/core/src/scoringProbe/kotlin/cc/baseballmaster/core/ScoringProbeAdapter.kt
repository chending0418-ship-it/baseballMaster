package cc.baseballmaster.core

import cc.baseballmaster.scoring.ScoringProbe
import kotlinx.serialization.json.*

/**
 * Opt-in A/B probe only. The caller supplies detached, complete, synthetic local games.
 * This deliberately has no reference to a repository, network client, or commit callback.
 */
class ScoringProbeAdapter {
    private val engine = ScoringProbe()

    fun ping(): String = engine.ping()
    fun evaluate(input: String): String = engine.evaluate(input)

    fun statisticsInput(games: List<Game>, cups: Map<String, String>, query: JsonObject): String =
        buildJsonObject {
            put("version", 1)
            put("kind", "stats")
            put("query", query)
            putJsonArray("games") {
                for (game in games) addJsonObject {
                    require(game.isFinal && !game.isScheduled && !game.practice)
                    require(!game.statisticsIncomplete && !game.incompletePrefix)
                    val observation = game.ourTeamID == null && game.home.isOpponent && game.away.isOpponent
                    require(observation || game.ourTeamID == game.home.id || game.ourTeamID == game.away.id)
                    put("id", game.id)
                    put("date", requireNotNull(MatchDates.localPlayedAt(game)).toLocalDate().toString())
                    put("home", game.home.id)
                    put("away", game.away.id)
                    put("homeRuns", game.homeRuns)
                    put("awayRuns", game.awayRuns)
                    cups[game.id]?.let { put("cup", it) }
                    put("status", "final")
                    put("observation", observation)
                    putJsonArray("batting") {
                        for (team in listOf(game.away, game.home)) {
                            for (row in ReportStatisticsProjection.gameParticipants(game, team.id)) {
                                if (row.player.id !in game.batting) continue
                                addJsonObject {
                                    put("team", team.id)
                                    put("player", row.player.id)
                                    put("hits", row.batting.hits)
                                    put("atBats", row.batting.atBats)
                                }
                            }
                        }
                    }
                }
            }
        }.toString()

    // Corrections have their own audit identity, separate from the operation they change.
    sealed class Operation(val id: String) {
        class Pitch(id: String, val command: Command) : Operation(id)
        class Correct(id: String, val target: String) : Operation(id)
        class Revert(id: String, val target: String) : Operation(id)
    }

    fun fourthBallInput(start: Game, operations: List<Operation>): String = buildJsonObject {
        require(start.rules.mode == GameMode.standard && !start.isFinal && !start.isScheduled)
        put("version", 1)
        put("kind", "c02")
        putJsonObject("start") {
            putJsonArray("bases") { start.bases.forEach { add(JsonPrimitive(it)) } }
            put("batter", start.batter.id)
            put("balls", start.balls)
            put("strikes", start.strikes)
        }
        putJsonArray("operations") {
            for (op in operations) addJsonObject {
                put("id", op.id)
                when (op) {
                    is Operation.Pitch -> {
                        // Do not drop follow-ups, manual overrides or future fields to fit the pilot.
                        val command = op.command
                        val pitch = requireNotNull(command.pitch)
                        val ruling = command.playRuling
                        require(command == Command("pitch", pitch = pitch, playRuling = ruling))
                        put("type", pitch.name)
                        if (ruling != null) {
                            require(ruling == PlayRuling(pitchCase = ruling.pitchCase, pitchAdvances = ruling.pitchAdvances))
                            put("pitchCase", requireNotNull(ruling.pitchCase))
                            ruling.pitchAdvances?.let { moves ->
                                putJsonArray("pitchAdvances") { moves.forEach { add(it) } }
                            }
                        }
                    }
                    is Operation.Correct -> {
                        put("type", "correct")
                        put("target", op.target)
                    }
                    is Operation.Revert -> {
                        put("type", "revert")
                        put("target", op.target)
                    }
                }
            }
        }
    }.toString()
}
