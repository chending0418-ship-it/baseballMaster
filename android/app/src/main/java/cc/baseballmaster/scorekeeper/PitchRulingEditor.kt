package cc.baseballmaster.scorekeeper

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*

private val thirdStrikeChoices = linkedMapOf(
    "thirdStrikeWP" to "暴投",
    "thirdStrikePB" to "捕逸",
    "thirdStrikeOut" to "捡球后传杀或触杀打者",
    "thirdStrikeThrowError" to "传球失误，打者安全",
    "thirdStrikeCatchError" to "接球失误，打者安全",
    "thirdStrikeAutomatic" to "打者直接出局，无人进垒",
)

private val runnerCalls = linkedMapOf(
    "looseBallOut" to ("tagOut" to "漏球后传杀"),
    "defensiveIndifference" to ("relayAdvance" to "守方无意防守"),
    "rundownBack" to ("pickoff" to "牵制回垒被杀"),
    "rundownForward" to ("caughtStealing" to "转向下一垒被杀"),
    "rundownEscape" to ("stolenBase" to "摆脱夹杀进垒"),
    "rundownError" to ("defensiveErrorAdvance" to "夹杀失误进垒"),
)

private val rundownOuts = setOf("looseBallOut", "rundownBack", "rundownForward")
private val inPitch = setOf("wildPitch", "passedBall", "stolenBase", "doubleSteal", "delayedSteal",
    "defensiveErrorAdvance")

internal val Command.canRecordRunnerPitch get() = when (playRuling?.pitchCase) {
    null -> runnerKind in inPitch
    "looseBallOut" -> true
    else -> false
}

internal fun Game.runnerCall(code: String, target: Int? = null): Command {
    val kind = runnerCalls.getValue(code).first
    val proposed = MatchEngine.suggestedRunner(this, kind)
    val primary = target ?: proposed.first { it.destination != 0 }.origin
    val moves = proposed.map {
        it.copy(destination = when {
            it.origin != primary -> 0
            code in rundownOuts -> -1
            else -> primary + 1
        })
    }
    val first = when (code) {
        "looseBallOut" -> 2
        "defensiveIndifference" -> null
        else -> 1
    }
    return Command("runner", runnerKind = kind, decisions = moves,
        playRuling = PlayRuling(pitchCase = code, pitchOrigin = first?.let { primary },
            pitchRoute = first?.let { listOf(it) }, pitchErrorPosition = first.takeIf { code == "rundownError" }))
}

@Composable
internal fun RunnerCallMenu(choose: (String) -> Unit) {
    Text("传杀与夹杀", fontWeight = FontWeight.Bold, fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    ProductOptionGrid("runner-call", runnerCalls.mapValues { it.value.second }, null, columns = 2, choose = choose)
}

@Composable
internal fun RunnerCallEditor(game: Game, command: Command, change: (Command) -> Unit) {
    val current = command.playRuling?.pitchCase
    val ruling = command.playRuling ?: PlayRuling()
    val moves = command.decisions.orEmpty()
    val options = runnerCalls.filter { (code, pair) ->
        pair.first == command.runnerKind && (!command.hasRunnerPitch || code == "looseBallOut")
    }.mapValues { it.value.second }
    if (options.isEmpty() || command.followUps.isNotEmpty()) return
    val none = if (command.hasRunnerPitch) emptyMap() else mapOf("none" to "无")
    ProductMenuPicker("补充判定", current ?: "none", none + options, "runner-ruling") { code ->
        if (code == current) return@ProductMenuPicker
        if (code == "none") {
            change(command.copy(playRuling = null))
        } else {
            val selected = game.runnerCall(code, moves.firstOrNull { it.destination != 0 }?.origin)
            change(command.copy(decisions = selected.decisions, playRuling = selected.playRuling,
                runnerErrorResponsibility = null, pitch = command.pitch.takeIf { selected.canRecordRunnerPitch },
                includesPitch = command.hasRunnerPitch && selected.canRecordRunnerPitch))
        }
    }
    if (current == null) return
    if (current == "defensiveIndifference") {
        Text("确认守方无意阻止后按野手选择记录，不计盗垒。", fontSize = 12.sp)
        return
    }
    val primary = ruling.pitchOrigin
    if (moves.size > 1) {
        ProductMenuPicker("主要跑者", primary.toString(),
            moves.associate { it.origin.toString() to "${it.origin} 垒 · ${game.runnerName(it)}" },
            "runner-ruling-origin") { value ->
            if (primary == value.toInt()) return@ProductMenuPicker
            val selected = game.runnerCall(current, value.toInt())
            change(command.copy(playRuling = ruling.copy(pitchOrigin = value.toInt()),
                decisions = selected.decisions?.map { next ->
                    if (next.origin == primary || next.origin == value.toInt()) next
                    else moves.first { it.origin == next.origin }
                }))
        }
    }
    val error = current == "rundownError"
    val hint = when (current) {
        "looseBallOut" -> "无人进垒前捕手传杀，不计暴投、捕逸或盗垒失败。"
        "rundownBack" -> "回原垒被杀，不计盗垒失败。"
        "rundownForward" -> "按盗垒失败记录。"
        "rundownEscape" -> "未发生失误，按盗垒记录。"
        else -> "最后一人承担失误。"
    }
    RulingRoute(game, "pitch", ruling.pitchRoute.orEmpty(), hint) { route ->
        change(command.copy(playRuling = ruling.copy(pitchRoute = route.ifEmpty { null },
            pitchErrorPosition = if (error) route.lastOrNull() else null)))
    }
}

/** An attached pitch replaces the last live pitch only on explicit confirmation. */
@Composable
internal fun RunnerPitchChoice(game: Game, command: Command, previous: PitchAction?,
    attached: Boolean, attach: (Boolean) -> Unit, change: (Command) -> Unit) {
    if (!command.canRecordRunnerPitch) return
    if (previous != null && !command.hasRunnerPitch) {
        ProductToggleRow("补入上一球 · ${previous.title}",
            "核对后与上一球合为一条，不再增加投球。", attached, "attach-previous-pitch", attach)
    }
    if (attached) return
    val options = linkedMapOf("none" to "单独记跑垒")
    if (game.balls < 3) options["ball"] = "坏球"
    if (game.strikes < 2) {
        options["calledStrike"] = "好球 · 看"
        options["swingingStrike"] = "好球 · 挥空"
    }
    if (options.size > 1) {
        ProductMenuPicker("本球投球", command.pitch?.name ?: "none", options, "runner-pitch") {
            val pitch = it.takeUnless { value -> value == "none" }?.let(PitchAction::valueOf)
            change(command.copy(pitch = pitch, includesPitch = pitch != null, wasThrown = true))
        }
    }
}

internal fun fourthBallCommand(initial: Command, forced: List<Decision>, choices: List<Decision>, cause: String?): Command {
    val extra = choices.flatMap { move ->
        val start = forced.single { it.origin == move.origin }.arrivedAt
        if (move.arrivedAt > start) listOf(move.origin, move.arrivedAt) else emptyList()
    }
    return initial.copy(pitch = PitchAction.ball,
        playRuling = if (extra.isEmpty()) null else PlayRuling(pitchCase = cause, pitchAdvances = extra))
}

@Composable
internal fun FourthBallEditor(game: Game, busy: Boolean, dismiss: () -> Unit,
    initial: Command = Command("pitch", pitch = PitchAction.ball), save: (Command) -> Unit) {
    val forced = MatchEngine.forced(game)
    var cause by rememberSaveable { mutableStateOf(initial.playRuling?.pitchCase) }
    var json by rememberSaveable {
        val advances = initial.playRuling?.pitchAdvances.orEmpty().chunked(2).associate { it.first() to it.last() }
        mutableStateOf(GameJson.encodeToString(forced.map { it.copy(destination = advances[it.origin] ?: it.destination) }))
    }
    val moves = remember(json) { GameJson.decodeFromString<List<Decision>>(json) }
    val command = fourthBallCommand(initial, forced, moves, cause)
    val preview = remember(game, command) { runCatching { MatchEngine.apply(game, command) } }
    val issue = when {
        command.playRuling != null && cause == null -> "请选择暴投或捕逸。"
        else -> productCommandIssue(preview.exceptionOrNull())
    }
    ProductPage("第四坏球漏接", busy, dismiss, modal = true, actionLabel = "确认本球",
        actionEnabled = issue == null, actionTag = "save-fourth-ball", onAction = { save(command) },
        actionSummary = preview.getOrNull()?.let { after -> { ProductPlayPreview(game, command, after) } }) {
        Text("已列出保送后的垒位，只调整额外推进的跑者。", fontSize = 13.sp)
        ProductOptionGrid("fourth-ball", mapOf("fourthBallWP" to "暴投", "fourthBallPB" to "捕逸"),
            cause, columns = 2) { cause = it }
        ProductRunnerDecisions(game, moves, false, showBoard = true,
            destinations = { move ->
                val forcedMove = forced.single { it.origin == move.origin }
                val first = forcedMove.arrivedAt
                val options = linkedMapOf(forcedMove.destination.toString() to
                    if (first == 4) "保送得分" else "留在 $first 垒")
                for (base in first + 1..4) options[base.toString()] = if (base == 4) "得分" else "$base 垒"
                options
            }) { transform -> json = GameJson.encodeToString(transform(moves)) }
        if (command.playRuling == null) Text("目前仅有强迫进垒，只记四坏保送。", fontSize = 13.sp)
        issue?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    }
}

internal fun Game.thirdStrikeCommand(initial: Command?, code: String?): Command {
    val mayReach = outs == 2 || bases[0] == null
    val reaches = mayReach && code != "thirdStrikeOut"
    val moves = initial?.decisions ?: MatchEngine.forced(this)
    val route = when (code) {
        "thirdStrikeOut", "thirdStrikeCatchError" -> listOf(2, 3)
        "thirdStrikeThrowError" -> listOf(2)
        else -> null
    }
    return (initial ?: Command("droppedThirdStrike")).copy(
        decisions = moves.map {
            when {
                it.origin == 0 -> it.copy(destination = if (reaches) 1 else -1)
                code == "thirdStrikeAutomatic" || initial == null && !reaches -> it.copy(destination = 0)
                else -> it
            }
        },
        playRuling = code?.let { PlayRuling(pitchCase = code, pitchRoute = route,
            pitchErrorPosition = if (code.endsWith("Error")) route?.lastOrNull() else null) },
    )
}

@Composable
internal fun ThirdStrikeEditor(game: Game, busy: Boolean, dismiss: () -> Unit,
    initial: Command? = null, save: (Command) -> Unit) {
    val mayReach = game.outs == 2 || game.bases[0] == null
    var json by rememberSaveable {
        mutableStateOf(GameJson.encodeToString(initial ?: game.thirdStrikeCommand(null,
            if (mayReach) null else "thirdStrikeAutomatic")))
    }
    val command = remember(json) { GameJson.decodeFromString<Command>(json) }
    val ruling = command.playRuling
    val code = ruling?.pitchCase
    val preview = remember(game, command) { runCatching { MatchEngine.apply(game, command) } }
    val issue = if (code == null) "请选择本球判定。" else productCommandIssue(preview.exceptionOrNull())
    ProductPage("三振未接住", busy, dismiss, modal = true, actionLabel = "确认本球",
        actionEnabled = issue == null, actionTag = "save-dropped-third", onAction = { save(command) },
        actionSummary = if (code == null) null else preview.getOrNull()?.let { after -> { ProductPlayPreview(game, command, after) } }) {
        if (!mayReach) Text("不足两出局且一垒有人，打者出局。若其他跑者进垒，请核对原因。", fontSize = 13.sp)
        ProductOptionGrid("third-strike", thirdStrikeChoices.filterKeys {
            if (mayReach) it != "thirdStrikeAutomatic" else it in setOf("thirdStrikeAutomatic", "thirdStrikeWP", "thirdStrikePB")
        }, code, columns = 2) { next ->
            if (next != code) json = GameJson.encodeToString(game.thirdStrikeCommand(command, next))
        }
        if (ruling != null && code != null && code in setOf("thirdStrikeOut", "thirdStrikeThrowError", "thirdStrikeCatchError")) {
            val error = code.endsWith("Error")
            RulingRoute(game, "third", ruling.pitchRoute.orEmpty(),
                if (error) "最后一人承担失误。" else "最后一人记刺杀，其他跑者趁传进垒。") { route ->
                json = GameJson.encodeToString(command.copy(playRuling = ruling.copy(
                    pitchRoute = route.ifEmpty { null }, pitchErrorPosition = if (error) route.lastOrNull() else null)))
            }
        }
        ProductRunnerDecisions(game, command.decisions.orEmpty(), false, showBoard = true,
            destinations = { move ->
                when {
                    move.origin == 0 -> if (move.destination == -1) mapOf("-1" to "出局") else mapOf("1" to "到一垒")
                    code == "thirdStrikeAutomatic" -> mapOf("0" to "留垒")
                    else -> mapOf("0" to "留垒") + (move.origin + 1..4).associate {
                        it.toString() to if (it == 4) "得分" else "$it 垒"
                    }
                }
            }) { transform ->
            json = GameJson.encodeToString(command.copy(decisions = transform(command.decisions.orEmpty())))
        }
        issue?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    }
}
