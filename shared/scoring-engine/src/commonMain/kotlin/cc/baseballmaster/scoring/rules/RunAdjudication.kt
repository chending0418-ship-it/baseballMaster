package cc.baseballmaster.scoring.rules

/** The recorded paths stay intact even when some touches of home do not count. */
internal data class RunAdjudication(
    val scorers: List<String>,
    val decisions: List<Decision>,
    val outcome: Outcome?,
    val walkOffBases: Int?,
) {
    companion object {
        private val appeals = setOf("appealEarly", "appealMiss", "appealForce")
        private val cancelsAll = setOf("force", "beforeFirst", "appealForce")
        private val hits = listOf(Outcome.single, Outcome.double, Outcome.triple, Outcome.homeRun)

        // A tag cannot turn a catch or a batter retired before first into a time play.
        // A hit followed by an out trying for an extra base is a different case.
        fun noTimePlay(g: Game, c: Command, ds: List<Decision>): Boolean =
            (g.outs == 2 && c.outcome in setOf(Outcome.groundOut, Outcome.flyOut, Outcome.lineOut, Outcome.foulFlyOut) &&
                ds.any { it.origin == 0 && it.destination == -1 }) ||
                (c.playRuling?.appealOrigin == 0 && c.playRuling.appealBase == 1)

        fun resolve(g: Game, c: Command, ds: List<Decision>): RunAdjudication? {
            val ruling = c.playRuling
            val third = ruling?.thirdOut
            val explicit = third != null || ruling?.appealOrigin != null || ruling?.appealBase != null ||
                ruling?.walkOffBases != null
            val endsHalf = g.outs + ds.count { it.destination == -1 } == 3
            val individual = endsHalf && ds.any { it.destination == 4 && it.scoredBeforeThirdOut != null }
            val play = c.outcome
            val win = g.awayRuns - g.homeRuns + 1
            val walkOffPossible = c.kind == "play" && play?.isHit == true &&
                g.rules.mode == GameMode.standard && !g.isTop && g.homeRuns <= g.awayRuns &&
                g.rules.regulationInnings?.let { g.inning >= it } == true && g.dismissedWalkOffHalf != g.halfKey &&
                win <= g.remainingRuns && ruling?.battingCall != "interferenceAward"
            if (!explicit && !individual && !(walkOffPossible && c.earnedRunVersion == 1)) return null
            require(g.rules.mode == GameMode.standard && ruling?.battingCall != "interferenceAward") {
                "该局面不适用第三出局或再见安打判定"
            }
            if (third != null) {
                require(endsHalf) { "本球没有第三出局" }
                when (third) {
                    "force" -> require(c.followUps.isEmpty() && ds.any { out ->
                        out.origin > 0 && out.destination == -1 &&
                            (0 until out.origin).all { n -> ds.any { it.origin == n } }
                    }) { "请核对被封杀的跑者" }
                    "beforeFirst" -> require(ds.any { it.origin == 0 && it.destination == -1 } &&
                        c.followUps.isEmpty() && play?.isHit != true) { "请核对击跑员是否已到一垒" }
                    "tag" -> Unit
                    in appeals -> validateAppeal(ruling, ds)
                    else -> error("无法识别第三出局原因")
                }
            }
            if (third !in appeals) require(ruling?.appealOrigin == null && ruling?.appealBase == null) {
                "请先清除无效的申诉资料"
            }
            // A successful appeal replaces the effective third out. It never adds an out.
            val runners = ds.filter { it.destination == 4 && it.origin > (ruling?.appealOrigin ?: -1) }
            val cancel = when {
                noTimePlay(g, c, ds) -> true
                third != null -> third in cancelsAll
                !endsHalf -> false
                else -> c.runnerKind == "forceOut" ||
                    g.outs == 2 && ds.any { it.origin == 0 && it.destination == -1 } && c.followUps.isEmpty() ||
                    c.observation?.fielding == null && play in setOf(
                        Outcome.groundOut, Outcome.fieldersChoice, Outcome.doublePlay, Outcome.triplePlay, Outcome.pendingOut,
                    )
            }
            val needsTiming = !cancel && endsHalf && runners.isNotEmpty()
            require(!needsTiming || c.timingRunCounts != null || runners.all { it.scoredBeforeThirdOut != null }) {
                "请确认各跑者触本垒与第三出局的先后"
            }
            var valid = when {
                cancel || (needsTiming && c.timingRunCounts == false) -> emptyList()
                needsTiming -> runners.filter { it.scoredBeforeThirdOut != false }
                else -> runners
            }
            var credit = play
            var walkOffBases: Int? = null
            if (walkOffPossible && valid.size >= win) {
                // Scorecard order can differ across entry screens. The lead runner scores first.
                valid = valid.sortedByDescending { it.origin }
                val value = hits.indexOf(play) + 1
                if (play == Outcome.homeRun && (ruling?.walkOffBases ?: 4) == 4) {
                    require(valid.size == ds.size) { "越墙本垒打请核对所有跑者合法踏垒" }
                    walkOffBases = 4
                } else {
                    require(ruling?.walkOffBases == null || ruling.walkOffBases in 1..3) { "请核对再见安打垒数" }
                    val actual = (c.decisions ?: ds).firstOrNull { it.origin == 0 }?.arrivedAt ?: value
                    walkOffBases = minOf(value, 4 - valid[win - 1].origin, maxOf(1, actual))
                    credit = hits[walkOffBases - 1]
                    valid = valid.take(win)
                }
            } else {
                require(ruling?.walkOffBases == null) { "请核对本场再见安打的适用局次和有效得分" }
                if (!explicit && !individual) return null
            }
            val scorers = valid.map { it.playerID }
            val effective = scorers.take(g.remainingRuns)
            return RunAdjudication(
                scorers,
                ds.map { if (it.destination == 4) it.copy(scoredBeforeThirdOut = it.playerID in effective) else it },
                credit,
                walkOffBases,
            )
        }

        private fun validateAppeal(ruling: PlayRuling, decisions: List<Decision>) {
            val origin = requireNotNull(ruling.appealOrigin) { "请选择申诉跑者" }
            val base = requireNotNull(ruling.appealBase) { "请选择申诉垒位" }
            val runner = requireNotNull(decisions.singleOrNull { it.origin == origin }) { "没有该申诉跑者" }
            require(base in 1..4 && (runner.destination == -1 || base <= runner.arrivedAt)) {
                "申诉垒位与该跑者实际经过不符"
            }
            when (ruling.thirdOut) {
                "appealEarly" -> require(base == origin) { "提前离垒须选择原垒" }
                "appealMiss" -> require(base > origin) { "漏踩垒应在原垒之后" }
                "appealForce" -> require(base == origin + 1 &&
                    (0 until origin).all { n -> decisions.any { it.origin == n } }) { "该垒位并非强迫进垒目标" }
            }
        }
    }
}
