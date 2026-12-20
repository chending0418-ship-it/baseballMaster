@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package cc.baseballmaster.scoring.rules

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.Serializable

/**
 * Additional scorer inputs for one operation. Positions are resolved against the
 * defense at the start of that play. No player names or projected totals travel here.
 * Keep absent keys absent even in full backups (encodeDefaults = true).
 */
@Serializable
internal data class PlayRuling(
    @EncodeDefault(NEVER) val pitchCase: String? = null,
    @EncodeDefault(NEVER) val pitchRoute: List<Int>? = null,
    @EncodeDefault(NEVER) val pitchOrigin: Int? = null,
    @EncodeDefault(NEVER) val pitchErrorPosition: Int? = null,
    @EncodeDefault(NEVER) val pitchAdvances: List<Int>? = null,
    @EncodeDefault(NEVER) val battingCall: String? = null,
    @EncodeDefault(NEVER) val battingRoute: List<Int>? = null,
    @EncodeDefault(NEVER) val battingError: Int? = null,
    @EncodeDefault(NEVER) val battingAtThrow: List<Int>? = null,
    @EncodeDefault(NEVER) val thirdOut: String? = null,
    @EncodeDefault(NEVER) val appealOrigin: Int? = null,
    @EncodeDefault(NEVER) val appealBase: Int? = null,
    @EncodeDefault(NEVER) val walkOffBases: Int? = null,
) {
    init {
        require(pitchCase == null || pitchCase in pitchCases) { "不支持的投球或跑垒判定" }
        require(battingCall == null || battingCall in battingCalls) { "不支持的击球判定" }
        require(thirdOut == null || thirdOut in thirdOutCalls) { "不支持的第三出局判定" }
        for (route in listOfNotNull(pitchRoute, battingRoute))
            require(route.size <= 50 && route.all { it in 1..9 }) { "守备路线无效" }
        require(listOfNotNull(pitchErrorPosition, battingError).all { it in 1..9 }) { "失误守位无效" }
        require(listOfNotNull(appealOrigin, pitchOrigin).all { it in 0..3 } &&
            listOfNotNull(appealBase, walkOffBases).all { it in 1..4 }) { "垒位无效" }
        battingAtThrow?.let { require(it.size == 4 && it.all { base -> base in -1..4 }) { "出手时垒位无效" } }
        pitchAdvances?.let {
            require(it.size <= 8 && it.size % 2 == 0 &&
                it.chunked(2).all { (from, to) -> from in 0..3 && to in 1..4 }) { "额外进垒资料无效" }
        }
    }

    companion object {
        private val pitchCases = setOf("fourthBallWP", "fourthBallPB", "thirdStrikeWP", "thirdStrikePB", "thirdStrikeOut",
            "thirdStrikeThrowError", "thirdStrikeCatchError", "thirdStrikeAutomatic", "looseBallOut",
            "defensiveIndifference", "rundownBack", "rundownForward", "rundownEscape", "rundownError")
        private val battingCalls = setOf("doublePlayWide", "doublePlayDrop", "groundDoublePlay", "sacrificeError",
            "awardAtPitch", "awardAtThrow", "awardAllAdvanced", "interferencePlay", "interferenceAward")
        private val thirdOutCalls = setOf("force", "beforeFirst", "tag", "appealForce", "appealMiss", "appealEarly")
    }
}

/** A cancellation retains both inputs for undo and audit. Only the replaced
 * operation's event disappears. Cancelling a cancellation restores its input. */
internal fun List<RecordedCommand>.visibleOperationIDs(): Set<String> {
    val visible = mutableSetOf<String>()
    var i = lastIndex
    while (i >= 0) {
        val operation = this[i--]
        visible += operation.id
        if (operation.command.kind == "adjudication" && operation.command.adjudication?.previousPlay == "cancel") {
            require(i >= 0) { "判罚缺少被取消的记录" }
            i--
        }
    }
    return visible
}

/** Validate stored copies after decoding, never while an operation is still being assembled. */
internal fun Game.validateRulingCopies() {
    if (journal.none { it.command.playRuling != null } && entries.none { it.playRuling != null }) return
    val records = journal.take(cursor)
    val visible = records.visibleOperationIDs()
    val active = records.filter { it.command.playRuling != null && it.id in visible }
    val events = entries.filter { it.playRuling != null }
    val byID = active.associate { it.id to it.command.playRuling }
    require(active.size == byID.size && events.size == byID.size &&
        events.associate { it.id to it.playRuling } == byID) { "记分事件和逐球判定不一致" }
}
