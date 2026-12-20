package cc.baseballmaster.core

data class PlayerStatisticsSelection(
    val eligibleGames: List<Game>,
    val selectedGames: List<Game>,
    val statistics: SeasonPlayerStatistics,
    val recent3: SeasonPlayerStatistics,
    val recent10: SeasonPlayerStatistics,
    val scope: ReportStatisticsScope,
)

/** Personal statistics use only selected completed games where this player participated. */
object PlayerStatisticsProjection {
    fun calculate(
        team: Team,
        player: Player,
        all: List<Game>,
        year: Int?,
        mode: GameMode? = null,
        scopeIDs: Set<String>? = null,
        selectedIDs: Set<String>? = null,
    ): PlayerStatisticsSelection {
        val current = team.players.firstOrNull { it.id == player.id }
        // A KMP range can span several years. The host passes only the team's
        // authorized, selected matches when no single calendar year applies.
        val eligible = all.asSequence().filter { game ->
            game.isFinal && !game.practice && !game.isScheduled && game.ourTeamID == team.id &&
                (game.home.id == team.id || game.away.id == team.id) &&
                (year == null || MatchDates.year(game) == year) && (mode == null || mode == game.rules.mode) &&
                (scopeIDs == null || game.id in scopeIDs)
        }.sortedWith(compareByDescending<Game> { MatchDates.effectivePlayedAt(it) }.thenBy { it.id }).toList()
            .mapNotNull { game ->
                ReportStatisticsProjection.gameParticipants(game, team.id)
                    .firstOrNull { it.player.id == player.id }?.let { game to it }
            }
        val selected = eligible.filter { selectedIDs == null || it.first.id in selectedIDs }
        fun aggregate(records: List<Pair<Game, SeasonPlayerStatistics>>): SeasonPlayerStatistics {
            val row = SeasonPlayerStatistics(current ?: player, currentRoster = current != null, games = records.size)
            records.forEach { (_, source) ->
                addBatting(row.batting, source.batting)
                addPitching(row.pitching, source.pitching)
                addFielding(row.fielding, source.fielding)
            }
            return row
        }
        val selectedGames = selected.map { it.first }
        return PlayerStatisticsSelection(
            eligibleGames = eligible.map { it.first },
            selectedGames = selectedGames,
            statistics = aggregate(selected),
            recent3 = aggregate(selected.take(3)),
            recent10 = aggregate(selected.take(10)),
            scope = ReportStatisticsProjection.scope(selectedGames),
        )
    }
}
