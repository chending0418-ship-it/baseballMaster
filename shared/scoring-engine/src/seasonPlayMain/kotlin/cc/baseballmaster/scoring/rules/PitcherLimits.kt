package cc.baseballmaster.scoring.rules

import cc.baseballmaster.scoring.strings
import kotlinx.serialization.json.*

/** Count a confirmed appearance once per inning. IP and pitch count are separate measurements. */
internal fun Game.pitcherUsage(): JsonArray {
    if (rules.mode == GameMode.coachPitch || isScheduled) return JsonArray(emptyList())
    val source = if (pitcherInningUsageCurrent || appleSourceID != null) this else {
        copy(pitcherInnings = pitcherInnings.toMutableMap()).also { it.restorePitcherInningUsage() }
    }
    val incomplete = source.pitcherInningHistoryIncomplete || incompletePrefix ||
        (appleSourceID != null && !pitcherInningUsageCurrent && pitcherInnings.isEmpty() && totalPitches > 0)
    val current = pitcher.id
    val warn = !isFinal && !practice
    return buildJsonArray {
        for (team in listOf(away, home)) for (player in team.players) {
            val id = player.id
            val active = current == id && !isFinal
            val line = pitching[id]
            val used = source.pitcherInnings[id].orEmpty().sorted()
            if (!active && line == null && used.isEmpty()) continue
            val pitches = line?.pitches ?: 0
            val notices = mutableListOf<String>()
            add(buildJsonObject {
                put("team", team.id)
                put("id", id)
                put("active", active)
                put("pitches", pitches)
                put("outsRecorded", line?.outsRecorded ?: 0)
                put("innings", JsonArray(used.map(::JsonPrimitive)))
                put("incomplete", incomplete)
                rules.pitchLimit?.let { limit ->
                    val remaining = limit - pitches
                    put("pitchLimit", limit)
                    put("pitchesRemaining", remaining.coerceAtLeast(0))
                    if (warn && remaining <= 0) notices += "PITCH_LIMIT"
                    else if (warn && active && rules.pitchWarningRemaining?.let { remaining <= it } == true)
                        notices += "PITCH_WARNING"
                }
                rules.pitcherInningsLimit?.let { limit ->
                    put("inningsLimit", limit)
                    if (!incomplete) put("inningsRemaining", (limit - used.size).coerceAtLeast(0))
                    if (warn && incomplete) notices += "INNINGS_INCOMPLETE"
                    if (warn && used.size > limit) notices += "INNINGS_EXCEEDED"
                    else if (warn && !incomplete && used.isNotEmpty() && used.size == limit) notices += "INNINGS_LIMIT"
                }
                put("notices", notices.strings())
            })
        }
    }
}
