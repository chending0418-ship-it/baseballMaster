package cc.baseballmaster.scoring.rules

import kotlinx.serialization.Serializable

/** null Game choice means undecided; a choice with no team means explicitly local.
 * A team is only a post-game suggestion, never permission or an upload command.
 */
@Serializable
internal data class PostgameSharingChoice(val teamID: String? = null, val teamName: String? = null) {
    init {
        if(teamID==null) require(teamName==null) else {appleUUID(teamID);require(!teamName.isNullOrBlank())}
    }
}

/** Roster provenance only: this does not grant authority or mean a match was uploaded. */
@Serializable
internal data class SharedRosterOrigin(
    val teamID: String,
    val memberID: String,
    val rosterRevision: Long,
    val rosterIDsBySourceID: Map<String, String>,
) {
    fun validate(game: Game) {
        appleUUID(teamID); appleUUID(memberID)
        require(rosterRevision > 0 && game.ourTeamID == teamID && !game.practice && game.appleSourceID == null)
        val own = listOf(game.home, game.away).single { it.id == teamID }
        require(own.source == "sharedSnapshot" && !own.isOpponent)
        require(own.players.map { it.id }.containsAll(rosterIDsBySourceID.keys))
        require(rosterIDsBySourceID.values.distinct().size == rosterIDsBySourceID.size)
        rosterIDsBySourceID.forEach { (source, roster) -> appleUUID(source); appleUUID(roster) }
    }
}

private fun appleUUID(value: String) {
    require(Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}").matches(value)) { "编号格式无效" }
}

internal object Roster {
    fun validate(player: Player) {
        require(player.name.isNotBlank() || player.englishName.isNotBlank()) { "请填写中文或英文姓名" }
        require(
            player.jerseyNumbers.isNotEmpty() &&
                player.jerseyNumbers.distinct().size == player.jerseyNumbers.size &&
                player.jerseyNumbers.all {
                    it == "00" ||
                        it.toIntOrNull()?.let { n -> n in 0..99 && n.toString() == it } == true
                }
        ) {
            "背号为 0–99 或 00，多个背号不能重复"
        }
        require(player.number == player.jerseyNumbers.first())
    }
}

internal fun normalizeScheduleVenue(venue: String): String {
    val text = venue.trim()
    require(text.length <= 120 && text.none { it.isISOControl() }) { "场地请使用单行文字，最多 120 个字符。" }
    return text
}
