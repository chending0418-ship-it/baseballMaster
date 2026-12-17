package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.Command
import cc.baseballmaster.core.CorrectionDraft
import cc.baseballmaster.core.Game
import cc.baseballmaster.core.GameJson
import cc.baseballmaster.core.History
import cc.baseballmaster.core.MatchEngine
import cc.baseballmaster.core.RecordedCommand
import cc.baseballmaster.core.Roster

private fun Game.opening(): Game = GameJson.decodeFromString(checkpoint ?: History.draft(this).checkpoint)

private fun List<RecordedCommand>.verifyIDs() {
    require(all { it.id.isNotBlank() } && distinctBy { it.id.lowercase() }.size == size)
}

private fun Game.replay(checkpoint: String, records: List<RecordedCommand>, count: Int): Game =
    History.stateBefore(this, CorrectionDraft(id, revision, checkpoint, records), count)

// Compare the entire baseball state, including lineup, DH, responsibility, and per-inning totals.
// History.run creates a new revision, rebuilds the journal and can normalize old display text.
// A correction deliberately preserves clock state, end time and the user's recording method.
private fun Game.matchesReplay(replayed: Game): Boolean {
    val corrected = historyRevisions.isNotEmpty()
    return replayed.copy(
        revision = revision, updatedAt = updatedAt, checkpoint = checkpoint, journal = journal,
        pitcherInningUsageCurrent = pitcherInningUsageCurrent,
        clockElapsedMs = if (corrected) clockElapsedMs else replayed.clockElapsedMs,
        clockRunningSince = if (corrected) clockRunningSince else replayed.clockRunningSince,
        clockHasStarted = if (corrected) clockHasStarted else replayed.clockHasStarted,
        endedAt = if (corrected) endedAt else replayed.endedAt,
        rules = replayed.rules.copy(recordingMethod = rules.recordingMethod),
        entries = replayed.entries.map { it.copy(text = "") },
    ) == copy(entries = entries.map { it.copy(text = "") })
}

/** Replay the full chain, including versions saved before a correction removed or edited a play. */
internal fun Game.verifyNativeHistory() {
    validate()
    (home.players + away.players).forEach(Roster::validate)
    require(cursor in 0..journal.size && correctionBoundary in 0..cursor)
    require(home.id.lowercase() != away.id.lowercase())
    require(ourTeamID == null || ourTeamID in setOf(home.id, away.id))
    if (scheduledSetupPending) return
    journal.verifyIDs()
    require(checkpoint != null || journal.isEmpty() && entries.isEmpty() && historyRevisions.isEmpty())
    val start = checkpoint ?: History.draft(this).checkpoint
    val initial = GameJson.decodeFromString<Game>(start)
    require(initial.id == id && initial.checkpoint == null && initial.journal.isEmpty() &&
        initial.cursor == 0 && initial.historyRevisions.isEmpty() && !initial.sharedOrLinked() &&
        !initial.incompletePrefix && !initial.practice)
    require(historyRevisions.size == correctionRevisions.size)
    require(historyRevisions.distinctBy { it.id.lowercase() }.size == historyRevisions.size)
    require(correctionBoundary == historyRevisions.lastOrNull()?.appliedOperationIDs.orEmpty().size)
    for ((index, audit) in historyRevisions.withIndex()) {
        require(audit.id.isNotBlank() && audit.reason.isNotBlank())
        require(GameJson.decodeFromString<Game>(audit.previousCheckpoint) == initial)
        audit.previousRecords.verifyIDs()
        replay(audit.previousCheckpoint, audit.previousRecords, audit.previousRecords.size)
        // The next audit (or final journal) begins with exactly the corrected set. Later
        // uncorrected plays are allowed after it, but cannot replace an applied operation.
        val after = historyRevisions.getOrNull(index + 1)?.previousRecords ?: journal
        val corrected = after.take(audit.appliedOperationIDs.size)
        require(corrected.map { it.id } == audit.appliedOperationIDs.toList() && corrected != audit.previousRecords)
    }
    if (cursor < journal.size) replay(start, journal, journal.size)
    require(matchesReplay(replay(start, journal, cursor)))
}

/** Room keeps the submitted command signature for idempotency. The engine fills in a missing
 * command time, and .pitch() uses a compact action name instead of a JSON command. Corrections
 * keep the original signature, so compare with the operation's first recorded form. */
internal fun Game.verifyOperationSignatures(operations: List<DeviceOperation>) {
    val original = (historyRevisions.flatMap { it.previousRecords } + journal).associateByFirstID()
    require(operations.distinctBy { it.baseRevision }.size == operations.size)
    for (op in operations) {
        require(op.baseRevision in 0 until revision)
        val command = original[op.id.lowercase()] ?: continue // Undo, correction, setup or a removed play.
        val submitted = if (op.action.startsWith("{")) GameJson.decodeFromString<Command>(op.action)
            else Command("pitch", pitch = cc.baseballmaster.core.PitchAction.valueOf(op.action))
        val timed = submitted.copy(at = submitted.at.takeIf { it != 0L } ?: command.at)
        if (timed == command) continue
        require(timed.earnedRunVersion == null || timed.earnedRunVersion == 1)
        require(command.earnedRunVersion == 1)
        if (timed.copy(earnedRunVersion = 1) == command) continue
        // A walk-off, a failed double steal or an interference election may have
        // normalized the submitted choice. Derive it again from its original context.
        val audit = historyRevisions.firstOrNull { h -> h.previousRecords.any { it.id == op.id } }
        val records = audit?.previousRecords ?: journal
        val index = records.indexOfFirst { it.id == op.id }
        require(index >= 0)
        val before = replay(requireNotNull(audit?.previousCheckpoint ?: checkpoint), records, index)
        require(MatchEngine.apply(before.copy(journal = records.take(index)), timed, op.id).journal.last().command == command)
    }
}

private fun List<RecordedCommand>.associateByFirstID(): Map<String, Command> = buildMap {
    for (record in this@associateByFirstID) putIfAbsent(record.id.lowercase(), record.command)
}

/** A higher revision alone has no standing. Both histories must already have been replayed. */
internal fun Game.extendsNativeHistory(prior: Game): Boolean {
    if (id != prior.id || revision <= prior.revision || scheduledSetupPending || prior.scheduledSetupPending ||
        cursor != journal.size || prior.cursor != prior.journal.size || opening() != prior.opening() ||
        historyRevisions.size < prior.historyRevisions.size || prior.postgameSharingChoice != postgameSharingChoice)
        return false
    if (prior.historyRevisions.indices.any { index ->
            val old = prior.historyRevisions[index]
            val next = historyRevisions[index]
            // Checkpoints were decoded and compared above, independent of serialized field order.
            old != next.copy(previousCheckpoint = old.previousCheckpoint, summary = old.summary)
        }) return false
    val correction = historyRevisions.getOrNull(prior.historyRevisions.size)
    val descendant = correction?.previousRecords ?: journal
    return (correction != null || descendant.size > prior.cursor) &&
        descendant.take(prior.cursor) == prior.journal
}
