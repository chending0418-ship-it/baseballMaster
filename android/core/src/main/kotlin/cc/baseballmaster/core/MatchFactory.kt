package cc.baseballmaster.core

object MatchFactory {
    fun schedule(id: String, home: Team, away: Team, rules: Rules, at: Long, ourTeamID: String? = null, scheduleVenue: String? = null): Game =
        Game(id, home.copy(backupLinks = emptyMap()), away.copy(backupLinks = emptyMap()), rules,
            scheduledAt = at, scheduleVenue = scheduleVenue?.let(::normalizeScheduleVenue)?.ifEmpty { null }, isScheduled = true,
            scheduledSetupPending = true, ourTeamID = ourTeamID, createdAt = System.currentTimeMillis())
            .also { it.validate() }

    /** Initial suggestions only. Pregame confirmation saves the selected order and positions. */
    fun create(
        id: String,
        home: Team,
        away: Team,
        rules: Rules,
        ourTeamID: String? = null,
        scheduledAt: Long? = null,
        practice: Boolean = false,
        scheduleVenue: String? = null,
    ): Game {
        val separateDh = rules.dhEnabled && !rules.twoWayEnabled
        fun starters(team: Team): List<String> {
            val players = if (separateDh) team.players.filterNot { it.archived } else team.players
            return players.take(if (separateDh) 10 else rules.fielders).map { it.id }
        }
        val homeIDs = starters(home)
        val awayIDs = starters(away)
        if (separateDh) StartingDhLineup.rosterIssue(homeIDs.size, awayIDs.size)?.let { throw IllegalArgumentException(it) }
        require(homeIDs.size >= rules.fielders && awayIDs.size >= rules.fielders) {
            "双方至少需要 ${rules.fielders} 名球员"
        }
        fun positions(ids: List<String>) = ids.take(rules.fielders).mapIndexed { i, id -> i + 1 to id }.toMap()
        fun order(ids: List<String>) = if (separateDh) listOf(ids.last()) + ids.subList(1, 9) else ids
        fun dh(ids: List<String>): String? = when {
            separateDh -> ids.last()
            rules.twoWayEnabled -> ids.first()
            else -> null
        }
        return Game(
                id,
                home.copy(backupLinks = emptyMap()),
                away.copy(backupLinks = emptyMap()),
                rules,
                homeOrder = order(homeIDs),
                awayOrder = order(awayIDs),
                homePositions = positions(homeIDs),
                awayPositions = positions(awayIDs),
                homePitcherID = homeIDs.first(),
                awayPitcherID = awayIDs.first(),
                homeDesignatedHitterID = dh(homeIDs),
                awayDesignatedHitterID = dh(awayIDs),
                homeRunsByInning = List(rules.innings) { 0 },
                awayRunsByInning = List(rules.innings) { 0 },
                ourTeamID = ourTeamID,
                scheduledAt = scheduledAt,
                scheduleVenue = scheduleVenue?.let(::normalizeScheduleVenue)?.ifEmpty { null },
                isScheduled = scheduledAt != null,
                practice = practice,
                createdAt = System.currentTimeMillis(),
            )
            .also { it.validate() }
    }
}
