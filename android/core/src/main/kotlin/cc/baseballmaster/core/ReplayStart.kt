package cc.baseballmaster.core

import java.lang.ref.SoftReference

/**
 * Editing, undo and review repeatedly parse the same opening lineup. Remember
 * at most one small opening position. Key by the complete JSON, never by match
 * ID or revision: edits to the bench can keep both unchanged. There is no
 * memoized replay result. Every operation still runs against a private copy.
 */
internal object ReplayStart {
    private const val MAX_CHARS = 128 * 1024
    private class Opening(val json: String, val position: Game)
    @Volatile private var recent = SoftReference<Opening>(null)

    fun read(json: String): Game {
        if (json.length > MAX_CHARS) return GameJson.decodeFromString<Game>(json)
        recent.get()?.let { if (it.json == json) return it.position.privateCopy() }
        val g = GameJson.decodeFromString<Game>(json)
        // Legacy prefixes can contain arbitrary nested records and private
        // collaboration snapshots. Use the independent decoder in that case.
        if (g.entries.isNotEmpty() || g.journal.isNotEmpty() || g.historyRevisions.isNotEmpty() ||
            g.checkpoint != null || g.sharedRosterOrigin != null || g.postgameSharingChoice != null ||
            g.appleSourceID != null || g.scheduledSetupPending) return g
        recent = SoftReference(Opening(json, g))
        return g.privateCopy()
    }

    private fun Game.privateCopy(): Game = copy().also { copy ->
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
        copy.entries = emptyList()
        copy.journal = emptyList()
        copy.historyRevisions = emptyList()
    }
}
