package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*

private val baseNames = listOf("打者", "一垒", "二垒", "三垒", "本垒")

private fun Command.newAction(move: Decision, destination: Int? = null): PlayAction {
    val from = move.arrivedAt
    val leg = AdvanceLeg(move.origin, from, destination ?: from + 1)
    if (destination == -1) return PlayAction(ActionKind.tagOut, listOf(leg), targetBase = from + 1)
    return if (kind == "runner" && followUps.isEmpty())
        PlayAction(ActionKind.throwingError, listOf(leg), listOf(2), from, 2)
    else PlayAction(ActionKind.fieldingError, listOf(leg))
}

internal fun Command.startFollowUp(destination: Int? = null): Command {
    val candidates = finalDecisions().filter { it.arrivedAt in 1..3 }
    val first = candidates.firstOrNull { it.origin == 0 } ?: candidates.lastOrNull { it.advancesFromBase }
        ?: candidates.lastOrNull() ?: return this
    return copy(followUps = followUps + newAction(first, destination), timingRunCounts = null)
}

/** Removing a segment keeps later actions and their destinations. Relink each runner
 * to the last base actually reached, then let the engine check order and collisions. */
internal fun Command.removingAction(game: Game, index: Int): Command {
    val removed = followUps[index]
    if (removed.pickoff) {
        require(followUps.size == 1)
        return copy(decisions = finalDecisions(), followUps = emptyList(), includesPitch = hasRunnerPitch,
            runnerErrorResponsibility = RunnerErrorResponsibility(removed.errorPosition?.let { game.fieldingPositions[it] }))
    }
    val bases = decisions.orEmpty().associate { it.origin to it.arrivedAt }.toMutableMap()
    val remaining = followUps.filterIndexed { n, _ -> n != index }.map { step ->
        step.copy(legs = step.legs.map { leg ->
            val from = bases.put(leg.origin, leg.to) ?: leg.from
            if (from in 1..3) leg.copy(from = from) else leg
        })
    }
    return copy(followUps = remaining, includesPitch = hasRunnerPitch)
}

private fun Command.withPickoff(): Command {
    val moves = decisions.orEmpty()
    val legs = moves.filter { it.advancesFromBase }.map { AdvanceLeg(it.origin, it.origin, it.destination) }
    val target = legs.lastOrNull()?.from ?: return this
    return copy(
        decisions = moves.map { it.copy(destination = 0) },
        runnerErrorResponsibility = null,
        followUps = listOf(PlayAction(ActionKind.throwingError, legs, listOf(2), target, 2, pickoff = true)),
        timingRunCounts = null,
    )
}

/** Each row edits one action, including every runner who advanced on it. */
@Composable
internal fun FollowUpEditor(game: Game, command: Command, change: (Command) -> Unit) {
    val pickoff = command.runnerKind == "defensiveErrorAdvance"
    val moves = command.decisions.orEmpty()
    if (command.followUps.isEmpty() && pickoff) {
        if (moves.any { it.advancesFromBase } && moves.none { it.destination == -1 }) {
            ProductAuxiliaryAction("补充传接 · 捕手牵制", "add-pickoff") { change(command.withPickoff()) }
        }
        return
    }
    if (command.followUps.isEmpty() && moves.any { it.cause == "error" }) return
    command.followUps.forEachIndexed { index, action ->
        val before = command.copy(followUps = command.followUps.take(index)).finalDecisions()
        val active = before.filter { it.arrivedAt in 1..3 }
        val last = index == command.followUps.lastIndex
        fun update(value: PlayAction) {
            val next = command.followUps.toMutableList().also { it[index] = value }
            change(command.copy(followUps = next))
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(if (action.pickoff) "牵制原垒" else "后续处理 ${index + 1}", Modifier.weight(1f),
                fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (last || !action.pickoff) {
                TextButton({
                    change(command.removingAction(game, index))
                }, Modifier.testTag("remove-follow-up-$index")) {
                    Text(if (action.pickoff) "移除传接明细" else "撤掉这一段")
                }
            }
        }
        val types = ActionKind.entries.filter {
            if (action.pickoff) it == ActionKind.throwingError || it == ActionKind.receivingError
            else it != ActionKind.tagOut || action.kind == it || last && action.legs.size == 1
        }
        ProductMenuPicker("处理方式", action.kind.name, types.associate { it.name to it.title }, "action-kind-$index") { value ->
            val kind = ActionKind.valueOf(value)
            if (kind != action.kind) {
                val first = action.legs.first()
                val legs = when {
                    kind == ActionKind.tagOut -> listOf(first.copy(to = -1))
                    action.kind == ActionKind.tagOut -> listOf(first.copy(to = first.from + 1))
                    else -> action.legs
                }
                val thrower = action.route.firstOrNull() ?: action.errorPosition
                    ?: if (command.kind == "runner") 2 else command.observation?.fielding?.route?.lastOrNull()
                val route = when (kind) {
                    ActionKind.fieldingError, ActionKind.tagOut -> emptyList()
                    else -> listOfNotNull(thrower, action.route.getOrNull(1))
                }
                val target = when (kind) {
                    ActionKind.fieldingError -> null
                    ActionKind.tagOut -> first.from + 1
                    else -> action.targetBase ?: first.from
                }
                val responsible = when (kind) {
                    ActionKind.throwingError -> thrower
                    ActionKind.receivingError -> route.getOrNull(1)
                    else -> null
                }
                update(PlayAction(kind, legs, route, target, responsible, action.pickoff))
            }
        }
        ActionFielders(game, index, action, ::update)
        if (last) {
            for (move in active) {
                val from = move.arrivedAt
                val leg = action.legs.firstOrNull { it.origin == move.origin }
                val choices = linkedMapOf<String, String>()
                if (active.size > 1 && (leg == null || action.legs.size > 1)) choices["0"] = "不变"
                if (action.kind == ActionKind.tagOut) choices["-1"] = "出局"
                else for (base in from + 1..4) choices[base.toString()] = if (base == 4) "得分" else baseNames[base]
                Text("${game.runnerName(move)} · 从${baseNames[from]}", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                ProductOptionGrid("follow-$index-${move.origin}", choices, (leg?.to ?: 0).toString(),
                    columns = minOf(choices.size, 4)) { value ->
                    val to = value.toInt()
                    if (to == (leg?.to ?: 0)) return@ProductOptionGrid
                    val others = if (action.kind == ActionKind.tagOut) emptyList() else action.legs.filterNot { it.origin == move.origin }
                    val legs = if (to == 0) others else others + AdvanceLeg(move.origin, from, to)
                    val target = when {
                        action.kind == ActionKind.tagOut -> from + 1
                        action.pickoff && legs.none { it.origin == action.targetBase } -> legs.first().origin
                        else -> action.targetBase
                    }
                    update(action.copy(legs = legs, targetBase = target))
                }
            }
        } else {
            action.legs.forEach { leg ->
                val runner = before.firstOrNull { it.origin == leg.origin }
                val destination = if (leg.to == -1) "出局" else baseNames[leg.to]
                Text("${runner?.let { game.runnerName(it) }.orEmpty()} · ${baseNames[leg.from]} → $destination", fontSize = 13.sp)
            }
        }
    }
    val final = command.finalDecisions()
    if (final.none { it.arrivedAt in 1..3 } || game.outs + final.count { it.destination == -1 } >= 3) return
    if (command.followUps.isEmpty()) {
        ProductAuxiliaryAction("因失误继续进垒", "add-follow-up") { change(command.startFollowUp()) }
        if (command.kind == "play") ProductAuxiliaryAction("借传进垒或抢垒出局", "add-relay") {
            val next = command.startFollowUp()
            val first = next.followUps.single()
            change(next.copy(followUps = listOf(first.copy(kind = ActionKind.relay,
                route = command.observation?.fielding?.route.orEmpty().take(2), targetBase = null))))
        }
    } else {
        ProductAuxiliaryAction("再记录一次独立处理", "add-next-action") { change(command.startFollowUp()) }
    }
}

@Composable
private fun ActionFielders(game: Game, index: Int, action: PlayAction, change: (PlayAction) -> Unit) {
    val players = game.fieldingPositions.keys.sorted().associate { it.toString() to productFielderName(game, it) }
    val pending = mapOf("0" to "责任人待确认")
    when (action.kind) {
        ActionKind.fieldingError -> ProductMenuPicker("失误责任人", (action.errorPosition ?: 0).toString(),
            pending + players, "action-error-$index") { change(action.copy(errorPosition = it.toInt().takeIf { n -> n > 0 })) }
        ActionKind.tagOut -> {
            ProductMenuPicker("触杀目标垒", action.targetBase.toString(),
                (1..4).associate { it.toString() to baseNames[it] }, "action-target-$index") {
                change(action.copy(targetBase = it.toInt()))
            }
            Text("按传接顺序点选，最后一人记刺杀", fontSize = 12.sp)
            ProductOptionGrid("tag-route-$index", players.mapValues { it.value.substringBefore(" ") }, null) { value ->
                if (action.route.size < 50 && action.route.lastOrNull() != value.toInt())
                    change(action.copy(route = action.route + value.toInt()))
            }
            if (action.route.isNotEmpty()) TextButton({ change(action.copy(route = action.route.dropLast(1))) }) {
                Text(action.route.joinToString(" → ") + "　撤回一人")
            }
        }
        else -> {
            val sender = action.route.firstOrNull()
            val receiver = action.route.getOrNull(1)
            ProductMenuPicker("传球人", sender.toString(), players, "action-thrower-$index") { value ->
                val position = value.toInt()
                val second = receiver?.takeUnless { it == position }
                change(action.copy(route = listOfNotNull(position, second), errorPosition = when (action.kind) {
                    ActionKind.throwingError -> position
                    ActionKind.receivingError -> second
                    else -> null
                }))
            }
            val targets = if (action.pickoff) action.legs.map { it.origin } else (1..4).toList()
            ProductMenuPicker("传向", action.targetBase.toString(), targets.associate { it.toString() to baseNames[it] },
                "action-target-$index") { change(action.copy(targetBase = it.toInt())) }
            val drop = action.kind == ActionKind.receivingError
            val choices = if (drop) pending else mapOf("0" to "未指定")
            ProductMenuPicker(if (drop) "漏接责任人" else "接应人", (receiver ?: 0).toString(),
                choices + players.filterKeys { it != sender.toString() }, "action-receiver-$index", enabled = sender != null) { value ->
                val second = value.toInt().takeIf { it > 0 }
                change(action.copy(route = listOfNotNull(sender, second), errorPosition = if (drop) second else action.errorPosition))
            }
            if (action.kind == ActionKind.throwingError && sender != null) {
                ProductMenuPicker("失误责任人", (action.errorPosition ?: 0).toString(),
                    pending + players.filterKeys { it == sender.toString() }, "action-error-$index") {
                    change(action.copy(errorPosition = it.toInt().takeIf { n -> n > 0 }))
                }
            }
        }
    }
}
