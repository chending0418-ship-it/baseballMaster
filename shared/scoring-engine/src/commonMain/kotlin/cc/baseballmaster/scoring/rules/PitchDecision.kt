package cc.baseballmaster.scoring.rules

/** Only newly authored scoring actions opt in. A replay must never upgrade old journal entries. */
internal fun Command.withEarnedRunVersion(game: Game): Command {
    if (game.rules.mode != GameMode.standard ||
        kind !in setOf("pitch", "play", "runner", "droppedThirdStrike", "hitByPitch", "intentionalWalk",
            "foulBunt", "adjudication", "violation")) return this
    require(earnedRunVersion == null || earnedRunVersion == 1) { "不能识别的自责分规则" }
    var moves = if (kind == "runner" && runnerKind == "doubleSteal")
        decisions?.map { if (it.destination == -1) it.copy(caughtDuringDoubleSteal = true) else it }
    else decisions
    var fact = playRuling
    if (kind == "pitch" && fact != null && fact.pitchAdvances.isNullOrEmpty()) {
        // A fourth ball with forced movement alone remains an ordinary walk.
        val forced = MatchEngine.forced(game)
        if (moves != null) {
            require(moves.sortedBy { it.origin } == forced.sortedBy { it.origin }) { "请核对保送强迫推进的跑者" }
            moves = null
        }
        copy(decisions = null).validateRuling(game)
        fact.walkMoves(forced)
        fact = null
    }
    if (kind == "play" && outcome != null) {
        val final = if (decisions == null) MatchEngine.suggested(game, outcome) else finalDecisions()
        if (fact?.battingCall == null && outcome == Outcome.doublePlay && final.any { it.destination == 4 } &&
            observation?.type in setOf(null, "ground", "hardGround", "unknown"))
            fact = (fact ?: PlayRuling()).copy(battingCall = "groundDoublePlay")
        if (fact?.battingCall == "interferenceAward") {
            require(fact.battingError == null || fact.battingError == 2) { "干扰责任应归当时的捕手" }
            fact = if (final.all { it.arrivedAt > it.origin })
                fact.copy(battingCall = "interferencePlay", battingError = null)
            else fact.copy(battingError = 2)
        }
    }
    return copy(earnedRunVersion = 1, decisions = moves, playRuling = fact)
}

internal fun List<Decision>.requireLegalOrder() {
    val ordered = filter { it.destination != -1 }.sortedBy { it.origin }
    require(ordered.zipWithNext().all { (behind, ahead) ->
        ahead.arrivedAt == 4 || behind.arrivedAt < ahead.arrivedAt
    }) { "请核对各段去向，跑者不能重垒或越过前位跑者" }
}

/** The walk is still the original pitch command. Its award is not an extra hit or pitch. */
internal fun PlayRuling.walkMoves(forced: List<Decision>): List<Decision> {
    val pairs = pitchAdvances.orEmpty()
    require(pitchCase in setOf("fourthBallWP", "fourthBallPB") && pitchOrigin == null &&
        pitchRoute.isNullOrEmpty() && pitchErrorPosition == null &&
        pairs.size % 2 == 0 && pairs.size <= 2 * forced.size) { "请核对第四坏球后的额外进垒" }
    val moves = forced.toMutableList()
    val seen = mutableSetOf<Int>()
    for ((origin, target) in pairs.chunked(2)) {
        val i = forced.indexOfFirst { it.origin == origin }
        require(i >= 0 && seen.add(origin) && target > forced[i].arrivedAt && target <= 4) {
            "请从保送强迫进垒后的位置开始记录额外进垒"
        }
        moves[i] = forced[i].copy(destination = target)
    }
    moves.requireLegalOrder()
    return moves
}

private val pitchRunnerKinds = mapOf(
    "looseBallOut" to "tagOut", "defensiveIndifference" to "relayAdvance",
    "rundownBack" to "pickoff", "rundownForward" to "caughtStealing",
    "rundownEscape" to "stolenBase", "rundownError" to "defensiveErrorAdvance",
)

internal fun Command.validateRuling(game: Game) {
    require(earnedRunVersion == null || earnedRunVersion == 1) { "不能识别的自责分规则" }
    require(decisions.orEmpty().all { d ->
        d.caughtDuringDoubleSteal == null || kind == "runner" && runnerKind == "doubleSteal" && d.destination == -1
    }) { "双盗传杀标记与实际结果不符" }
    val fact = playRuling ?: return
    require(game.rules.mode == GameMode.standard && (wasThrown || kind == "runner" && !hasRunnerPitch)) { "当前赛制不适用此判定" }
    require(kind == "pitch" || pitch == null || hasRunnerPitch) { "请确认本球投球是否已计入" }
    require(fact.pitchCase != null || fact.battingCall != null || fact.thirdOut != null ||
        fact.walkOffBases != null) { "补充判定缺少裁决" }
    require(kind == "play" || fact.battingCall == null && fact.battingError == null &&
        fact.battingRoute == null && fact.battingAtThrow == null && fact.walkOffBases == null) {
        "击球判定与该操作不符"
    }
    if (fact.pitchCase == null) {
        require(kind == "play" && fact.pitchRoute == null && fact.pitchOrigin == null &&
            fact.pitchErrorPosition == null && fact.pitchAdvances == null) { "补充投球判定不完整" }
        return
    }
    require(fact.thirdOut == null && fact.appealOrigin == null && fact.appealBase == null &&
        (!hasRunnerPitch || fact.pitchCase == "looseBallOut") && followUps.isEmpty() && runnerErrorResponsibility == null && fielding == null && observation == null) {
        "请移除与投球判定重复的跑垒或守备处理"
    }
    if (kind == "pitch") {
        require(pitch == PitchAction.ball && game.balls == 3 && decisions == null) { "只适用于第四坏球" }
        // The actual walk is validated against forced bases by walkMoves().
        return
    }
    val moves = requireNotNull(decisions) { "请确认跑者去向" }
    moves.requireLegalOrder()
    val route = fact.pitchRoute.orEmpty()
    val error = fact.pitchErrorPosition
    val choice = fact.pitchCase
    require(fact.pitchAdvances.isNullOrEmpty() && route.size <= 50 && route.all { it in game.fieldingPositions } &&
        route.zipWithNext().none { (a, b) -> a == b } && (error == null || route.lastOrNull() == error) &&
        (error != null) == (choice in setOf("thirdStrikeThrowError", "thirdStrikeCatchError", "rundownError")) &&
        moves.none { it.runnerDefense != null || it.cause == "error" || it.errorPosition != null || it.fielding != null }) {
        "请核对传接路线及失误责任人"
    }
    when (kind) {
        "droppedThirdStrike" -> {
            val mayReach = game.outs == 2 || game.bases[0] == null
            val batter = moves.singleOrNull { it.origin == 0 }?.destination
            require(fact.pitchOrigin == null && moves.none { it.origin != 0 && it.destination == -1 } &&
                when (choice) {
                    "thirdStrikeWP", "thirdStrikePB" -> route.isEmpty() &&
                        if (mayReach) batter == 1 else batter == -1 && moves.any { it.advancesFromBase }
                    "thirdStrikeOut" -> mayReach && batter == -1 && route.isNotEmpty()
                    "thirdStrikeAutomatic" -> !mayReach && batter == -1 && route.isEmpty() &&
                        moves.none { it.advancesFromBase }
                    "thirdStrikeThrowError" -> mayReach && batter == 1
                    "thirdStrikeCatchError" -> mayReach && batter == 1 && route.size >= 2
                    else -> false
                }
            ) { "请核对第三好球未接住时的打者资格、去向及传接" }
        }
        "runner" -> {
            require(pitchRunnerKinds[choice] == runnerKind && runnerKind != null) { "请核对跑垒事件和判定" }
            if (choice == "defensiveIndifference") {
                require(route.isEmpty() && fact.pitchOrigin == null &&
                    moves.any { it.advancesFromBase } && moves.none { it.destination == -1 }) { "守方不防守须实际进垒" }
                return
            }
            val main = requireNotNull(moves.singleOrNull { it.origin == fact.pitchOrigin }) { "请核对被传杀或牵制的跑者" }
            require(moves.none { it.origin != main.origin && it.destination == -1 }) { "请核对同球其他跑者去向" }
            if (choice == "looseBallOut") {
                require(route.size >= 2 && route.first() == 2 && main.destination == -1 &&
                    moves.none { it.advancesFromBase }) { "漏球传杀须在任何跑者推进前由捕手传出" }
            } else {
                require(!hasRunnerPitch && route.firstOrNull() == 1 &&
                    if (choice in setOf("rundownBack", "rundownForward")) main.destination == -1
                    else main.advancesFromBase) { "请核对投手牵制路线和跑者去向" }
            }
        }
        else -> throw IllegalArgumentException("本次操作不支持投球补充判定")
    }
}

internal val PlayRuling.pitchDescription: String
    get() {
        val label = when (pitchCase) {
            "fourthBallWP", "thirdStrikeWP" -> "暴投 WP"
            "fourthBallPB", "thirdStrikePB" -> "捕逸 PB"
            "thirdStrikeOut" -> "捡球后打者出局"
            "thirdStrikeThrowError" -> "传球失误上垒"
            "thirdStrikeCatchError" -> "接球失误上垒"
            "thirdStrikeAutomatic" -> "一垒有人，打者直接出局"
            "looseBallOut" -> "漏球后传杀"
            "defensiveIndifference" -> "守方不防守，野手选择"
            "rundownBack" -> "牵制回原垒被触杀"
            "rundownForward" -> "牵制后转向下一垒被杀，盗垒失败"
            "rundownEscape" -> "摆脱夹杀进垒，盗垒"
            "rundownError" -> "夹杀时失误进垒"
            else -> error("无法识别的投球判定")
        }
        val route = pitchRoute?.takeIf { it.isNotEmpty() }?.joinToString(" → ", "（", "）").orEmpty()
        return label + route + pitchErrorPosition?.let { " E$it" }.orEmpty()
    }

/** Record the actual runner path, independent of how many runs the umpire allowed. */
internal fun Game.moveSummary(moves: List<Decision>, scorers: List<String>): String {
    val bases = listOf("打者", "一垒", "二垒", "三垒", "本垒")
    return moves.filter { it.destination != 0 }.joinToString("、") { move ->
        val player = battingTeam.players.first { it.id == move.playerID }
        val destination = when (move.destination) {
            -1 -> "出局"
            4 -> if (move.playerID in scorers) "回本垒得分" else "回本垒（不计分）"
            else -> bases[move.destination]
        }
        "#${player.number} ${player.name} ${bases[move.origin]} → $destination"
    }
}
