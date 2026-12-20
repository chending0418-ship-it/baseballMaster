package cc.baseballmaster.scoring.rules

private val throwAwards = setOf("awardAtPitch", "awardAtThrow", "awardAllAdvanced")
private val incompleteDoublePlay = setOf("doublePlayDrop", "doublePlayWide")

/** The accepted result controls the batter's liability, not the initial interference signal. */
internal val Command.awardsFirstForInterference: Boolean
    get() = when (kind) {
        "play" -> playRuling?.battingCall == "interferenceAward"
        "violation" -> runnerKind == "catcherInterference"
        "adjudication" -> runnerKind == "catcherInterference" && adjudication?.plateAppearance == "batterFirst" &&
            adjudication.battingCredit !in setOf("single", "double", "triple", "homeRun")
        else -> false
    }

internal val PlayRuling.isThrowAward get() = battingCall in throwAwards
internal val PlayRuling.replacesDefense get() = isThrowAward || battingCall in incompleteDoublePlay ||
    battingCall in setOf("sacrificeError", "interferenceAward")

/** Command decisions are what happened on the field. A dead ball replaces the result
 * once, using bases at pitch or release, never adding two bases to the final positions. */
internal fun Command.battingMoves(game: Game, observed: List<Decision>): List<Decision> {
    val fact = playRuling
    val call = fact?.battingCall
    val route = fact?.battingRoute.orEmpty()
    val error = fact?.battingError
    val batter = observed.single { it.origin == 0 }
    val outs = observed.filter { it.destination == -1 }
    val advanced = observed.any { it.advancesFromBase }
    if (fact?.replacesDefense == true) {
        require(followUps.isEmpty() && observed.none {
            it.cause == "error" || it.errorPosition != null || it.fielding?.errorPosition != null
        }) { "请勿在后续动作或跑者身上重复登记裁决中的失误" }
        require(route.all { it in game.fieldingPositions } && (error == null || error in game.fieldingPositions) &&
            listOfNotNull(fielding?.errorPosition, observation?.fielding?.errorPosition).all { it == error }) {
            "请核对当时的传接路线和失误归属"
        }
    } else require(route.isEmpty() && error == null) { "该判定不使用额外的传接或失误" }
    val bases = fact?.battingAtThrow
    require(bases == null || call in setOf("awardAtThrow", "awardAllAdvanced")) { "请移除不适用的出手时垒位" }
    when (call) {
        "doublePlayWide", "doublePlayDrop" -> {
            require(outcome == Outcome.fieldersChoice && game.outs < 2 && outs.singleOrNull()?.origin == 1 &&
                batter.destination == 1 && observed.all { it.arrivedAt <= it.origin + 1 }) {
                "只记一垒跑者被封杀，打者到一垒，其他人至多推进一垒"
            }
            require(route.size == 3 && route[0] != route[1] && route[1] != route[2] &&
                error == (if (call == "doublePlayDrop") route.last() else null)) {
                "请核对发起人、封杀接球人和一垒接应人"
            }
        }
        "groundDoublePlay" -> require(outcome == Outcome.doublePlay && outs.size == 2) { "请核对滚地封杀双杀的两个出局" }
        "sacrificeError" -> {
            require(outcome in setOf(Outcome.sacrificeFly, Outcome.sacrificeBunt) &&
                batter.destination == 1 && error != null && advanced) { "请确认牺牲成立、打者因失误到一垒并指定责任人" }
        }
        "interferencePlay", "interferenceAward" -> {
            require(outcome !in setOf(Outcome.pendingOut, Outcome.pending, Outcome.other)) { "请先确认原击球结果" }
            if (call == "interferenceAward") {
                require(route.isEmpty() && (error == null || error == 2) && 2 in game.fieldingPositions &&
                    !observed.all { it.arrivedAt > it.origin }) { "全员已推进时应保留击球结果，请核对干扰判罚" }
                val forced = MatchEngine.forced(game).associateBy { it.origin }
                return observed.map { forced.getValue(it.origin) }
            }
        }
        "awardAtPitch", "awardAtThrow", "awardAllAdvanced" -> {
            require(outcome in setOf(Outcome.single, Outcome.double, Outcome.triple, Outcome.error) &&
                error != null && route.lastOrNull() == error && outs.isEmpty()) { "请核对出界传球人及未出局跑者" }
            if (call != "awardAtThrow") require(error in 1..6) { "第一传须为内野手传球" }
            if (call != "awardAtPitch") {
                require(bases?.size == 4) { "请核对传球出手时各跑者所在垒位" }
                var previous = -1
                for ((origin, base) in bases!!.withIndex()) {
                    if (observed.none { it.origin == origin }) {
                        require(base == -1) { "出手时垒位与本球跑者不符" }
                        continue
                    }
                    require(base in origin..4 && (base > previous || base == 4)) { "出手时跑者不能重垒或超越" }
                    require(call != "awardAllAdvanced" || base > origin) { "包括击跑员在内的全员均应有推进" }
                    previous = base
                }
            }
            return observed.map { move ->
                val from = bases?.get(move.origin) ?: move.origin
                move.copy(destination = minOf(4, from + 2))
            }
        }
        null -> Unit
        else -> throw IllegalArgumentException("无法识别的击球判定")
    }
    if (earnedRunVersion == 1 || fact != null) {
        if (outcome == Outcome.sacrificeFly || outcome == Outcome.sacrificeBunt) {
            require(batter.destination == -1 || call == "sacrificeError") { "请确认牺牲打者是否因失误安全上垒" }
            if (outcome == Outcome.sacrificeFly)
                require(observed.any { it.origin >= 2 && it.destination == 4 }) { "牺牲高飞须有二垒或三垒跑者得分" }
        }
    }
    return observed
}

internal fun PlayRuling.adjudicatedDefense(): Fielding? {
    if (!replacesDefense) return null
    val route = battingRoute.orEmpty()
    val assists = when (battingCall) {
        "doublePlayDrop" -> route.take(2)
        "doublePlayWide" -> route.take(1)
        else -> emptyList()
    }
    val putouts = if (battingCall in incompleteDoublePlay) listOf(route[1]) else emptyList()
    return Fielding(route, assists, putouts, if (battingCall == "interferenceAward") 2 else battingError)
}

internal val PlayRuling.battingDescription: String
    get() {
        val label = when (battingCall) {
            "groundDoublePlay" -> "滚地封杀双杀"
            "doublePlayWide" -> "封杀后转传偏出，未多进垒"
            "doublePlayDrop" -> "封杀后漏接，本可完成双杀"
            "sacrificeError" -> "牺牲成立，打者因失误安全"
            "awardAtPitch" -> "内野第一传出界，按投球时判垒"
            "awardAtThrow" -> "转传出界，按出手时判垒"
            "awardAllAdvanced" -> "内野第一传出界，全员已推进，按出手时判垒"
            "interferencePlay" -> "捕手干扰，保留击球结果"
            "interferenceAward" -> "接受捕手干扰判罚"
            else -> ""
        }
        val route = battingRoute?.takeIf { it.isNotEmpty() }?.joinToString(" → ", "（", "）").orEmpty()
        val error = battingError?.let { " E$it" }.orEmpty()
        val dead = if (isThrowAward) "，死球，判给两垒" else ""
        val third = when (thirdOut) {
            "force" -> "封杀"
            "beforeFirst" -> "击跑员未到一垒即出局"
            "tag" -> "触杀"
            "appealForce" -> "申诉成立，封杀"
            "appealMiss" -> "申诉成立，漏踩垒"
            "appealEarly" -> "申诉成立，提前离垒"
            else -> null
        }?.let {
            val base = listOf("击跑员", "一垒", "二垒", "三垒", "本垒")
            val detail = if (appealOrigin != null && appealBase != null)
                "（${base[appealOrigin]} → ${base[appealBase]}）" else ""
            "第三出局为$it$detail"
        }
        val end = walkOffBases?.let { if (it == 4) "再见本垒打，合法得分均计" else "再见安打，计至致胜分" }
        return listOfNotNull((label + route + error + dead).takeIf { it.isNotEmpty() }, third, end).joinToString("；")
    }
