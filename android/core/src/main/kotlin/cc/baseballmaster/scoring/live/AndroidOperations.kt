package cc.baseballmaster.scoring.live

import cc.baseballmaster.core.Command
import cc.baseballmaster.core.Game
import java.time.ZoneId
import java.util.UUID

/** Android supplies real timestamps and UUIDs, including for existing local drafts. */
internal fun Game.nextTick(): Long = System.currentTimeMillis()
internal fun Game.nextOperationID(kind: String): String = UUID.randomUUID().toString()

internal fun replaySchedule(game: Game, command: Command, id: String): Game =
    requireNotNull(command.scheduleSnapshot).replay(game, command, id)

// Date checking uses Android's zone database. The shared session records the
// returned label and notation in the same journal as the scoring commands.
internal fun applyCalendar(game: Game, command: Command): Pair<String, String> = when (command.kind) {
    "date" -> {
        val date = command.dateMillis ?: error("请填写比赛时间")
        require(date > 0 && date <= System.currentTimeMillis() && command.text.isNotBlank()) {
            "请填写已发生的比赛时间和更正原因"
        }
        ZoneId.of(command.timeZoneID)
        game.dateRevisions += "${game.playedAt} → $date ${command.timeZoneID} ${command.text}"
        game.playedAt = date
        game.playedTimeZoneID = command.timeZoneID
        "比赛时间更正 · ${command.text}" to "DATE"
    }
    "schedule" -> {
        require(!game.openingPitchRecorded)
        val date = command.dateMillis ?: error("请填写预告时间")
        require(date > 0)
        ZoneId.of(command.timeZoneID)
        game.scheduledAt = date
        game.playedTimeZoneID = command.timeZoneID
        game.isScheduled = true
        "安排比赛" to "SCHEDULE"
    }
    else -> error("无法识别日期操作")
}
