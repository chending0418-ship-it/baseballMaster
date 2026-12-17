package cc.baseballmaster.scorekeeper

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*

private val names = listOf("打者", "一垒", "二垒", "三垒", "本垒")
private val throws = setOf("awardAtPitch", "awardAtThrow", "awardAllAdvanced")
private val attempts = setOf("doublePlayWide", "doublePlayDrop")
private val noRun = setOf("beforeFirst", "force", "appealForce")

@Composable
internal fun RulingRoute(game: Game, tag: String, route: List<Int>, hint: String, change: (List<Int>) -> Unit) {
    Text("按传接顺序点选守备员。$hint", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val players = game.fieldingPositions.keys.filter { it in 1..9 }.sorted()
    ProductOptionGrid("$tag-route", players.associate { it.toString() to "$it ${ScoringOptions.positions[it - 1]}" },
        null, unavailable = { if (it.toInt() == route.lastOrNull() || route.size >= 50) "不可重复" else null }) {
        change(route + it.toInt())
    }
    if (route.isNotEmpty()) {
        Text(route.joinToString(" → "), Modifier.testTag("$tag-route-summary"), fontSize = 14.sp, fontWeight = FontWeight.Bold)
        TextButton({ change(route.dropLast(1)) }, Modifier.testTag("$tag-route-undo")) { Text("撤回一人") }
    }
}

private fun Command.withRuling(facts: PlayRuling) = copy(playRuling = facts.takeUnless { it == PlayRuling() })

/** Position changes invalidate timing. Editing only a fielder never discards a confirmed order. */
internal fun Command.afterDestinationEdit(previous: Command): Command {
    fun Command.path() = finalDecisions().associate { it.origin to it.destination }
    if (path() == previous.path() && playRuling?.battingCall == previous.playRuling?.battingCall) return this
    return resetTiming()
}

private fun Command.resetTiming(): Command {
    val facts = (playRuling ?: PlayRuling()).copy(thirdOut = null, appealOrigin = null, appealBase = null, walkOffBases = null)
    return withRuling(facts).copy(timingRunCounts = null, decisions = decisions?.map { move ->
        move.copy(scoredBeforeThirdOut = null, caughtDuringDoubleSteal = move.caughtDuringDoubleSteal.takeIf { move.destination == -1 },
            runnerDefense = move.runnerDefense.takeUnless { runnerKind == "doubleSteal" && move.destination != -1 })
    })
}

internal fun Command.withBattingCall(call: String?): Command {
    val field = observation?.fielding ?: fielding
    val route = field?.route.orEmpty().filter { it in 1..9 }
    val base = resetTiming()
    val moves = base.decisions.orEmpty().map { move ->
        val next = when {
            call in attempts && move.origin == 1 -> -1
            call in attempts && move.origin == 0 -> 1
            call in attempts && move.destination == -1 -> 0
            call == "sacrificeError" && move.origin == 0 -> 1
            playRuling?.battingCall == "sacrificeError" && move.origin == 0 -> -1
            else -> move.destination
        }
        if (move.destination == next) move else move.copy(destination = next, cause = "hit", fielding = null)
    }
    // An observed destination is not evidence of a base occupied at release.
    // Require each participating runner's reference base before enabling save.
    val atThrow = if (call == "awardAtThrow" || call == "awardAllAdvanced") List(4) { -1 } else null
    val contact = when (call) {
        in attempts -> route.take(3)
        in throws, "sacrificeError" -> route
        else -> emptyList()
    }
    val error = when (call) {
        "doublePlayDrop" -> contact.getOrNull(2)
        in throws -> contact.lastOrNull()
        "sacrificeError" -> field?.errorPosition
        "interferenceAward" -> 2
        else -> null
    }
    return base.copy(decisions = moves).withRuling(PlayRuling(battingCall = call, battingAtThrow = atThrow,
        battingRoute = contact.ifEmpty { null }, battingError = error))
}

@Composable
internal fun BattingRulingEditor(game: Game, command: Command, change: (Command) -> Unit) {
    val outcome = command.outcome ?: return
    if (game.rules.mode != GameMode.standard || outcome in setOf(Outcome.pending, Outcome.pendingOut, Outcome.other)) return
    val facts = command.playRuling ?: PlayRuling()
    val call = facts.battingCall
    if (command.followUps.isNotEmpty() && call == null) return
    val options = linkedMapOf("none" to "无")
    when (outcome) {
        Outcome.fieldersChoice -> if (game.outs < 2 && game.bases.first() != null) {
            options["doublePlayWide"] = "双杀转传偏出，未多进垒"
            options["doublePlayDrop"] = "漏接本可完成双杀的传球"
        }
        Outcome.doublePlay -> options["groundDoublePlay"] = "滚地封杀双杀"
        Outcome.sacrificeFly, Outcome.sacrificeBunt -> options["sacrificeError"] = "牺牲成立，打者因失误安全"
        Outcome.single, Outcome.double, Outcome.triple, Outcome.error -> {
            options["awardAtPitch"] = "第一传出界，按投球时判垒"
            options["awardAtThrow"] = "后续传球出界，按出手时判垒"
            options["awardAllAdvanced"] = "第一传出界，全员已推进"
        }
        else -> Unit
    }
    options["interferencePlay"] = "捕手干扰，保留击球结果"
    options["interferenceAward"] = "接受捕手干扰判罚"
    ProductMenuPicker("补充判定", call ?: "none", options, "batting-call") {
        val next = it.takeUnless { key -> key == "none" }
        if (call != next) change(command.withBattingCall(next))
    }
    if (call == null) return
    val route = facts.battingRoute.orEmpty()
    if (call in attempts || call in throws || call == "sacrificeError") {
        val hint = when (call) {
            in attempts -> "依次选发起人、封杀接球人和一垒接应人。"
            in throws -> "最后一人传球出界，死球判给两垒。"
            else -> "按实际情况指定失误责任人。"
        }
        RulingRoute(game, "batting", route, hint) { next ->
            val error = when (call) {
                "doublePlayDrop" -> next.getOrNull(2)
                in throws -> next.lastOrNull()
                else -> facts.battingError
            }
            change(command.withRuling(facts.copy(battingRoute = next.ifEmpty { null }, battingError = error)))
        }
        if (call == "sacrificeError") {
            if (outcome == Outcome.sacrificeFly) Text("即使接住，也能合法得分时才判牺牲高飞。", fontSize = 12.sp)
            val fielders = game.fieldingPositions.keys.filter { it in 1..9 }.sorted()
            ProductMenuPicker("失误责任人", facts.battingError.toString(),
                fielders.associate { it.toString() to productFielderName(game, it) }, "batting-error") {
                change(command.withRuling(facts.copy(battingError = it.toInt())))
            }
        } else facts.battingError?.let { Text("失误归属 · ${productFielderName(game, it)}", fontSize = 13.sp) }
        facts.battingAtThrow?.let { bases ->
            Text("传球出手时各人已到的垒位", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("请逐人选择出手时的垒位。判给的两垒由系统计算。", fontSize = 12.sp)
            command.decisions.orEmpty().sortedBy { it.origin }.forEach { runner ->
                val origin = runner.origin
                val minimum = if (call == "awardAllAdvanced") origin + 1 else origin
                val values = (minimum..4).associate { it.toString() to if (it == 0) "未到一垒" else names[it] }
                ProductMenuPicker("${names[origin]} · ${game.runnerName(runner)}", bases[origin].toString(),
                    values, "throw-base-$origin") { destination ->
                    val updated = bases.toMutableList().also { it[origin] = destination.toInt() }
                    change(command.withRuling(facts.copy(battingAtThrow = updated)))
                }
            }
        }
    }
    if (call == "interferenceAward") {
        val automatic = command.finalDecisions().all { it.arrivedAt > it.origin }
        Text(if (automatic) "全员已推进，保留击球结果。" else "打者上一垒，只推进被迫跑者，记捕手干扰。上方保留原击球去向。",
            fontSize = 13.sp)
    }
}

internal fun Command.withTimingCount(count: Int): Command {
    val origin = playRuling?.appealOrigin ?: -1
    val home = finalDecisions().filter { it.destination == 4 }.map { it.origin }
    val valid = home.filter { it > origin }.sortedDescending().take(count)
    return copy(timingRunCounts = count > 0, decisions = decisions?.map {
        it.copy(scoredBeforeThirdOut = if (it.origin in home) it.origin in valid else null)
    })
}

private fun Command.withThirdOut(reason: String?, origin: Int? = null, base: Int? = null): Command {
    val cleared = resetTiming()
    return cleared.withRuling((cleared.playRuling ?: PlayRuling()).copy(thirdOut = reason,
        appealOrigin = origin, appealBase = base))
}

private fun Decision.appealTargets(reason: String?, moves: List<Decision>): List<Int> {
    val last = if (destination == -1) 4 else arrivedAt
    return when (reason) {
        "appealEarly" -> listOf(origin).filter { it > 0 }
        "appealMiss" -> (origin + 1..last).toList()
        "appealForce" -> listOf(origin + 1).filter { it <= last && (0 until origin).all { n -> moves.any { d -> d.origin == n } } }
        else -> emptyList()
    }
}

@Composable
internal fun RunRulingEditor(game: Game, command: Command, after: Game?, change: (Command) -> Unit) {
    val moves = command.finalDecisions()
    val facts = command.playRuling ?: PlayRuling()
    val third = facts.thirdOut
    val possible = game.rules.mode == GameMode.standard && facts.battingCall != "interferenceAward" &&
        facts.pitchCase == null && game.outs + moves.count { it.destination == -1 } == 3
    if (possible && moves.any { it.destination == 4 } && (command.kind == "play" || MatchEngine.needsTiming(game, command))) {
        HorizontalDivider()
        Text("第三出局与有效得分", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        val options = linkedMapOf("none" to "按本球结果")
        if (moves.any { it.origin > 0 && it.destination == -1 }) options["force"] = "封杀"
        if (command.followUps.isEmpty() && command.outcome?.isHit != true && moves.any { it.origin == 0 && it.destination == -1 })
            options["beforeFirst"] = "击跑员未到一垒即出局"
        options["tag"] = "触杀（含已解除封杀）"
        val appeals = mapOf("appealForce" to "申诉成立，属于封杀", "appealMiss" to "申诉成立，漏踩垒",
            "appealEarly" to "申诉成立，提前离垒")
        options.putAll(appeals.filterKeys { reason -> moves.any { it.appealTargets(reason, moves).isNotEmpty() } })
        if (command.kind == "play") ProductMenuPicker("有效第三出局", third ?: "none", options, "third-out") { next ->
            val code = next.takeUnless { it == "none" }
            if (code != third) change(command.withThirdOut(code))
        }
        if (third?.startsWith("appeal") == true) {
            val origins = moves.filter { it.appealTargets(third, moves).isNotEmpty() }
            ProductMenuPicker("申诉跑者", facts.appealOrigin.toString(),
                origins.associate { it.origin.toString() to "${names[it.origin]} · ${game.runnerName(it)}" }, "appeal-origin") {
                val targets = moves.single { m -> m.origin == it.toInt() }.appealTargets(third, moves)
                change(command.withThirdOut(third, it.toInt(), targets.singleOrNull()))
            }
            moves.firstOrNull { it.origin == facts.appealOrigin }?.let { runner ->
                ProductMenuPicker("申诉垒位", facts.appealBase.toString(),
                    runner.appealTargets(third, moves).associate { it.toString() to names[it] }, "appeal-base") {
                    change(command.withThirdOut(third, runner.origin, it.toInt()))
                }
            }
        }
        val home = moves.filter { it.destination == 4 && it.origin > (facts.appealOrigin ?: -1) }.sortedByDescending { it.origin }
        if (third in noRun || home.isEmpty()) {
            Text("本球得分均无效。", fontSize = 13.sp)
        } else if (third != null || MatchEngine.needsTiming(game, command)) {
            Text("第三出局前，哪些跑者已触本垒？", fontSize = 13.sp)
            val selected = when {
                command.timingRunCounts == false -> 0
                home.all { it.scoredBeforeThirdOut != null } -> home.count { it.scoredBeforeThirdOut == true }
                command.timingRunCounts == true -> home.size
                else -> null
            }
            val choices = (0..home.size).associate { n -> n.toString() to
                if (n == 0) "无人触本" else home.take(n).joinToString("、") { game.runnerName(it) } + " · $n 人" }
            ProductOptionGrid("touch-home", choices, selected?.toString(), columns = 1) {
                change(command.withTimingCount(it.toInt()))
            }
        }
    } else if (MatchEngine.needsTiming(game, command)) {
        ProductTimingChoice(command.timingRunCounts) { change(command.copy(timingRunCounts = it)) }
    }
    val canWalkOff = game.rules.mode == GameMode.standard && command.outcome?.isHit == true &&
        !game.isTop && game.rules.regulationInnings?.let { game.inning >= it } == true &&
        game.dismissedWalkOffHalf != game.halfKey && game.homeRuns <= game.awayRuns
    if (canWalkOff && (facts.walkOffBases != null || after != null && after.homeRuns > after.awayRuns)) {
        HorizontalDivider()
        Text("再见安打", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        if (command.outcome == Outcome.homeRun) {
            ProductOptionGrid("walk-off", mapOf("4" to "合法越墙本垒打", "1" to "场内安打"),
                if ((facts.walkOffBases ?: 4) == 4) "4" else "1", columns = 2) {
                change(command.withRuling(facts.copy(walkOffBases = it.toInt())))
            }
        }
        after?.entries?.lastOrNull()?.outcome?.let {
            Text("核定${it.title}，本球计 ${after.homeRuns - game.homeRuns} 分。确认本球后再核对终场。", fontSize = 13.sp)
        }
    }
}
