package cc.baseballmaster.core

import java.lang.ref.SoftReference

/**
 * Room remains authoritative. Only a byte-for-byte match with the most recent
 * ordinary local write can avoid parsing the same JSON again. This never
 * substitutes for the DAO read, the revision check, authorization, validation
 * or replay. Eviction or a process restart returns to the regular decoder.
 */
class LocalGameRows {
    private class Row(val json: String, val snapshot: Game)
    @Volatile private var recent = SoftReference<Row>(null)

    fun encode(game: Game): String {
        if (game.appleSourceID != null || game.sharedRosterOrigin != null || game.postgameSharingChoice != null ||
            game.publishedScheduleTeamID != null || game.scheduledSetupPending || game.historyRevisions.isNotEmpty() ||
            game.journal.any { it.command.scheduleSnapshot != null } || game.journal.size > 512 || game.entries.size > 512)
            return GameJson.encodeToString(game)
        // Serialize the isolated copy itself. The caller can mutate its object
        // immediately after a successful write without changing future reads.
        val snapshot = game.privateCopy()
        val json = GameJson.encodeToString(snapshot)
        if (json.length <= 1024 * 1024) recent = SoftReference(Row(json, snapshot))
        return json
    }

    fun read(json: String): Game {
        recent.get()?.let { if (it.json == json) return it.snapshot.privateCopy() }
        return GameJson.decodeFromString<Game>(json)
    }
}

// Lists and maps from deserialization may have mutable backing collections.
// Copy nested containers as well as players and mutable statistical lines.
internal fun Game.privateCopy(): Game = copy().also { copy ->
    fun Team.snapshot() = copy(
        players = players.map { it.copy(jerseyNumbers = it.jerseyNumbers.toList()) },
        backupLinks = backupLinks.toMap(),
    )
    copy.home = home.snapshot()
    copy.away = away.snapshot()
    copy.batting = batting.mapValuesTo(linkedMapOf()) { it.value.copy() }
    copy.pitching = pitching.mapValuesTo(linkedMapOf()) { it.value.copy() }
    copy.fielding = fielding.mapValuesTo(linkedMapOf()) { it.value.copy() }
    copy.runnerPitcherIDs = runnerPitcherIDs.toMutableMap()
    copy.bases = bases.toList()
    copy.homeOrder = homeOrder?.toList()
    copy.awayOrder = awayOrder?.toList()
    copy.homePositions = homePositions?.toMap()
    copy.awayPositions = awayPositions?.toMap()
    copy.exitedPlayers = exitedPlayers.toSet()
    copy.homeRunsByInning = homeRunsByInning.toList()
    copy.awayRunsByInning = awayRunsByInning.toList()
    copy.unearnedRunnerIDs = unearnedRunnerIDs.toSet()
    copy.automaticRunnerIDs = automaticRunnerIDs.toSet()
    copy.dateRevisions = dateRevisions.toList()
    copy.correctionRevisions = correctionRevisions.toList()
    copy.pitcherInnings = pitcherInnings.mapValuesTo(linkedMapOf()) { it.value.toSet() }
    copy.tiebreakRunnerBases = tiebreakRunnerBases.toList()
    copy.tiebreakPlacementKeys = tiebreakPlacementKeys.toSet()
    copy.entries = entries.map { it.privateCopy() }
    copy.journal = journal.map { it.privateCopy() }
    check(historyRevisions.isEmpty() && sharedRosterOrigin == null && postgameSharingChoice == null)
    copy.historyRevisions = emptyList()
}

private fun Situation.privateCopy() = copy(bases = bases.toList())
private fun Fielding.privateCopy() = copy(route = route.toList(), assists = assists.toList(), putouts = putouts.toList())
private fun Observation.privateCopy() = copy(fielding = fielding?.privateCopy())
private fun Decision.privateCopy() = copy(route = route.toList(), fielding = fielding?.privateCopy())
private fun PlayAction.privateCopy() = copy(legs = legs.toList(), route = route.toList())
private fun PlayRuling.privateCopy() = copy(
    pitchRoute = pitchRoute?.toList(), pitchAdvances = pitchAdvances?.toList(),
    battingRoute = battingRoute?.toList(), battingAtThrow = battingAtThrow?.toList(),
)
private fun PitchEntry.privateCopy() = copy(
    decisions = decisions.map { it.privateCopy() }, observation = observation?.privateCopy(),
    participants = participants.toList(), before = before?.privateCopy(), after = after?.privateCopy(),
    runnerOwnersBefore = runnerOwnersBefore.toMap(), unearnedBefore = unearnedBefore.toSet(),
    automaticBefore = automaticBefore.toSet(), followUps = followUps.map { it.privateCopy() },
    playRuling = playRuling?.privateCopy(),
)
private fun Command.privateCopy() = copy(
    decisions = decisions?.map { it.privateCopy() }, fielding = fielding?.privateCopy(),
    observation = observation?.privateCopy(), order = order?.toList(), positions = positions?.toMap(),
    situation = situation?.privateCopy(), runnerBases = runnerBases.toList(),
    participantSnapshots = participantSnapshots?.toList(),
    playerUpdates = playerUpdates?.map { it.copy(jerseyNumbers = it.jerseyNumbers.toList()) },
    benchAdditions = benchAdditions.map { it.copy(jerseyNumbers = it.jerseyNumbers.toList()) },
    lineupReplacements = lineupReplacements?.toMap(), followUps = followUps.map { it.privateCopy() },
    playRuling = playRuling?.privateCopy(),
)
private fun RecordedCommand.privateCopy() = copy(
    command = command.privateCopy(), bases = bases.toList(),
    context = context?.let { it.copy(homeOrder = it.homeOrder.toList(), awayOrder = it.awayOrder.toList(),
        homePositions = it.homePositions.toMap(), awayPositions = it.awayPositions.toMap()) },
    additionalErrors = additionalErrors.toList(),
    statisticsRuling = statisticsRuling?.let { it.copy(earnedRuns = it.earnedRuns.toMap(),
        unearnedRunnerIDs = it.unearnedRunnerIDs.toSet()) },
)
