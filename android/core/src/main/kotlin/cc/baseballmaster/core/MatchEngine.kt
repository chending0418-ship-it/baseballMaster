package cc.baseballmaster.core

import cc.baseballmaster.scoring.live.MatchEngine as Shared
import java.util.UUID

/**
 * Android's existing API and serialized Game types stay stable. The common KMP
 * reducer owns every decision, including previews, undo, redo and corrections.
 * Platform identity and wall time are assigned once at the command boundary.
 */
object MatchEngine {
    internal fun checkpoint(game: Game) = Shared.checkpoint(game)
    internal fun checkpointState(game: Game) = Shared.checkpointState(game)

    fun changeRecordingMethod(input: Game, method: String, at: Long = System.currentTimeMillis()) =
        Shared.changeRecordingMethod(input, method, at)

    fun apply(
        input: Game,
        command: Command,
        id: String = UUID.randomUUID().toString(),
        preserveVersion: Boolean = false,
    ) = Shared.apply(input, command, id, preserveVersion)

    fun stateBefore(input: Game, index: Int) = Shared.stateBefore(input, index)

    fun undo(input: Game) = Shared.undo(input)

    fun redo(input: Game) = Shared.redo(input)

    fun correct(
        input: Game,
        index: Int,
        replacement: Command?,
        reason: String,
        acceptContext: Boolean = false,
    ) = Shared.correct(input, index, replacement, reason, acceptContext)

    fun amendObservation(input: Game, index: Int, observation: Observation?, reason: String) =
        Shared.amendObservation(input, index, observation, reason)

    fun needsTiming(game: Game, command: Command) = Shared.needsTiming(game, command)

    fun suggested(game: Game, outcome: Outcome) = Shared.suggested(game, outcome)

    fun suggested(record: RecordedCommand, outcome: Outcome) = Shared.suggested(record, outcome)

    fun forced(game: Game) = Shared.forced(game)

    fun suggestedRunner(game: Game, kind: String) = Shared.suggestedRunner(game, kind)

    fun upgradeLegacy(input: Game) = Shared.upgradeLegacy(input)
}
