package cc.baseballmaster.scoring.rules

import kotlinx.serialization.Serializable

/** The original base (0 for the batter) identifies a runner even after several advances. */
@Serializable
internal data class AdvanceLeg(val origin: Int, val from: Int, val to: Int)

@Serializable
internal enum class ActionKind(val title: String, val isError: Boolean) {
    fieldingError("处理失误", true),
    throwingError("传球失误", true),
    receivingError("接球失误", true),
    relay("借传进垒", false),
    tagOut("触杀出局", false),
}

/** One defensive action may affect several runners. Repeated actions are distinct even for the same fielder. */
@Serializable
internal data class PlayAction(
    val kind: ActionKind,
    val legs: List<AdvanceLeg>,
    val route: List<Int> = emptyList(),
    val targetBase: Int? = null,
    val errorPosition: Int? = null,
    val pickoff: Boolean = false,
) {
    val pending get() = kind.isError && errorPosition == null

    internal fun validate(game: Game) {
        require(legs.isNotEmpty() && legs.distinctBy { it.origin }.size == legs.size) { "请核对本次处理涉及的跑者" }
        require(route.size <= 50 && route.all { it in game.fieldingPositions } &&
            (errorPosition == null || errorPosition in game.fieldingPositions && kind.isError)) { "请选择当时在场的守备员" }
        require(targetBase == null || targetBase in 1..4) { "请核对传球目标" }
        when (kind) {
            ActionKind.fieldingError -> require(route.isEmpty() && targetBase == null) { "传接失误请选传球或接球失误" }
            ActionKind.throwingError, ActionKind.receivingError -> {
                require(route.size in 1..2 && route.distinct().size == route.size && targetBase != null) { "请核对传球人、目标垒及接应人" }
                if (kind == ActionKind.receivingError && errorPosition != null)
                    require(route.getOrNull(1) == errorPosition) { "请核对漏接的接应人" }
                if (kind == ActionKind.throwingError && errorPosition != null)
                    require(route.first() == errorPosition) { "请核对传球失误的责任人" }
            }
            ActionKind.relay -> require(route.isNotEmpty() && targetBase != null) { "请核对借传时的传球人和目标垒" }
            ActionKind.tagOut -> require(legs.size == 1 && route.isNotEmpty()) { "请记录触杀的守备路线" }
        }
        if (pickoff) require(kind in setOf(ActionKind.throwingError, ActionKind.receivingError) &&
            legs.any { it.from == it.origin && it.from == targetBase }) { "牵制目标应为跑者原垒" }
    }
}

internal val Decision.arrivedAt: Int get() = if (destination == 0) origin else destination

internal val Command.hasRunnerPitch: Boolean
    get() = kind == "runner" && pitch != null && (includesPitch || followUps.isNotEmpty())

internal val Command.needsPlaySnapshot: Boolean get() = followUps.isNotEmpty() || includesPitch

/** Only an explicit choice may amend the last unambiguous, live, non-terminal pitch. */
internal fun Game.attachablePitch(): PitchAction? {
    if (rules.mode != GameMode.standard || cursor != journal.size || isFinal ||
        pendingDecision != null || cursor <= correctionBoundary) return null
    val last = journal.lastOrNull() ?: return null
    val event = entries.lastOrNull() ?: return null
    if (last.command.kind != "pitch" || last.id != event.id || !last.command.wasThrown ||
        last.additionalErrors.isNotEmpty() || last.statisticsRuling != null ||
        event.notation !in setOf("B", "C", "S") || event.after != situation() ||
        last.bases != bases || last.batterID != batter.id) return null
    return last.command.pitch
}

/** Pure folding for both the review board and the reducer. A draft may still have a base conflict. */
internal fun Command.finalDecisions(): List<Decision> = followUps.fold(decisions.orEmpty()) { current, action ->
    current.map { runner ->
        val leg = action.legs.firstOrNull { it.origin == runner.origin }
        if (leg == null) runner else runner.copy(destination = leg.to)
    }
}

internal fun Command.validateActions(game: Game) {
    require(!includesPitch || hasRunnerPitch) { "请确认要补入的原投球" }
    if (hasRunnerPitch) require(wasThrown && (runnerKind in setOf("defensiveErrorAdvance", "passedBall",
        "wildPitch", "stolenBase", "delayedSteal", "doubleSteal") || playRuling?.pitchCase == "looseBallOut")) { "该跑垒类型不能补入投球" }
    if (followUps.isEmpty()) return
    val initial = requireNotNull(decisions) { "请先确认最初的跑者去向" }
    require(initial.all { it.origin in 0..3 }) { "请核对起始垒位" }
    val pickoff = runnerKind == "defensiveErrorAdvance"
    require(when (kind) {
        "play" -> outcome in setOf(Outcome.single, Outcome.double, Outcome.triple)
        "runner" -> runnerKind in setOf("passedBall", "wildPitch", "stolenBase", "delayedSteal", "doubleSteal") || pickoff
        else -> false
    }) { "此结果暂不支持后续处理" }
    require(runnerErrorResponsibility == null && fielding?.errorPosition == null && observation?.fielding?.errorPosition == null &&
        initial.none { it.cause == "error" || it.errorPosition != null || it.fielding?.errorPosition != null }) {
        "请在后续动作中逐次记录失误，避免重复统计"
    }
    require(!pickoff || initial.all { it.destination == 0 } && followUps.first().pickoff) { "牵制前请保留跑者原垒" }
    require(kind != "runner" || pickoff || initial.any { it.advancesFromBase }) { "请先确认实际进垒的跑者" }
    if (kind == "play") {
        val value = when (outcome) { Outcome.single -> 1; Outcome.double -> 2; else -> 3 }
        require(initial.singleOrNull { it.origin == 0 }?.destination == value) { "请先确认安打本身的垒数" }
    }
    var positions = initial.associate { it.origin to it.arrivedAt }
    fun verifyOrder() {
        val occupied = positions.entries.sortedBy { it.key }.map { it.value }.filter { it > 0 }
        require(occupied.zipWithNext().all { (behind, ahead) -> behind < ahead || behind == 4 && ahead == 4 }) {
            "请核对各段去向，跑者不能重垒或越过前位跑者"
        }
    }
    verifyOrder()
    for ((index, action) in followUps.withIndex()) {
        action.validate(game)
        require(!action.pickoff || pickoff && index == 0) { "请核对牵制发生的顺序" }
        require(game.outs + positions.values.count { it == -1 } < 3) { "第三出局后不能继续进垒" }
        for (leg in action.legs) {
            require(leg.from in 1..3 && positions[leg.origin] == leg.from) { "连续进垒的起点与上一段不符" }
            require(if (action.kind == ActionKind.tagOut) leg.to == -1 else leg.to in (leg.from + 1)..4) {
                "请确认后续进垒或出局的去向"
            }
        }
        positions = positions + action.legs.associate { it.origin to it.to }
        verifyOrder()
    }
}

internal fun Command.followUpText(game: Game, participants: List<Participant>, scorers: List<String>): String {
    fun base(n: Int) = listOf("打者", "一垒", "二垒", "三垒", "本垒")[n]
    fun fielder(n: Int): String {
        val role = ScoringOptions.positions[n - 1]
        return participants.firstOrNull { it.position == n }?.let { "$role #${it.number} ${it.name}" } ?: role
    }
    fun name(origin: Int): String {
        val id = decisions.orEmpty().first { it.origin == origin }.playerID
        return game.battingTeam.players.first { it.id == id }.let { "#${it.number} ${it.name}" }
    }
    fun homeResult(origin: Int) =
        if (decisions.orEmpty().first { it.origin == origin }.playerID in scorers) "得分" else "（不计分）"
    val first = decisions.orEmpty().filter { it.arrivedAt > it.origin }.joinToString("、") {
        val result = if (it.arrivedAt == 4) homeResult(it.origin) else ""
        "${name(it.origin)} ${base(it.origin)} → ${base(it.arrivedAt)}$result"
    }
    return (listOf(first) + followUps.map { action ->
        val route = action.route.joinToString("–")
        val description = when (action.kind) {
            ActionKind.fieldingError -> action.errorPosition?.let { fielder(it) }.orEmpty() + "处理失误"
            ActionKind.tagOut -> "${route} 触杀"
            else -> {
                val target = base(requireNotNull(action.targetBase))
                val receiver = action.route.getOrNull(1)?.let { "，接应${fielder(it)}" }.orEmpty()
                val purpose = if (action.pickoff) "牵制" else ""
                "${fielder(action.route.first())}传$target$purpose$receiver（$route）${action.kind.title}"
            }
        }
        val error = if (!action.kind.isError) "" else action.errorPosition?.let { "（E$it）" } ?: "（责任人待确认）"
        val moves = action.legs.joinToString("、") { leg ->
            val destination = when (leg.to) {
                -1 -> action.targetBase?.let { "抢${base(it)}时被触杀" } ?: "被触杀"
                4 -> (if (leg.from < 3) "经三垒回本垒" else "回本垒") + homeResult(leg.origin)
                else -> "到${base(leg.to)}"
            }
            "${name(leg.origin)} 从${base(leg.from)}$destination"
        }
        "$description$error，$moves"
    }).filter { it.isNotBlank() }.joinToString("；")
}
