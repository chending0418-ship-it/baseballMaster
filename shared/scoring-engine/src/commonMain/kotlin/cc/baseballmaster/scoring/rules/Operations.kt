package cc.baseballmaster.scoring.rules

/** The bridge supplies recorded times and IDs. Pure callers can also replay legacy
 * untimed commands against a deterministic logical clock scoped to this game. */
internal fun Game.nextTick(after: Long = updatedAt): Long {
    val latest = maxOf(updatedAt, after)
    require(latest in 0 until Long.MAX_VALUE)
    return latest + 1
}

internal fun Game.nextOperationID(kind: String, draft: List<RecordedCommand> = emptyList()): String {
    val used = journal.mapTo(mutableSetOf()) { it.id }
    entries.mapTo(used) { it.id }
    draft.mapTo(used) { it.id }
    historyRevisions.mapTo(used) { it.id }
    val base = "$kind-$revision-$cursor"
    if (base !in used) return base
    return generateSequence(1) { it + 1 }.map { "$base-$it" }.first { it !in used }
}

// Only the Android host has access to its schedule snapshots and calendar.
// A stand-alone replay must fail closed for these platform-only operations.
@Suppress("UNUSED_PARAMETER")
internal fun replaySchedule(game: Game, command: Command, id: String): Game =
    error("赛程快照由平台处理")

@Suppress("UNUSED_PARAMETER")
internal fun applyCalendar(game: Game, command: Command): Pair<String, String> =
    error("日期与赛程由平台处理")
