package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*

@Composable
internal fun AdvancedPanel(
    game: Game,
    model: ScorekeeperViewModel,
    close: () -> Unit,
    initialPage: String = "menu",
    initialEventID: String? = null,
    openHistory: (String) -> Unit = {},
) {
    var page by rememberSaveable { mutableStateOf(initialPage) }
    val save: (Command) -> Unit = { model.command(it, game.revision) { if(initialPage == "review") close() else page = "menu" } }
    when (page) {
        "note" -> {
            var text by rememberSaveable{mutableStateOf("")}
            FormPage("比赛备注",model.busy,text.isNotBlank(),"save-note","记录",{page="menu"},{save(Command("note",text=text.trim()))}){OutlinedTextField(text,{text=it},label={Text("备注内容")},modifier=Modifier.fillMaxWidth().testTag("note-text"))}
        }

        "situation" -> ManualSituationEditor(game, model.busy, { page = "menu" }, save)
        "double" -> DoubleSwitchEditor(game, model.busy, { page = "menu" }, save)
        "review" -> ReviewEditor(game, model.busy, { if(initialPage == "review") close() else page = "menu" },
            initialEventID, openHistory, save)
        else ->
            FormPage("局面与比赛决定", model.busy, false, "unused", "", close, {}) {
                if (!game.isFinal) {
                    TextButton({ page = "situation" }, Modifier.testTag("manual-situation")) {
                        Text("人工局面修正")
                    }
                    TextButton(
                        { page = "double" },
                        Modifier.testTag("double-switch"),
                        enabled = game.pendingDecision == null,
                    ) {
                        Text("双重换人")
                    }
                    val at = System.currentTimeMillis()
                    var bases by rememberSaveable { mutableStateOf("2") }
                    Choices(
                        "TB 放人垒位",
                        mapOf("2" to "二垒", "1,2" to "一、二垒", "1,2,3" to "满垒"),
                        bases,
                    ) {
                        bases = it
                    }
                    if (game.canConfirmExtraInning(at)) {
                        Text("已进入延长局，请确认继续方式。", fontWeight = FontWeight.Bold)
                        TextButton(
                            { save(Command("extraInning", flag = false)) },
                            Modifier.testTag("confirm-extra"),
                        ) {
                            Text("普通延长赛")
                        }
                        TextButton(
                            {
                                save(
                                    Command(
                                        "extraInning",
                                        flag = true,
                                        runnerBases = bases.split(',').map { it.toInt() },
                                    )
                                )
                            },
                            Modifier.testTag("confirm-extra-tb"),
                        ) {
                            Text("延长赛并启用 TB")
                        }
                    } else if (game.canEnableTiebreak(at))
                        TextButton(
                            {
                                save(
                                    Command(
                                        "enableTB",
                                        runnerBases = bases.split(',').map { it.toInt() },
                                    )
                                )
                            },
                            Modifier.testTag("enable-tb"),
                        ) {
                            Text("从本局启用 TB")
                        }
                    if (game.requiresTiebreakPlacement) {
                        Text("本半局 TB 自动跑者", fontWeight = FontWeight.Bold)
                        game.tiebreakRunnerBases
                            .filter { "${game.halfKey}-base$it" !in game.tiebreakPlacementKeys }
                            .forEach { base ->
                                var pid by
                                    rememberSaveable(game.halfKey, base) { mutableStateOf("") }
                                PlayerChoice("放置于 $base 垒", game.eligibleTiebreakRunners, pid) {
                                    pid = it
                                }
                                TextButton(
                                    { save(Command("placeTB", playerID = pid, position = base)) },
                                    Modifier.testTag("place-tb-$base"),
                                    enabled = pid.isNotBlank(),
                                ) {
                                    Text("确认 $base 垒自动跑者")
                                }
                            }
                        TextButton({ save(Command("skipTB")) }, Modifier.testTag("skip-tb")) {
                            Text("本半局不放人，标记待确认")
                        }
                    }
                }
                TextButton({page="note"},Modifier.testTag("game-note")){Text("比赛备注")}
            TextButton({ page = "review" }, Modifier.testTag("review-events")) {
                    Text("待确认记录复核 · ${game.entries.count{it.needsReview}}")
                }
                Text("补正局面不推算缺失过程，原有统计会保留并提示不完整。", fontSize = 12.sp)
            }
    }
}

@Composable
internal fun ManualSituationEditor(game: Game, busy: Boolean, close: () -> Unit, save: (Command) -> Unit) {
    var inning by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.inning) }
    var top by rememberSaveable(game.id, game.revision) { mutableStateOf(game.isTop) }
    var balls by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.balls) }
    var strikes by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.strikes) }
    var outs by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.outs) }
    var away by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.awayRuns) }
    var home by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.homeRuns) }
    var batter by rememberSaveable(game.id, game.revision) { mutableIntStateOf(game.batterIndex) }
    var runnersJSON by rememberSaveable(game.id, game.revision) { mutableStateOf(GameJson.encodeToString(game.bases)) }
    val runners = GameJson.decodeFromString<List<String?>>(runnersJSON)
    val batting = if (top) game.away else game.home
    val order = (if (top) game.awayOrder else game.homeOrder) ?: batting.players.map { it.id }
    val defense = if (top) game.home else game.away
    val positions = (if (top) game.homePositions else game.awayPositions)
        ?: defense.players.take(game.rules.fielders).mapIndexed { i, p -> i + 1 to p.id }.toMap()
    var pitcher by rememberSaveable(game.id, game.revision) { mutableStateOf(game.pitcher.id) }
    val state = Situation(inning, top, balls, strikes, outs, away, home, runners, batter, pitcher)
    val issue = runCatching { MatchEngine.apply(game, Command("situation", situation = state)) }.exceptionOrNull()?.message
    ProductPage("修正现场", busy, close, backLabel = "取消", actionLabel = "应用", actionTag = "save-situation",
        actionEnabled = issue == null, onAction = { save(Command("situation", situation = state)) }, modal = true, actionAtTop = true) {
        Text("局面", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CardBlock {
            ProductNumberStepper("第几局", inning, 1, 99, "situation-0") { inning = it }
            Choices("攻守", mapOf("top" to "上半局", "bottom" to "下半局"), if (top) "top" else "bottom") {
                top = it == "top"; batter = 0
                runnersJSON = GameJson.encodeToString(listOf<String?>(null, null, null))
                pitcher = ((if (top) game.homePositions else game.awayPositions)?.get(1)
                    ?: if (top) game.home.players.first().id else game.away.players.first().id)
            }
        }
        Text("比分", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CardBlock {
            ProductNumberStepper(game.away.shortName, away, 0, 9999, "situation-4") { away = it }
            ProductNumberStepper(game.home.shortName, home, 0, 9999, "situation-5") { home = it }
        }
        Text("球数与出局", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CardBlock {
            ProductNumberStepper("坏球", balls, 0, 3, "situation-1") { balls = it }
            ProductNumberStepper("好球", strikes, 0, 2, "situation-2") { strikes = it }
            ProductNumberStepper("出局", outs, 0, 2, "situation-3") { outs = it }
        }
        Text("当前球员", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CardBlock {
            ProductMenuPicker("当前打者", batter.toString(), order.mapIndexed { index, id ->
                index.toString() to batting.players.first { it.id == id }.let { "#${it.number} ${it.name}" }
            }.toMap(), "situation-batter") { batter = it.toInt() }
            ProductMenuPicker("当前投手", pitcher, defense.players.filter { it.id in positions.values }.associate { it.id to "#${it.number} ${it.name}" },
                "situation-pitcher") { pitcher = it }
        }
        Text("垒上跑者", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CardBlock {
            (0..2).forEach { base ->
                ProductMenuPicker("${base + 1} 垒", runners[base].orEmpty(), mapOf("" to "无人") + order.filter { it != order[batter] }.associateWith { id ->
                    batting.players.first { it.id == id }.let { "#${it.number} ${it.name}" }
                }, "situation-base-${base + 1}") { id ->
                    runnersJSON = GameJson.encodeToString(runners.toMutableList().apply { set(base, id.takeIf { it.isNotBlank() }) })
                }
            }
        }
        Text("仅补正当前局面，缺失的打席、安打与投球不会自动补算。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        issue?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    }
}

@Composable
internal fun DoubleSwitchEditor(
    game: Game,
    busy: Boolean,
    close: () -> Unit,
    save: (Command) -> Unit,
) {
    var a by rememberSaveable { mutableStateOf("") }
    var b by rememberSaveable { mutableStateOf("") }
    var x by rememberSaveable { mutableStateOf("") }
    var y by rememberSaveable { mutableStateOf("") }
    var p by rememberSaveable { mutableStateOf("1") }
    var q by rememberSaveable { mutableStateOf("9") }
    val active = game.fieldingTeam.players.filter { it.id in game.fieldingPositions.values }
    val order = (if (game.isTop) game.homeOrder else game.awayOrder).orEmpty()
    val bench =
        game.fieldingTeam.players.filter {
            it.id !in game.fieldingPositions.values && it.id !in order
        }
    FormPage(
        "双重换人",
        busy,
        listOf(a, b, x, y).all { it.isNotBlank() },
        "save-double-switch",
        "保存",
        close,
        {
            save(
                Command(
                    "doubleSwitch",
                    playerID = a,
                    replacementID = x,
                    position = p.toInt(),
                    secondPlayerID = b,
                    secondReplacementID = y,
                    secondPosition = q.toInt(),
                )
            )
        },
    ) {
        Text("两名替补分别接管原棒次；守位可交叉调整。启用 DH 时请先处理投手／DH 关系。", fontSize = 12.sp)
        PlayerChoice("第一名退场", active, a) { a = it }
        PlayerChoice("第一名替补", bench, x) { x = it }
        Choices(
            "第一名守位",
            ScoringOptions.positions
                .take(game.rules.fielders)
                .mapIndexed { i, label -> (i + 1).toString() to label }
                .toMap(),
            p,
        ) {
            p = it
        }
        PlayerChoice("第二名退场", active, b) { b = it }
        PlayerChoice("第二名替补", bench, y) { y = it }
        Choices(
            "第二名守位",
            ScoringOptions.positions
                .take(game.rules.fielders)
                .mapIndexed { i, label -> (i + 1).toString() to label }
                .toMap(),
            q,
        ) {
            q = it
        }
    }
}

@Composable
private fun ReviewEditor(game: Game, busy: Boolean, close: () -> Unit, initialEventID: String?,
    openHistory: (String) -> Unit, save: (Command) -> Unit) {
    var selected by rememberSaveable(initialEventID) { mutableStateOf(initialEventID.orEmpty()) }
    val entry = game.entries.firstOrNull { it.id == selected && it.needsReview }
    if (entry == null)
        FormPage("待确认记录", busy, false, "unused", "", close, {}) {
            game.entries
                .filter { it.needsReview }
                .forEach { e ->
                    CardBlock {
                        Text("${e.inning}局${if(e.isTop)"上"else"下"} · ${e.text}")
                        if (e.needsEarnedRunReview) Text(e.reviewNote.orEmpty(), fontSize = 13.sp)
                        TextButton({ if (e.requiresHistoryReview || e.needsEarnedRunReview) openHistory(e.id) else selected = e.id },
                            Modifier.testTag("review-event-${e.id}")) {
                            Text(if (e.needsEarnedRunReview && !e.requiresHistoryReview)
                                "复核打点与自责分" else "复核记录")
                        }
                    }
                }
            if (game.entries.none { it.needsReview }) Text("没有待确认记录")
        }
    else
        key(entry.id) {
            var title by rememberSaveable { mutableStateOf(entry.text) }
            var note by rememberSaveable { mutableStateOf("") }
            var outcome by rememberSaveable { mutableStateOf("") }
            var pid by rememberSaveable { mutableStateOf("") }
            val needs = entry.outcome in listOf(Outcome.pending, Outcome.pendingOut, Outcome.other)
            FormPage(
                "复核记录",
                busy,
                title.isNotBlank() && note.isNotBlank() && (!needs || outcome.isNotBlank()),
                "save-review",
                "确认",
                { if (initialEventID == entry.id) close() else selected = "" },
                {
                    save(
                        Command(
                            "review",
                            eventID = entry.id,
                            text = title,
                            reviewNote = note,
                            outcome = outcome.takeIf { it.isNotBlank() }?.let(Outcome::valueOf),
                            playerID = pid.takeIf { it.isNotBlank() },
                        )
                    )
                },
            ) {
                OutlinedTextField(
                    title,
                    { title = it },
                    label = { Text("确认后的中文记录") },
                    modifier = Modifier.fillMaxWidth().testTag("review-title"),
                )
                if (needs)
                    Choices(
                        "正式记分结果",
                        Outcome.entries
                            .filter {
                                it !in listOf(Outcome.pending, Outcome.pendingOut, Outcome.other)
                            }
                            .associate { it.name to it.title },
                        outcome,
                    ) {
                        outcome = it
                    }
                if (outcome == Outcome.error.name)
                    PlayerChoice(
                        "当时失误责任人",
                        (if (entry.isTop) game.home else game.away).players.filter { p ->
                            entry.participants.any { it.playerID == p.id }
                        },
                        pid,
                    ) {
                        pid = it
                    }
                OutlinedTextField(
                    note,
                    { note = it },
                    label = { Text("复核说明") },
                    modifier = Modifier.fillMaxWidth().testTag("review-note"),
                )
                Text("正式结果必须与原打者去向一致；改变出局或垒况时，先用历史纠错重放。", fontSize = 12.sp)
            }
        }
}
