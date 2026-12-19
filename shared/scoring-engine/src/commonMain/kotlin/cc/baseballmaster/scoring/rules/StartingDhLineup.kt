package cc.baseballmaster.scoring.rules

/** A pregame draft only. The existing lineup command persists these exact identities. */
internal class StartingDhLineup private constructor(
    private val rules: Rules,
    private val available: Set<String>,
    val order: List<String>,
    val positions: Map<Int, String>,
    val dh: String,
) {
    val pitcher: String get() = positions.getValue(1)

    init {
        require(positions[1] in available) { "先发投手不在本场名单，请重新选择" }
        require(dh in available) { "指定打击不在本场名单，请重新选择 DH" }
        require((order + positions.values).all { it in available }) { "部分先发不在本场名单，请重新选择" }
        Participation.validate(rules, order, positions, dh)
    }

    fun choosePitcher(id: String): StartingDhLineup {
        // An existing starter hands both their position and their batting slot to the old pitcher.
        val nextPositions = positions.mapValues { (position, player) ->
            when {
                position == 1 -> id
                player == id -> pitcher
                else -> player
            }
        }
        return StartingDhLineup(rules, available, order.map { if (it == id) pitcher else it },
            nextPositions, if (id == dh) pitcher else dh)
    }

    fun chooseDh(id: String): StartingDhLineup {
        if (id == pitcher) return choosePitcher(dh)
        // Two existing batters exchange defensive duties, keeping both batting slots.
        val nextOrder = if (id in order) order else order.map { if (it == dh) id else it }
        return StartingDhLineup(rules, available, nextOrder, positions.mapValues { if (it.value == id) dh else it.value }, id)
    }

    fun moveDhTo(slot: Int): StartingDhLineup {
        require(slot in 1..9) { "DH 棒次应在第 1 至第 9 棒之间" }
        val moved = order.toMutableList().apply { remove(dh); add(slot - 1, dh) }
        return StartingDhLineup(rules, available, moved, positions, dh)
    }

    companion object {
        fun rosterIssue(homeCount: Int?, awayCount: Int?): String? {
            val short = buildList {
                if (homeCount != null && homeCount < 10) add("主队 $homeCount 人")
                if (awayCount != null && awayCount < 10) add("客队 $awayCount 人")
            }
            return if (short.isEmpty()) null else "${short.joinToString("、")}。启用 DH 每队至少需要 10 人，请补齐名单或调整规则。"
        }

        /** Reuse by stable player identity, including when home and away changed. */
        fun from(game: Game, home: Boolean, source: Game = game): StartingDhLineup {
            require(game.isPregame && game.rules.dhEnabled && !game.rules.twoWayEnabled) { "仅普通 DH 赛前阵容可互换" }
            val team = if (home) game.home else game.away
            val sourceHome = team.id == source.home.id
            require(sourceHome || team.id == source.away.id) { "球队与来源阵容不符" }
            val dh = if (sourceHome) source.homeDesignatedHitterID else source.awayDesignatedHitterID
            val positions = if (sourceHome) source.homePositions else source.awayPositions
            val order = if (sourceHome) source.homeOrder else source.awayOrder
            require(dh != null && positions != null && order != null && dh !in positions.values) {
                "需要独立的先发投手和 DH，请在本场分别选择"
            }
            val pitcher = if (sourceHome) source.homePitcherID else source.awayPitcherID
            require(pitcher != null && pitcher == positions[1]) { "先发投手与守位不一致，请重新选择" }
            return StartingDhLineup(game.rules, team.players.filterNot { it.archived }.map { it.id }.toSet(), order, positions, dh)
        }
    }
}
