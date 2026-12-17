package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*

/** A profile's preferred position can be unspecified in Android. Starting positions, the DH,
 * lineup and pitcher identities are compared separately as part of the full checkpoint. */
private fun opening(checkpoint: String): Game {
    val game = GameJson.decodeFromString<Game>(checkpoint)
    fun roster(team: Team) = team.copy(players = team.players.map { it.copy(position = 0, chineseName = it.chineseName ?: it.name) }, backupLinks = emptyMap())
    return game.copy(home = roster(game.home), away = roster(game.away))
}

private fun Game.checkedChain(): Boolean {
    if (cursor != journal.size || incompletePrefix || historyRevisions.size != correctionRevisions.size ||
        historyRevisions.distinctBy { it.id }.size != historyRevisions.size) return false
    val initial = opening(checkpoint ?: return false)
    var after = journal
    for (revision in historyRevisions.asReversed()) {
        if (revision.reason.isBlank() || opening(revision.previousCheckpoint) != initial ||
            revision.appliedOperationIDs.toList() != after.take(revision.appliedOperationIDs.size).map { it.id }) return false
        after = revision.previousRecords
    }
    return true
}

// Swift records the full default path even when Android stored an implicit suggestion.
// Keep runner identity, order, timing, credits and every other operation field exact.
internal fun RecordedCommand.withExplicitPath(): RecordedCommand {
    val outcome = command.outcome ?: return this
    if (command.kind != "play" || command.decisions != null) return this
    return copy(command = command.copy(decisions = MatchEngine.suggested(this, outcome)))
}

private fun List<RecordedCommand>.sameOperations(other: List<RecordedCommand>) =
    size == other.size && indices.all { i ->
        this[i] == other[i] || this[i].withExplicitPath() == other[i].withExplicitPath()
    }

private fun Game.isAncestorOf(other: Game): Boolean {
    val edits = historyRevisions.size
    if (edits > other.historyRevisions.size) return false
    for ((left, right) in historyRevisions.zip(other.historyRevisions)) {
        if (left.id != right.id || left.reason != right.reason || left.at != right.at ||
            !left.previousRecords.sameOperations(right.previousRecords) || left.appliedOperationIDs != right.appliedOperationIDs) return false
    }
    // Compare the actual operation bodies before the FIRST new edit, including defensive credit.
    val priorToEdit = other.historyRevisions.getOrNull(edits)?.previousRecords ?: other.journal
    return priorToEdit.size >= journal.size && priorToEdit.take(journal.size).sameOperations(journal)
}

internal fun compareHistory(local: Game, incoming: Game): MergeStatus {
    if (local == incoming) return MergeStatus.DUPLICATE
    return runCatching {
        require(local.id == incoming.id && local.ourTeamID == incoming.ourTeamID &&
            local.createdAt == incoming.createdAt && local.startedAt == incoming.startedAt &&
            local.playedAt == incoming.playedAt && local.scheduledAt == incoming.scheduledAt &&
            local.playedTimeZoneID == incoming.playedTimeZoneID && local.dateRevisions == incoming.dateRevisions &&
            local.rules == incoming.rules && local.scheduleVenue == incoming.scheduleVenue &&
            !local.isScheduled && !incoming.isScheduled && local.checkedChain() && incoming.checkedChain() &&
            opening(requireNotNull(local.checkpoint)) == opening(requireNotNull(incoming.checkpoint)))
        val before = local.isAncestorOf(incoming)
        val after = incoming.isAncestorOf(local)
        when {
            before && after -> {
                require(local.situation() == incoming.situation() && local.batting == incoming.batting &&
                    local.pitching == incoming.pitching && local.fielding == incoming.fielding &&
                    local.runnerPitcherIDs == incoming.runnerPitcherIDs && local.homeOrder == incoming.homeOrder &&
                    local.awayOrder == incoming.awayOrder && local.homePositions == incoming.homePositions &&
                    local.awayPositions == incoming.awayPositions && local.homeErrors == incoming.homeErrors &&
                    local.awayErrors == incoming.awayErrors && local.isFinal == incoming.isFinal)
                MergeStatus.DUPLICATE
            }
            after -> MergeStatus.DUPLICATE
            before && incoming.revision > local.revision -> MergeStatus.CONTINUATION
            else -> MergeStatus.CONFLICT
        }
    }.getOrDefault(MergeStatus.CONFLICT)
}
