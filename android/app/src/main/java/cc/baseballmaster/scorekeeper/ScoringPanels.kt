package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ScoringPanels(game: Game, model: ScorekeeperViewModel, requestedPanel: String = "", handled: () -> Unit = {},
    initialPanel: String = "",
    closeInitialResults: (() -> Unit)? = null,
    host: (@Composable (
        controls: @Composable () -> Unit,
        finishActions: @Composable () -> Unit,
        task: @Composable () -> Unit,
        inlineTask: Boolean,
        locked: Boolean,
    ) -> Unit)? = null,
) {
    var panel by rememberSaveable(game.id) { mutableStateOf(initialPanel) }
    var returnPanel by rememberSaveable(game.id) { mutableStateOf("") }
    var sourceRevision by rememberSaveable(game.id) { mutableLongStateOf(game.revision) }
    // Keep history-heavy match snapshots in the ViewModel across configuration
    // changes. Only the revision enters Android saved state; it also rejects a
    // stale draft if a process restart loads a newer persisted match.
    val source = model.scoringTaskSource?.takeIf { it.id == game.id && it.revision == sourceRevision } ?: game
    val wide = LocalWorkbenchWide.current
    var inlineTask by rememberSaveable(game.id) { mutableStateOf(false) }
    fun open(name: String) {
        returnPanel = ""
        model.scoringTaskSource = model.openedGame ?: game
        sourceRevision = (model.openedGame ?: game).revision
        inlineTask = name == "play" && wide && game.rules.recordingMethod == "situation"
        panel = name
    }
    val enabled = !model.busy && !game.isFinal && !game.isScheduled && game.pendingDecision == null
    LaunchedEffect(requestedPanel) {
        if (requestedPanel.isNotEmpty()) { open(requestedPanel); handled() }
    }
    var openingPlay by rememberSaveable(game.id) { mutableStateOf(false) }
    var confirmEndHalf by rememberSaveable(game.id) { mutableStateOf(false) }
    var confirmTimeEnd by rememberSaveable(game.id) { mutableStateOf(false) }
    val showFinishActions = !game.isFinal && !game.isScheduled && game.pendingDecision == null
    val showFoulBunt = showFinishActions && game.strikes == 2 && game.rules.mode != GameMode.slowPitch
    val showAmendObservation = showFinishActions && game.rules.recordingMethod == "situation" &&
        game.journal.take(game.cursor).any { it.command.kind == "play" }
    val actionEnabled = enabled && panel.isEmpty()
    val finishActions: @Composable () -> Unit = {
        if (showFinishActions) {
            Row(Modifier.fillMaxWidth().testTag("scorekeeping-finish-actions"), verticalAlignment = Alignment.CenterVertically) {
                val touchHeight = Modifier.heightIn(min = 48.dp)
                val padding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                TextButton({ confirmEndHalf = true }, enabled = actionEnabled,
                    modifier = touchHeight.testTag("end-half"), contentPadding = padding) {
                    Text("结束半局", fontSize = 13.sp)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (showFoulBunt) {
                        val orange = if (MaterialTheme.colorScheme.background.luminance() < 0.4f)
                            Color(0xFFF5AC68) else Color(0xFF9F4C0D)
                        TextButton({ model.command(Command("foulBunt")) }, enabled = actionEnabled,
                            modifier = touchHeight.testTag("foul-bunt-strikeout"), contentPadding = padding,
                            colors = ButtonDefaults.textButtonColors(contentColor = orange)) {
                            Text("触击界外出局", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else if (showAmendObservation) {
                        TextButton({ open("amend-observation") }, enabled = actionEnabled,
                            modifier = touchHeight.testTag("amend-situation-play"), contentPadding = padding) {
                            Text("补充这球", fontSize = 12.sp)
                        }
                    }
                }
                TextButton({ open("finish") }, enabled = actionEnabled,
                    modifier = touchHeight.testTag("finish-game"), contentPadding = padding) {
                    Text("结束比赛", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
    val reachedTimeLimit by produceState(game.hasReachedTimeLimit(System.currentTimeMillis()),
        game.id, game.isFinal, game.isScheduled, game.rules, game.clockHasStarted, game.clockElapsedMs, game.clockRunningSince) {
        value = game.hasReachedTimeLimit(System.currentTimeMillis())
        val remaining = game.remainingTime(System.currentTimeMillis())
        if (!game.isFinal && game.rules.timed && remaining != null && remaining > 0 && game.clockRunningSince != null) {
            delay(remaining)
            value = game.hasReachedTimeLimit(System.currentTimeMillis())
        }
    }
    val controls: @Composable () -> Unit = {
    if (!game.isFinal && !game.isScheduled && game.pendingDecision == null) {
        ScoreControl("击球进入场内", "record-play", Modifier.fillMaxWidth(), enabled && panel.isEmpty(), filled = true) {
            if (!game.openingPitchRecorded && !game.practice) openingPlay = true else open("play")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScoreControl("跑者 / 出局", "record-runner", Modifier.weight(1f), enabled && panel.isEmpty()) { open("runner") }
            ScoreControl("特殊 / 判罚", "record-special", Modifier.weight(1f), enabled && panel.isEmpty(), warning = true) { open("special") }
        }
        if (game.rules.mode == GameMode.slowPitch) {
            ScoreControl("Illegal／非法投球", "record-illegal-pitch", Modifier.fillMaxWidth(), enabled && panel.isEmpty() && !game.isPregame,
                warning = true) { open("illegal") }
        }
        if (reachedTimeLimit)
            ScoreControl("时间已到 · 按裁判决定结束比赛", "game-time-limit-reached",
                Modifier.fillMaxWidth(), enabled && panel.isEmpty(), warning = true) { confirmTimeEnd = true }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        ScoreControl("撤销", "undo", Modifier.weight(1f), !model.busy && panel.isEmpty() && game.canUndo) { model.undo() }
        ScoreControl("恢复", "redo", Modifier.weight(1f), !model.busy && panel.isEmpty() && game.cursor < game.journal.size) { model.redo() }
        if (game.isFinal) {
            ScoreControl("返回首页", "return-final-game-home", Modifier.weight(2f), !model.busy, filled = true) { model.open(null) }
        } else {
            ScoreControl("修正", "open-state-correction", Modifier.weight(1f), enabled && panel.isEmpty(), warning = true) { open("correction") }
            ScoreControl("阵容", "open-substitutions", Modifier.weight(1f), enabled && panel.isEmpty()) { open("substitution") }
        }
    }
    if (confirmEndHalf) AlertDialog(modifier = Modifier.semantics { testTagsAsResourceId = true }, onDismissRequest = { confirmEndHalf = false }, title = { Text("结束本半局？") },
        text = { Text("请按现场情况确认交换攻守，保留当前比分和记录。") },
        confirmButton = { TextButton({ confirmEndHalf = false; model.command(Command("endHalf")) }, modifier = Modifier.testTag("confirm-end-half")) { Text("确认交换攻守") } },
        dismissButton = { TextButton({ confirmEndHalf = false }) { Text("取消") } })
    if (confirmTimeEnd && !game.isFinal) AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = { confirmTimeEnd = false },
        title = { Text("确认时间赛结束？") },
        text = { Text("按裁判最终决定结束比赛，保留当前比分与实际记录。") },
        confirmButton = {
            TextButton({
                confirmTimeEnd = false
                model.command(Command("finish", text = "timeLimit"), game.revision)
            }, enabled = enabled, modifier = Modifier.testTag("confirm-time-limit-end")) { Text("确认结束") }
        },
        dismissButton = {
            TextButton({ confirmTimeEnd = false }, Modifier.testTag("continue-after-time-limit")) { Text("继续记录") }
        },
    )
    if (openingPlay) AlertDialog(modifier = Modifier.semantics { testTagsAsResourceId = true }, onDismissRequest = { openingPlay = false }, title = { Text("确认双方先发阵容") },
        text = { Text("${game.away.name} 与 ${game.home.name}的先发阵容确认后开始计时。开赛后仍可调整阵容。") },
        confirmButton = { TextButton({ openingPlay = false; open("play") }, modifier = Modifier.testTag("confirm-opening-play")) { Text("确认开赛") } },
        dismissButton = { TextButton({ openingPlay = false; open("lineup") }) { Text("继续设置阵容") } })
    if (game.practice)
        Row {
            Text("练习记分 · 不保存为正式比赛", Modifier.weight(1f), fontSize = 12.sp)
            TextButton(
                { model.practice(game.rules.recordingMethod, game.rules.mode) },
                Modifier.testTag("reset-practice"), enabled = panel.isEmpty() && !model.busy,
            ) {
                Text("重置练习")
            }
        }
    if (game.practice && panel.isEmpty())
        Choices("练习模式", GameMode.entries.associate { it.name to it.title }, game.rules.mode.name) {
            model.practice(game.rules.recordingMethod, GameMode.valueOf(it))
        }
    if(game.practice && model.showPracticeGuidance) Text(
        if(game.entries.isEmpty()) "先尝试记录一个坏球或好球。"
        else if(game.batting.values.all {it.plateAppearances==0}) "接着点击“球打出去了”，按你看到的结果完成记录。"
        else "继续尝试跑者变化、撤销和现场修正。",
        modifier=Modifier.testTag("practice-mode-banner"),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (game.requiresTiebreakPlacement || game.canConfirmExtraInning(System.currentTimeMillis()))
        CardBlock {
            Text(
                if (game.requiresTiebreakPlacement) "请安排本半局 TB 自动跑者" else "请确认延长赛方式",
                fontWeight = FontWeight.Bold,
            )
            TextButton({ open("advanced") }, Modifier.testTag("tiebreak-prompt"), enabled = panel.isEmpty() && !model.busy) { Text("处理比赛决定") }
        }
    if (game.isScheduled)
        CardBlock {
            Text("预告比赛", fontWeight = FontWeight.Bold)
            Text(game.scheduledAt?.let { formatMatchDate(it, game.playedTimeZoneID) } ?: "")
            Button({ model.command(Command("activate")) },Modifier.testTag("activate-scheduled"), shape = RoundedCornerShape(15.dp)) { Text("进入比赛") }
        }
    if (game.isFinal)
        CardBlock {
            Text("比赛已结束", fontWeight = FontWeight.Bold)
            Text("${game.away.name} ${game.awayRuns} : ${game.homeRuns} ${game.home.name}")
            ResumeGameAction(game, onResume = { model.command(it) }) { request ->
                TextButton(request, enabled = !model.busy, modifier = Modifier.testTag("reopen-game")) {
                    Text("恢复比赛")
                }
            }
        }
    if (game.pendingDecision != null)
        AlertDialog(
            onDismissRequest = {},
            title = {
                Text(
                    when (game.pendingDecision) {
                        "runLimit" -> "已达到半局得分上限"
                        "walkOff" -> "主队取得领先"
                        else -> "本半局已结束"
                    }
                )
            },
            text = {
                Text(
                    if (game.pendingDecision == "runLimit") "结束半局，或继续本半局并停止累计本半局得分。"
                    else "请按比赛现场确认是否结束。"
                )
            },
            confirmButton = {
                TextButton(
                    { model.command(Command("decision", flag = true)) },
                    enabled = !model.busy,
                    modifier = Modifier.testTag("confirm-decision"),
                ) {
                    Text(if (game.pendingDecision == "runLimit") "结束半局" else "结束比赛")
                }
            },
            dismissButton = {
                TextButton(
                    { model.command(Command("decision", flag = false)) },
                    enabled = !model.busy,
                ) {
                    Text("继续比赛")
                }
            },
        )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("已保存 ${game.totalPitches} 球", Modifier.weight(1f).testTag("save-status"),
            textAlign = if (showFoulBunt && showAmendObservation) TextAlign.Start else TextAlign.Center,
            fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (showFoulBunt && showAmendObservation) {
            TextButton({ open("amend-observation") }, enabled = actionEnabled,
                modifier = Modifier.heightIn(min = 30.dp).testTag("amend-situation-play"),
                contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text("补充这球", fontSize = 12.sp)
            }
        }
    }
    }
    val task: @Composable () -> Unit = {
    CompositionLocalProvider(LocalProductTaskEmbedded provides (inlineTask && panel == "play")) {
    if (panel.isNotEmpty()) {
        val snapshot = source.copy(revision = sourceRevision)
        val close = {
            model.scoringTaskSource = model.openedGame ?: game
            sourceRevision = (model.openedGame ?: game).revision
            panel = returnPanel
            returnPanel = ""
        }
        val save: (Command) -> Unit = { model.command(it, snapshot.revision, close) }
        val directReviewID = panel.takeIf { it.startsWith("review:") }?.substringAfter(':')
        val directHistoryID = panel.takeIf { it.startsWith("history:") }?.substringAfter(':')
        fun openReviewHistory(eventID: String) {
            if (panel == "advanced") returnPanel = "advanced"
            panel = "history:$eventID"
        }
        when {
            directHistoryID != null -> HistoryEditor(game, model, close, initialEventID = directHistoryID)
            directReviewID != null -> {
                if (game.entries.any { it.id == directReviewID && (it.requiresHistoryReview || it.needsEarnedRunReview) }) {
                    HistoryEditor(game, model, close, initialEventID = directReviewID)
                } else {
                    AdvancedPanel(game, model, close, initialPage = "review", initialEventID = directReviewID,
                        openHistory = ::openReviewHistory)
                }
            }
            else -> when (panel) {
            "team-broadcast" -> LocalMatchBroadcastScreen(game, model.fixedBroadcast, close)
            "rule-notices" -> ProductPage("比赛规则提醒", onBack = close, backLabel = "返回比赛", modal = true) {
                game.ruleNotices(System.currentTimeMillis()).forEach { notice -> CardBlock { Text(notice, fontSize = 14.sp) } }
            }
            "play" -> PlayEditor(snapshot, model.busy, close, onNeedsCorrection = { panel = "correction" }, save = save)
            "runner" -> ProductRunnerEditor(snapshot, model.busy, close,
                onFourthBall = { panel = "fourth-ball" }, replacePrevious = { replacement ->
                model.correct(snapshot.cursor - 1, replacement, "补入上一球的跑垒和传接", baseRevision = snapshot.revision, done = close)
            }, save = save)
            "amend-observation" -> {
                val index = snapshot.journal.take(snapshot.cursor).indexOfLast { it.command.kind == "play" }
                if (index >= 0) {
                    val record = snapshot.journal[index]
                    val before = remember(snapshot.id, snapshot.revision) { History.stateBefore(snapshot, History.draft(snapshot), index) }
                    var observationJSON by rememberSaveable(snapshot.id, snapshot.revision) { mutableStateOf(GameJson.encodeToString(record.command.observation ?: Observation())) }
                    val observation = remember(observationJSON) { GameJson.decodeFromString<Observation>(observationJSON) }
                    val valid = runCatching { observation.validate(snapshot.rules) }.isSuccess
                    FormPage("补充这球", model.busy, valid, "save-situation-amendment", "保存", close, {
                        model.correct(index, record.command.copy(observation = observation), "补充击球观察", baseRevision = snapshot.revision, done = close)
                    }) {
                        Text("仅补充本球观察，保留原击球结果与跑者去向。", fontSize = 12.sp)
                        ProductObservationEditor(before, observation, record.command.outcome ?: Outcome.other) { change -> observationJSON = GameJson.encodeToString(change(observation)) }
                    }
                }
            }
            "correction" -> ManualSituationEditor(snapshot, model.busy, close, save)
            "special" -> ProductPage("特殊／判罚", model.busy, close, modal = true) {
                val hitByPitchDetail = if (snapshot.rules.mode == GameMode.coachPitch)
                    "继续打击，计入本打席球数"
                else "自动上一垒并推进被迫跑者"
                ProductActionRow("打者被球击中", hitByPitchDetail, tag = "special-hitByPitch", enabled = enabled) {
                    save(Command("hitByPitch"))
                }
                if (game.rules.mode != GameMode.coachPitch)
                    ProductActionRow("故意保送", "按现场判给打者上一垒", tag = "special-intentionalWalk", enabled = enabled) { save(Command("intentionalWalk")) }
                if (game.rules.mode == GameMode.standard) {
                    if (snapshot.balls == 3) {
                        ProductActionRow("第四坏球漏接", "保送后因暴投或捕逸继续进垒",
                            tag = "special-fourth-ball", enabled = enabled) { panel = "fourth-ball" }
                    }
                    ProductActionRow("三振未接住", "核对打者资格、传接与跑者去向", tag = "special-droppedThirdStrike",
                        enabled = enabled) { panel = "dropped" }
                }
                ProductActionRow("裁判判罚", "妨碍、阻挡与其他判给结果", tag = "special-violation", enabled = enabled) { panel = "violation" }
                ProductActionRow("局面／复核／延长赛", tag = "advanced-tools") { panel = "advanced" }
            }
            "more" ->
                FormPage("比赛操作", model.busy, false, "unused", "", close, {}) {
                    Text(
                        "${game.rules.mode.title} · ${if(game.rules.recordingMethod=="situation")"Pro 版" else "基础版"}",
                        fontWeight = FontWeight.Bold,
                    )
                    listOf(
                            "触身球" to "hitByPitch",
                            "故意保送" to "intentionalWalk",
                            "两好球触击界外" to "foulBunt",
                        )
                        .forEach { (label, kind) ->
                            TextButton(
                                { save(Command(kind)) },
                                enabled =
                                    enabled &&
                                        (kind != "intentionalWalk" ||
                                            game.rules.mode != GameMode.coachPitch) &&
                                        (kind != "foulBunt" ||
                                            game.rules.mode != GameMode.slowPitch &&
                                                game.strikes == 2),
                            ) {
                                Text(label)
                            }
                        }
                    if (game.rules.mode == GameMode.standard)
                        TextButton(
                            { panel = "dropped" },
                            enabled = enabled && (game.outs == 2 || game.bases[0] == null),
                        ) {
                            Text("三振未接住")
                        }
                    if (game.rules.mode == GameMode.slowPitch)
                        TextButton({ panel = "illegal" }, enabled = enabled && !game.isPregame) { Text("Illegal 宣告") }
                    TextButton({ panel = "substitution" }, enabled = enabled) { Text("换人／换投／守位") }
                    TextButton({ panel = "lineup" }, enabled = !model.busy&&!game.isFinal&&game.pendingDecision==null) { Text("双方阵容与打序") }
                    TextButton({ panel = "violation" }, enabled = enabled) { Text("裁判判罚") }
                    TextButton({ panel = "time" }) { Text("比赛时间／预告") }
                    TextButton({ panel = "rules" }) { Text("本场比赛规则") }
                    TextButton({ panel = "performance" }, Modifier.testTag("batter-performance")) {
                        Text("打击表现／击球图")
                    }
                    TextButton({ panel = "advanced" }, Modifier.testTag("advanced-tools")) {
                        Text("局面／复核／延长赛")
                    }
                    TextButton({ panel = "clock" }) { Text("比赛计时") }
                    if (!game.practice) {
                        TextButton({panel="live"},Modifier.testTag("live-broadcast")) {Text("文字直播")}
                        TextButton({ panel = "poster" }, Modifier.testTag("game-poster")) { Text("比赛宣传海报") }
                        ReportShareButton("导出比赛报告 PDF", "export-game-pdf") { context ->
                            ReportExport.game(context, game, false)
                        }
                        ReportShareButton("导出逐球记录 PDF", "export-play-by-play-pdf") { context ->
                            ReportExport.game(context, game, true)
                        }
                        ReportShareButton("导出逐球纯文字 PDF", "export-play-text-pdf") { context ->
                            ReportExport.game(context, game, true, textOnly = true)
                        }
                        TextButton({ panel = "appearance-exports" }, Modifier.testTag("export-single-appearance")) { Text("导出单打席 PDF") }
                    }
                    TextButton(
                        { panel = "finish" },
                        enabled = !model.busy && !game.isFinal && !game.isScheduled,
                        modifier = Modifier.testTag("finish-game"),
                    ) {
                        Text("结束比赛")
                    }
                    TextButton({ save(Command("endHalf")) }, enabled = enabled) { Text("手动结束本半局") }
                    TextButton(
                        { save(Command("swap")) },
                        enabled = enabled && game.canSwapOpeningSides,
                    ) {
                        Text("首球前互换先攻／后攻")
                    }
                }
            "results" -> GameResultsScreen(game, model, {
                if (closeInitialResults != null && model.openedGame?.isFinal == true) closeInitialResults() else close()
            }) {
                model.scoringTaskSource = model.openedGame ?: game
                sourceRevision = (model.openedGame ?: game).revision
                returnPanel = "results"
                panel = it
            }
            "live" -> StandaloneLiveScreen(game,model.live,close)
            "time" -> MatchTimeEditor(snapshot, model.busy, close, save)
            "rules" -> {
                var rules by remember { mutableStateOf<Rules?>(snapshot.rules) }
                FormPage(
                    "比赛规则",
                    model.busy,
                    rules != null && !snapshot.openingPitchRecorded,
                    "save-rules",
                    "保存",
                    close,
                    { save(Command("configure", rules = rules)) },
                ) {
                    RulesForm(snapshot.rules) { rules = it }
                    if (snapshot.openingPitchRecorded) Text("首球后比赛规则已固定。")
                }
            }
            "dropped" -> ThirdStrikeEditor(snapshot, model.busy, close, save = save)
            "fourth-ball" -> FourthBallEditor(snapshot, model.busy, close, save = save)
            "substitution" -> ParitySubstitutionEditor(snapshot, model.busy, close, model.rosters) { command ->
                model.command(command, snapshot.revision) {
                    model.scoringTaskSource = model.openedGame ?: game
                    sourceRevision = (model.openedGame ?: game).revision
                }
            }
            "lineup" -> ParityLineupEditor(snapshot, model.busy, close, rosters = model.rosters, save = { command ->
                model.command(command, snapshot.revision) {
                    model.scoringTaskSource = model.openedGame ?: game
                    sourceRevision = (model.openedGame ?: game).revision
                }
            })
            "violation" -> ViolationEditor(snapshot, model.busy, close, save)
            "illegal" -> IllegalEditor(snapshot, model.busy, close, save)
            "finish" -> FinishGameTask(snapshot, model.busy, close, save)
            "clock" -> ClockEditor(game, model.busy, close) { model.command(it, done = close) }
            "review" -> AdvancedPanel(game, model, close, initialPage = "review", openHistory = ::openReviewHistory)
            "advanced" -> AdvancedPanel(game, model, close, openHistory = ::openReviewHistory)
            "poster" -> GamePosterScreen(game, close)
            "appearance-exports" -> FormPage("选择打席", false, true, "close-appearance-exports", "完成", close, close) {
                AppearanceProjection.build(game).forEach { appearance ->
                    val batter = (game.away.players + game.home.players).firstOrNull { it.id == appearance.batterID }
                    CardBlock {
                        Text("${if (appearance.isTop) "客队" else "主队"}第 ${appearance.sequence} 打席 · ${appearance.inning}局${if (appearance.isTop) "上" else "下"}", fontWeight = FontWeight.Bold)
                        Text(batter?.let { "#${it.number} ${it.name}" } ?: "打者未记录")
                        Text(appearance.events.lastOrNull()?.text ?: "打席进行中", fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ReportShareButton("详细 PDF", "export-appearance-detail-${appearance.id}") { context -> ReportExport.game(context, game, true, appearanceID = appearance.id) }
                            ReportShareButton("文字 PDF", "export-appearance-text-${appearance.id}") { context -> ReportExport.game(context, game, true, textOnly = true, appearanceID = appearance.id) }
                        }
                    }
                }
            }
            "performance" -> PerformanceSheet(game, model.games, close)
            "history" -> HistoryEditor(game, model, close)
            }
        }
    }
    }
    }
    if (host != null) host(controls, finishActions, task, inlineTask && panel == "play", panel.isNotEmpty())
    else { controls(); finishActions(); task() }
}

@Composable
internal fun Choices(
    label: String,
    values: Map<String, String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Text(
        label,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (values.size <= 4) {
        val columns = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f && values.size > 2) 2 else values.size
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f))) {
            values.entries.toList().chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(3.dp)) {
                    row.forEach { (key, title) ->
                        Box(Modifier.weight(1f).heightIn(min = 38.dp).clip(RoundedCornerShape(7.dp))
                            .background(if(selected == key) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .toggleable(value = selected == key, role = Role.RadioButton, onValueChange = { onSelect(key) }).testTag("choice-$label-$key"), contentAlignment = Alignment.Center) {
                            Text(title, fontSize = 12.sp, fontWeight = if(selected == key) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                color = if(selected == key) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 6.dp))
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        values.forEach { (key, title) ->
            FilterChip(selected == key, { onSelect(key) }, modifier = Modifier.testTag("choice-$label-$key"), label = { Text(title, fontSize = 12.sp) })
        }
    }

}

@Composable
internal fun PlayerChoice(
    label: String,
    players: List<Player>,
    selected: String?,
    change: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(
                { expanded = true },
                modifier = Modifier.testTag("player-choice-$label"),
                enabled = players.isNotEmpty(),
             shape = RoundedCornerShape(14.dp)) {
                val p = players.firstOrNull { it.id == selected }
                Text(
                    p?.let { "#${it.number} ${it.name}" }
                        ?: if (players.isEmpty()) "没有可用球员" else "选择球员"
                )
            }
            DropdownMenu(
                expanded,
                { expanded = false },
                modifier =
                    Modifier.heightIn(max = 360.dp).semantics { testTagsAsResourceId = true },
            ) {
                players.forEach { p ->
                    DropdownMenuItem(
                        text = { Text("#${p.number} ${p.name}") },
                        modifier = Modifier.testTag("player-option-${p.id}"),
                        onClick = {
                            change(p.id)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ClockEditor(game: Game, busy: Boolean, dismiss: () -> Unit, save: (Command) -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(game.id) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val seconds =
        if (game.clockDisplayMode == "remaining" && game.rules.timeLimitMinutes != null)
            (game.remainingTime(now) ?: 0) / 1000
        else game.elapsed(now) / 1000
    FormPage("比赛计时", busy, false, "unused", "", dismiss, {}) {
        Text(
            "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60),
            fontSize = 40.sp,
            fontWeight = FontWeight.Bold,
        )
        if (game.rules.timeLimitMinutes != null)
            Choices(
                "计时显示",
                mapOf("elapsed" to "已用时间", "remaining" to "剩余时间"),
                game.clockDisplayMode,
            ) {
                if (it != game.clockDisplayMode) save(Command("clock", text = "display"))
            }
        Text(if (game.clockRunningSince != null) "计时中" else "计时暂停")
        Text(game.rules.timeLimitMinutes?.let { "比赛时间限制 $it 分钟" } ?: "本场按局数进行")
        Button(
            { save(Command("clock", text = if (game.clockHasStarted) "resume" else "start")) },
            enabled = !game.isFinal && !game.isScheduled && game.clockRunningSince == null && !busy,
         shape = RoundedCornerShape(15.dp)) {
            Text(if (game.clockHasStarted) "继续计时" else "Play Ball")
        }
        OutlinedButton(
            { save(Command("clock", text = "pause")) },
            enabled = game.clockRunningSince != null && !busy,
         shape = RoundedCornerShape(14.dp)) {
            Text("暂停计时")
        }
    }
}

@Composable
private fun IllegalEditor(game: Game, busy: Boolean, dismiss: () -> Unit, save: (Command) -> Unit) {
    var thrown by rememberSaveable { mutableStateOf(true) }
    var penalty by rememberSaveable { mutableStateOf(true) }
    var result by rememberSaveable { mutableStateOf("ball") }
    var editingPlay by rememberSaveable { mutableStateOf(false) }
    if (editingPlay)
        PlayEditor(game, busy, { editingPlay = false }) {
            save(it.copy(kind = "illegal", wasThrown = thrown, penaltyApplied = penalty))
        }
    else
        FormPage(
            "Illegal 宣告",
            busy,
            result != "play" && (thrown || result in listOf("ball","none")),
            "save-illegal",
            "记录",
            dismiss,
            {
                save(
                    Command(
                        "illegal",
                        pitch = PitchAction.entries.firstOrNull { it.name == result },
                        wasThrown = thrown,
                        penaltyApplied = penalty,
                    )
                )
            },
        ) {
            Choices(
                "是否实际投出",
                mapOf("yes" to "实际投出", "no" to "未实际投出"),
                if (thrown) "yes" else "no",
            ) {
                thrown = it == "yes"
                if(!thrown&&result !in listOf("ball","none"))result="ball"
            }
            Choices(
                "罚则",
                mapOf("yes" to "罚则适用", "no" to "未适用，按最终结果"),
                if (penalty) "yes" else "no",
            ) {
                penalty = it == "yes"
            }
            Choices(
                "裁判最终结果",
                mapOf(
                    "ball" to "坏球",
                    "calledStrike" to "好球 · 看",
                    "swingingStrike" to "挥空",
                    "foul" to "界外",
                    "none" to "No Pitch",
                    "play" to "击球结果",
                ).filterKeys{thrown||it in listOf("ball","none")},
                result,
            ) {
                result = it
            }
            if (result == "play") Button({ editingPlay = true }, shape = RoundedCornerShape(15.dp)) { Text("记录击球与跑者") }
        }
}

@Composable
private fun ViolationEditor(
    game: Game,
    busy: Boolean,
    dismiss: () -> Unit,
    save: (Command) -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf("batterInterference") }
    var ballStatus by rememberSaveable { mutableStateOf(ScoringOptions.defaultViolationBallStatus(kind)) }
    var previous by rememberSaveable { mutableStateOf("notApplicable") }
    var plate by rememberSaveable { mutableStateOf("continueAtBat") }
    var credit by rememberSaveable { mutableStateOf("none") }
    var counts by rememberSaveable { mutableStateOf(false) }
    var final by rememberSaveable { mutableStateOf(true) }
    var rbi by rememberSaveable { mutableStateOf("0") }
    var earned by rememberSaveable { mutableStateOf("0") }
    var errorID by rememberSaveable { mutableStateOf("") }
    val base =
        remember(previous) {
            if (previous == "cancel" && game.cursor > 0)
                MatchEngine.stateBefore(game, game.cursor - 1)
            else game
        }
    var dsJson by
        rememberSaveable(previous, plate) {
            mutableStateOf(
                GameJson.encodeToString(
                    when (plate) {
                        "batterFirst" -> MatchEngine.forced(base)
                        "batterOut" ->
                            base.bases.mapIndexedNotNull { i, p ->
                                p?.let { Decision(it, i + 1, 0) }
                            } + Decision(base.batter.id, 0, -1)
                        else ->
                            base.bases.mapIndexedNotNull { i, p ->
                                p?.let { Decision(it, i + 1, 0) }
                            }
                    }
                )
            )
        }
    val options =
        ScoringOptions.violations.filterKeys {
            game.rules.mode != GameMode.coachPitch ||
                it !in listOf("balk", "quickPitch", "illegalPitch", "foreignSubstance")
        }
    FormPage(
        "裁判判罚",
        busy,
        rbi.toIntOrNull() != null && earned.toIntOrNull() != null,
        "save-violation",
        "记录",
        dismiss,
        {
            save(
                Command(
                    "adjudication",
                    runnerKind = kind,
                    decisions = GameJson.decodeFromString(dsJson),
                    adjudication =
                        Ruling(
                            ballStatus = ballStatus,
                            previousPlay = previous,
                            plateAppearance = plate,
                            countsAsAtBat = counts,
                            isFinal = final,
                            battingCredit = credit,
                            runsBattedIn = rbi.toInt(),
                            earnedRuns = earned.toInt(),
                            errorPlayerID = errorID.takeIf { it.isNotBlank() },
                        ),
                )
            )
        },
    ) {
        Choices("判罚", options, kind) {
            kind = it
            ballStatus = ScoringOptions.defaultViolationBallStatus(it)
        }
        OutlinedButton({ save(Command("violation", runnerKind = kind)) }, shape = RoundedCornerShape(14.dp)) { Text("记录默认判罚") }
        HorizontalDivider()
        Text("最终宣判", fontWeight = FontWeight.Bold)
        Choices("球状态", ScoringOptions.adjudicationBallStatuses, ballStatus) { ballStatus = it }
        Choices(
            "前一结果",
            mapOf("notApplicable" to "不适用", "keep" to "保留", "cancel" to "取消前一结果")
                .filterKeys { it != "cancel" || game.cursor > 0 },
            previous,
        ) {
            previous = it
        }
        Choices(
            "打席",
            mapOf("continueAtBat" to "继续打击", "batterOut" to "打者出局", "batterFirst" to "打者上垒"),
            plate,
        ) {
            plate = it
        }
        ProductRunnerDecisions(base, GameJson.decodeFromString(dsJson), false) {
            dsJson = GameJson.encodeToString(it(GameJson.decodeFromString(dsJson)))
        }
        Choices(
            "打击统计责任",
            mapOf(
                "none" to "不另记结果",
                "single" to "一垒安打",
                "double" to "二垒安打",
                "triple" to "三垒安打",
                "homeRun" to "本垒打",
                "sacrifice" to "牺牲",
                "reachedOnError" to "失误上垒",
                "fieldersChoice" to "野手选择",
            ),
            credit,
        ) {
            credit = it
        }
        Row {
            Checkbox(counts, { counts = it })
            Text("计入打数", Modifier.padding(top = 13.dp))
        }
        if (credit == "reachedOnError")
            PlayerChoice(
                "失误责任人",
                base.fieldingTeam.players.filter { it.id in base.fieldingPositions.values },
                errorID,
            ) {
                errorID = it
            }
        OutlinedTextField(rbi, { rbi = it }, label = { Text("本次打点") }, singleLine = true)
        OutlinedTextField(earned, { earned = it }, label = { Text("本次自责分") }, singleLine = true)
        Row {
            Checkbox(final, { final = it })
            Text("裁判已最终确认", Modifier.padding(top = 13.dp))
        }
    }
}

private fun historyTitle(command: Command) = History.title(command)

@Composable
private fun HistoryEditor(game: Game, model: ScorekeeperViewModel, dismiss: () -> Unit, initialEventID: String? = null) {
    var screen by rememberSaveable(game.id) { mutableStateOf("list") }
    var selected by rememberSaveable(game.id) { mutableIntStateOf(0) }
    var discard by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var openedInitial by rememberSaveable(game.id, initialEventID) { mutableStateOf(false) }
    var half by rememberSaveable(game.id) { mutableStateOf("all") }
    val timelineState = rememberLazyListState()
    val draftState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(game.id) { model.loadHistoryDraft(game) }
    val draft = model.historyDraft?.takeIf { it.gameID == game.id }
    val record = draft?.records?.getOrNull(selected)
    val needsBefore = screen in setOf("detail", "edit", "responsibility", "insert",
        "insert-pitch", "insert-play", "insert-runner", "insert-situation", "insert-sub")
    val beforeState = remember(game.revision, draft?.records, draft?.checkpoint, selected, needsBefore) {
        mutableStateOf<Result<Game>?>(null)
    }
    LaunchedEffect(beforeState) {
        if (draft != null && needsBefore) {
            beforeState.value = withContext(Dispatchers.Default) { runCatching { History.stateBefore(game, draft, selected) } }
        }
    }
    val beforeResult by beforeState
    val before = beforeResult?.getOrNull()
    val needsPreview = screen == "draft"
    val previewState = remember(game.revision, draft?.records, draft?.checkpoint, needsPreview) {
        mutableStateOf<CorrectionPreview?>(null)
    }
    LaunchedEffect(previewState) {
        if (draft != null && needsPreview) {
            previewState.value = withContext(Dispatchers.Default) { History.preview(game, draft) }
        }
    }
    val preview by previewState
    fun update(value: CorrectionDraft) {
        model.updateHistoryDraft(value)
    }
    fun changeRecord(value: RecordedCommand) {
        val d = draft ?: return
        update(d.copy(records = d.records.toMutableList().apply { set(selected, value) }))
    }
    fun start(eventID: String, openEditor: Boolean = false) {
        if (preparing) return
        preparing = true
        issue = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    runCatching {
                        val existing = draft ?: History.draft(game)
                        val index = existing.records.indexOfFirst { it.id == eventID }
                        require(index >= 0) { "草稿中未找到这条原记录，请先核对草稿" }
                        existing to index
                    }
                }
                result.onSuccess { (existing, index) ->
                    if (draft == null) update(existing)
                    selected = index
                    val entry = game.entries.firstOrNull { it.id == eventID }
                    screen = when {
                        !openEditor -> "detail"
                        entry?.needsEarnedRunReview == true && !entry.requiresHistoryReview &&
                            existing.records[index].command.outcome !in setOf(Outcome.pending, Outcome.pendingOut, Outcome.other) ->
                            "responsibility"
                        else -> "edit"
                    }
                }.onFailure { issue = it.message ?: "无法重放此条历史记录" }
            } finally {
                preparing = false
            }
        }
    }
    LaunchedEffect(game.id, initialEventID, model.historyDraftLoadedFor) {
        if (initialEventID != null && !openedInitial && model.historyDraftLoadedFor == game.id) {
            openedInitial = true
            start(initialEventID, openEditor = true)
        }
    }
    fun amend(command: Command) {
        val r = record ?: return
        changeRecord(r.copy(command = command.copy(at = r.command.at), edited = true))
        screen = "draft"
    }
    fun insert(command: Command) {
        val d = draft ?: return
        update(History.insert(game, d, selected, command))
        screen = "draft"
    }
    if (discard)
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text("放弃纠错草稿？") },
            text = { Text("比赛正式记录不会改变。") },
            confirmButton = {
                TextButton({
                    model.discardHistoryDraft {
                        screen = "list"
                        discard = false
                    }
                }) {
                    Text("放弃草稿")
                }
            },
            dismissButton = { TextButton({ discard = false }) { Text("继续核对") } },
        )
    if (screen in setOf("edit", "responsibility") && before == null) {
        ProductPage("更正记录", onBack = { screen = "detail" }) {
            Text(beforeResult?.exceptionOrNull()?.message ?: "正在核对当时局面…")
        }
        return
    }
    if (screen == "edit" && record != null && before != null) {
        when (record.command.kind) {
            "play" -> PlayEditor(before, model.busy, { screen = "detail" }, record.command, save = ::amend)
            "runner" ->
                ProductRunnerEditor(before, model.busy, { screen = "detail" }, record.command, save = ::amend)
            "pitch" ->
                HistoryPitchEditor(before, record.command, model.busy, { screen = "detail" }, ::amend)
            "droppedThirdStrike" ->
                ThirdStrikeEditor(before, model.busy, { screen = "detail" }, record.command, ::amend)
            "pitcher",
            "batter",
            "pinchRunner",
            "fielder",
            "doubleSwitch" -> HistorySubstitutionEditor(before, record, model.busy, { screen = "detail" }, ::amend)
            "position" -> ParitySubstitutionEditor(before, model.busy, { screen = "detail" }, save = ::amend)
            else ->
                FormPage("更正记录", model.busy, false, "unused", "", { screen = "detail" }, {}) {
                    Text("可在草稿中删除此操作，或在前后补记并核对重放结果。")
                }
        }
        return
    }
    if (screen == "responsibility" && record != null && before != null) {
        // A changed earlier event may transfer responsibility to another pitcher. Do not
        // constrain a revised draft to the owners in the old, committed record.
        val unchanged = draft?.records?.take(selected + 1) == game.journal.take(selected + 1)
        val pending = if (unchanged) game.entries.firstOrNull { it.id == record.id && it.needsEarnedRunReview } else null
        HistoryResponsibilityEditor(before, record, pending, game.appleSourceID != null, model.busy, { screen = "detail" }) {
            changeRecord(it)
            screen = "draft"
        }
        return
    }
    if (screen.startsWith("insert-") && draft != null && before != null) {
        when (screen) {
            "insert-pitch" ->
                HistoryPitchEditor(
                    before, Command("pitch", pitch = PitchAction.ball),
                    model.busy,
                    { screen = "insert" },
                    ::insert,
                )
            "insert-play" -> PlayEditor(before, model.busy, { screen = "insert" }, save = ::insert)
            "insert-runner" ->
                ProductRunnerEditor(before, model.busy, { screen = "insert" }, save = ::insert)
            "insert-situation" ->
                ManualSituationEditor(before, model.busy, { screen = "insert" }, ::insert)
            "insert-sub" -> ParitySubstitutionEditor(before, model.busy, { screen = "insert" }, save = ::insert)
        }
        return
    }
    if (screen.startsWith("insert-") && before == null) {
        ProductPage("补记操作", onBack = { screen = "insert" }) {
            Text(beforeResult?.exceptionOrNull()?.message ?: "正在核对当时局面…")
        }
        return
    }
    if (screen == "insert" && draft != null) {
        FormPage("补记操作", model.busy, false, "unused", "", { screen = "draft" }, {}) {
            Text("补在第 ${selected+1} 条之前；保存前会核对之后每条记录的局次、棒次和跑者。")
            if (before == null) Text(beforeResult?.exceptionOrNull()?.message ?: "正在核对当时局面…")
            else {
                TextButton({ screen = "insert-situation" }, Modifier.testTag("insert-situation")) {
                    Text("补正历史局面")
                }
                TextButton({ screen = "insert-sub" }, Modifier.testTag("insert-substitution")) {
                    Text("换人／换投／守位")
                }
                TextButton({ screen = "insert-pitch" }, Modifier.testTag("insert-pitch")) {
                    Text("漏记投球")
                }
                TextButton({ screen = "insert-play" }, Modifier.testTag("insert-play")) {
                    Text("漏记击球")
                }
                TextButton(
                    { screen = "insert-runner" },
                    enabled = before.bases.any { it != null },
                ) {
                    Text("漏记跑垒")
                }
            }
        }
        return
    }
    if (screen == "detail" && record != null) {
        FormPage(
            "历史纠错",
            model.busy,
            before != null,
            "edit-correction",
            "编辑",
            { screen = "draft" },
            { screen = "edit" },
        ) {
            Text(
                "第 ${selected+1} 条 · ${historyTitle(record.command)}",
                fontWeight = FontWeight.Bold,
            )
            record.context?.let {
                Text(
                    "${it.inning}局${if(it.isTop)"上"else"下"} · 第 ${it.batterIndex+1} 棒",
                    fontSize = 12.sp,
                )
            }
            OutlinedTextField(
                draft.reason,
                { update(draft.copy(reason = it)) },
                label = { Text("纠错原因") },
                modifier = Modifier.fillMaxWidth().testTag("correction-reason"),
            )
            Text("先在草稿中修改，再预览比分和统计变化。", fontSize = 12.sp)
            TextButton({ screen = "insert" }, Modifier.testTag("insert-before")) {
                Text("在此记录之前补记")
            }
            TextButton({
                selected++
                screen = "insert"
            }) {
                Text("在此记录之后补记")
            }
            if (game.appleSourceID == null || record.command.kind in setOf("play", "pitch", "runner", "droppedThirdStrike") ||
                record.command.kind == "adjudication" && record.command.earnedRunVersion == 1)
                TextButton({ screen = "responsibility" }, enabled = before != null,
                modifier = Modifier.testTag("review-statistics")) {
                Text(if (game.appleSourceID == null) "补记失误／复核统计责任" else "复核打点与自责分")
            }
            TextButton(
                {
                    changeRecord(record.copy(acceptContext = true, edited = true))
                    screen = "draft"
                },
                Modifier.testTag("accept-history-context"),
                enabled = before != null,
            ) {
                Text("确认此记录归属重放后的局次与棒次")
            }
            TextButton(
                {
                    update(
                        draft.copy(records = draft.records.filterIndexed { i, _ -> i != selected })
                    )
                    screen = "draft"
                },
                Modifier.testTag("delete-correction"),
            ) {
                Text(if (record.command.kind == "doubleSwitch") "撤掉整条误记换人" else "从草稿删除此操作")
            }
        }
        return
    }
    if (screen != "list" && draft != null) {
        val result = preview
        ProductPage(
            "更正预览", model.busy, { screen = "list" }, backLabel = "取消",
            actionEnabled = result?.canSave == true && result.changes.isNotEmpty() && draft.reason.isNotBlank(),
            actionTag = "save-history-correction", actionLabel = "保存更正",
            onAction = { model.saveHistoryCorrection(draft) { screen = "list" } },
            scrollableContent = false,
        ) {
            LazyColumn(state = draftState, modifier = Modifier.weight(1f).fillMaxWidth().testTag("product-page-scroll"),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item("draft-header") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            draft.reason,
                            { update(draft.copy(reason = it)) },
                            label = { Text("更正原因") },
                            modifier = Modifier.fillMaxWidth().testTag("correction-reason"),
                        )
                        Text(
                            if (game.practice) "练习草稿仅保留在本次练习"
                            else if (game.appleSourceID != null) "本次可更正一条 iOS 记录，保存前仅在当前页面保留"
                            else if (model.historyDraftSaved) "草稿已保存在本机" else "正在保存草稿…",
                            Modifier.testTag("history-draft-status"),
                            fontSize = 12.sp,
                        )
                        Text("原比赛 ${game.awayRuns}:${game.homeRuns}", fontWeight = FontWeight.Bold)
                        if (result == null) Text("正在重放核对…")
                        else if (result.conflict != null) {
                            Text(
                                result.conflict.orEmpty(),
                                Modifier.testTag("history-conflict"),
                                color = MaterialTheme.colorScheme.error,
                            )
                            result.conflictID?.let { id ->
                                TextButton({
                                    selected = draft.records.indexOfFirst { it.id == id }
                                    screen = "detail"
                                }) {
                                    Text("核对冲突记录")
                                }
                            }
                        } else {
                            val next = result.game!!
                            Text(
                                "更正后 ${next.awayRuns}:${next.homeRuns}",
                                Modifier.testTag("history-preview-score"),
                                fontWeight = FontWeight.Bold,
                            )
                            if (next.statisticsIncomplete)
                                Text("统计责任待确认，统计可能不完整。", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (result?.canSave == true) items(result.changes) { Text(it, fontSize = 12.sp) }
                itemsIndexed(draft.records, key = { _, record -> "draft-${record.id}" }) { i, r ->
                    CardBlock {
                        Text(
                            "${i+1}. ${historyTitle(r.command)}${if(r.inserted)" · 补记"else if(r.edited)" · 更正"else""}"
                        )
                        TextButton(
                            {
                                selected = i
                                screen = "detail"
                            },
                            Modifier.testTag("draft-record-$i"),
                        ) {
                            Text("核对／编辑")
                        }
                    }
                }
                item("add-history-record") {
                    TextButton(
                        {
                            selected = draft.records.size
                            screen = "insert"
                        },
                        Modifier.testTag("history-append"),
                    ) {
                        Text("在末尾补记")
                    }
                }
                item("discard-history") {
                    TextButton({ discard = true }, Modifier.testTag("discard-history-draft")) {
                        Text("放弃纠错草稿")
                    }
                }
            }
        }
        return
    }
    ProductPage("完整记录", model.busy, dismiss, backLabel = "取消", scrollableContent = false) {
        val halfOptions = remember(game.entries) {
            linkedMapOf("all" to "全部局次").apply {
                game.entries.map { it.historyHalfKey() }.distinct().forEach { key ->
                    val (inning, side) = key.split('-')
                    put(key, "${inning}局${if (side == "top") "上" else "下"}")
                }
            }
        }
        val committedIndex = remember(game.journal, game.cursor) {
            game.journal.take(game.cursor).mapIndexed { index, event -> event.id to index }.toMap()
        }
        val draftIDs = remember(draft?.records) { draft?.records.orEmpty().map { it.id }.toSet() }
        val activeHalf = if (half in halfOptions) half else "all"
        val visibleEvents = remember(game.entries, activeHalf) {
            game.entries.asReversed().filter { activeHalf == "all" || it.historyHalfKey() == activeHalf }
        }
        ProductMenuPicker("局次", activeHalf, halfOptions, tag = "history-half-filter", enabled = !preparing && !model.busy) { choice ->
            if (activeHalf != choice) {
                half = choice
                scope.launch { timelineState.scrollToItem(0) }
            }
        }
        LazyColumn(state = timelineState, modifier = Modifier.weight(1f).fillMaxWidth().testTag("product-page-scroll"),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("timeline-header") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (model.historyDraftLoadedFor != game.id) Text("正在读取纠错草稿…")
                    else if (preparing) Text("正在重放历史…")
                    else if (draft != null)
                        TextButton({ screen = "draft" }, Modifier.testTag("resume-history-draft")) {
                            Text("继续上次纠错草稿")
                        }
                    if (game.incompletePrefix || game.statisticsIncomplete) Text("部分历史过程或统计责任不完整，请核对记录。")
                    issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (visibleEvents.isEmpty()) Text("这个范围没有比赛记录")
                }
            }
            items(visibleEvents, key = { "event-${it.id}" }) { entry ->
                CardBlock {
                    Text(
                        "${entry.inning}局${if(entry.isTop)"上"else"下"} · ${entry.notation}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(entry.text, fontWeight = FontWeight.SemiBold)
                    if (entry.needsEarnedRunReview) Text(entry.reviewNote.orEmpty(), fontSize = 12.sp, color = ProductAmber)
                    entry.observation?.let { o ->
                        Text(
                            "${ScoringOptions.ballTypes[o.type]} · ${o.region?.let{ScoringOptions.regions[it]}?:if(o.precision=="point")"已记录落点"else"没有看清"}",
                            fontSize = 12.sp,
                        )
                    }
                    entry.observation?.fielding?.let { f ->
                        Text(
                            "路线 ${f.route.joinToString(" → "){pos->entry.participants.firstOrNull{it.position==pos}?.let{"$pos ${it.name}"}?:pos.toString()}}",
                            fontSize = 12.sp,
                        )
                    }
                    val index = committedIndex[entry.id]
                    val existsInDraft = draft == null || entry.id in draftIDs
                    if (index != null)
                        TextButton(
                            { start(entry.id) },
                            enabled =
                                existsInDraft && !preparing &&
                                    model.historyDraftLoadedFor == game.id &&
                                    !model.busy,
                            modifier = Modifier.testTag("correct-record-$index"),
                        ) {
                            Text(if (!existsInDraft) "草稿已删除此记录" else "纠错／补充本球")
                        }
                }
            }
            if (game.historyRevisions.isNotEmpty()) {
                item("revision-heading") { Text("更正历史", fontWeight = FontWeight.Bold) }
                items(game.historyRevisions.asReversed(), key = { "revision-${it.id}" }) { revision ->
                    CardBlock {
                        Text(revision.reason, fontWeight = FontWeight.SemiBold)
                        Text(
                            java.time.Instant.ofEpochMilli(revision.at)
                                .atZone(java.time.ZoneId.systemDefault())
                                .format(
                                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                                ),
                            fontSize = 12.sp,
                        )
                        revision.summary.forEach { Text(it, fontSize = 12.sp) }
                    }
                }
                item("revert-history") { TextButton(
                    {
                        update(History.revertingDraft(game))
                        screen = "draft"
                    },
                    enabled = draft == null && !model.busy,
                    modifier = Modifier.testTag("revert-latest-correction"),
                ) {
                    Text("撤回最近一次更正")
                } }
            } else items(game.correctionRevisions) { Text(it, fontSize = 12.sp) }
        }
    }
}

private fun PitchEntry.historyHalfKey(): String = "$inning-${if (isTop) "top" else "bottom"}"

@Composable
private fun HistoryPitchEditor(
    game: Game,
    initial: Command,
    busy: Boolean,
    dismiss: () -> Unit,
    save: (Command) -> Unit,
) {
    var pitch by rememberSaveable { mutableStateOf(initial.pitch?.name ?: PitchAction.ball.name) }
    var extra by rememberSaveable { mutableStateOf(initial.playRuling?.pitchCase != null) }
    if (extra) {
        FourthBallEditor(game, busy, { extra = false }, initial, save)
        return
    }
    FormPage(
        "投球纠错",
        busy,
        true,
        "save-correction",
        "加入草稿",
        dismiss,
        { save(initial.copy(pitch = PitchAction.valueOf(pitch),
            playRuling = initial.playRuling.takeIf { pitch == PitchAction.ball.name })) },
    ) {
        Choices("投球结果", PitchAction.entries.associate { it.name to it.title }, pitch) { pitch = it }
        if (game.balls == 3 && game.rules.mode == GameMode.standard && pitch == PitchAction.ball.name) {
            ProductAuxiliaryAction("第四坏球漏接", "edit-fourth-ball") { extra = true }
        } else if (initial.playRuling?.pitchCase != null) {
            Text("改为其他投球将同时取消原保送和额外进垒。", fontSize = 13.sp)
        }
    }
}

@Composable
private fun HistoryResponsibilityEditor(
    before: Game,
    record: RecordedCommand,
    pending: PitchEntry?,
    fromApple: Boolean,
    busy: Boolean,
    dismiss: () -> Unit,
    save: (RecordedCommand) -> Unit,
) {
    var creditJSON by rememberSaveable {
        mutableStateOf(GameJson.encodeToString(record.additionalErrors))
    }
    val credits = remember(creditJSON) { GameJson.decodeFromString<List<ErrorCredit>>(creditJSON) }
    var reviewed by rememberSaveable { mutableStateOf(record.statisticsRuling != null || pending != null || fromApple) }
    var showErrors by rememberSaveable { mutableStateOf(pending == null) }
    val runs = pending?.earnedReviewPitchers.orEmpty()
    val split = record.command.adjudication?.takeIf { pending?.needsSplitEarnedReview == true }
    val requiredTotal = split?.earnedRuns
    var rbi by rememberSaveable {
        mutableStateOf((record.statisticsRuling?.runsBattedIn ?: split?.runsBattedIn?.coerceAtMost(runs.values.sum()))?.toString().orEmpty())
    }
    val limits = pending?.earnedReviewLimits.orEmpty()
    var earnedJSON by rememberSaveable {
        val initial = record.statisticsRuling?.earnedRuns.orEmpty().mapValues { it.value.toString() }
        val automatic = limits.filterValues { it == 0 }.mapValues { "0" }
        val defaults = if (split == null) emptyMap() else limits.mapValues { "0" }
        mutableStateOf(GameJson.encodeToString(defaults + initial + automatic))
    }
    val earned = remember(earnedJSON) { GameJson.decodeFromString<Map<String, String>>(earnedJSON) }
    val valid = !reviewed || (
        rbi.toIntOrNull()?.let { it >= 0 && (runs.isEmpty() || it <= runs.values.sum()) } == true &&
            (requiredTotal == null || earned.values.sumOf { it.toIntOrNull() ?: 0 } == requiredTotal) &&
            earned.values.all { it.toIntOrNull()?.let { n -> n >= 0 } == true } &&
            limits.all { (id, maximum) -> earned[id]?.toIntOrNull()?.let { it in 0..maximum } == true }
        )
    FormPage(
        "失误与统计责任",
        busy,
        valid,
        "save-history-responsibility",
        "加入草稿",
        dismiss,
        {
            save(
                record.copy(
                    edited = true,
                    additionalErrors = credits,
                    statisticsRuling =
                        if (reviewed)
                            StatisticsRuling(
                                rbi.toInt(),
                                earned.mapValues { it.value.toInt() },
                                record.statisticsRuling?.unearnedRunnerIDs ?: emptySet(),
                            )
                        else null,
                )
            )
        },
    ) {
        if (pending != null) {
            Text(pending.text, fontWeight = FontWeight.SemiBold)
            Text(pending.reviewNote.orEmpty(), fontSize = 13.sp)
            requiredTotal?.let { Text("本球共 $it 分自责分，请逐投手填写，未分配的投手填 0。", fontSize = 13.sp) }
        }
        if (fromApple) {
            Text("本次复核会随原比赛记录一同保存。", fontSize = 12.sp)
        } else if (record.command.runnerErrorResponsibility != null || record.command.followUps.any { it.kind.isError } ||
            record.command.playRuling?.battingError != null || record.command.playRuling?.pitchErrorPosition != null) {
            Text("这球已计入球队失误。修改责任人请返回后选择「编辑」。", fontSize = 12.sp)
        } else if (!showErrors) {
            ProductAuxiliaryAction("需要补记失误", "show-review-errors") { showErrors = true }
        } else {
            Text("补记失误不会增加打席或投球，责任未确认时标记统计可能不完整。", fontSize = 12.sp)
            before.fieldingTeam.players
                .filter { it.id in before.fieldingPositions.values }
                .forEach { player ->
                    val count = credits.firstOrNull { it.playerID == player.id }?.count ?: 0
                    Choices(
                        "${player.name} #${player.number}",
                        (0..9).associate { it.toString() to if (it == 0) "无" else "$it 次" },
                        count.toString(),
                    ) { value ->
                        val n = value.toInt()
                        creditJSON =
                            GameJson.encodeToString(
                                credits.filter { it.playerID != player.id } +
                                    if (n > 0) listOf(ErrorCredit(player.id, n)) else emptyList()
                            )
                    }
                }
        }
        if (pending == null) Row {
            Checkbox(reviewed, { reviewed = it })
            Text("人工确认本事件打点与投手责任", Modifier.padding(top = 13.dp))
        }
        if (reviewed) {
            if (runs.isNotEmpty()) Text("本球有效得分 ${runs.values.sum()} 分。逐人填写自责分，没有请填 0。", fontSize = 12.sp)
            OutlinedTextField(rbi, { rbi = it }, label = { Text("本事件打点") }, singleLine = true,
                modifier = Modifier.testTag("review-rbi"))
            before.fieldingTeam.players
                .filter { if (runs.isNotEmpty()) it.id in runs else it.id in before.pitching || it.id == before.pitcher.id }
                .forEach { p ->
                    val maximum = limits[p.id]
                    val label = if (maximum == null) "${p.name} 本事件自责分（留空沿用）"
                        else "${p.name} 失 ${runs[p.id]} 分 · 自责分 0 至 $maximum"
                    OutlinedTextField(
                        earned[p.id].orEmpty(),
                        {
                            earnedJSON =
                                GameJson.encodeToString(
                                    earned.toMutableMap().apply {
                                        if (it.isBlank()) remove(p.id) else put(p.id, it)
                                    }
                                )
                        },
                        label = { Text(label) }, readOnly = maximum == 0,
                        singleLine = true, modifier = Modifier.testTag("review-earned-${p.id}"),
                    )
                }
            Text("数值会按本事件实际有效得分和各投手失分校验。", fontSize = 12.sp)
        }
    }
}

/** Same hierarchy, colors and corner treatment as iOS ScoreActionButtonStyle. */
@Composable
private fun ScoreControl(label: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    warning: Boolean = false, filled: Boolean = false, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        !warning -> colors.primary
        colors.surface.luminance() < .4f -> Color(0xFFF5AC68)
        else -> Color(0xFF9F4C0D)
    }
    val shape = RoundedCornerShape(12.dp)
    val sizing = modifier.heightIn(min = 48.dp).testTag(tag)
    val padding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
    if (filled) Button(action, sizing, enabled = enabled, shape = shape, contentPadding = padding,
        colors = ButtonDefaults.buttonColors(containerColor = ProductGreen, contentColor = Color.White)) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    } else OutlinedButton(action, sizing, enabled = enabled, shape = shape, contentPadding = padding,
        border = BorderStroke(1.dp, tint.copy(alpha = if (enabled) .35f else .12f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = tint, containerColor = colors.surface)) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}


@Composable
private fun FinishGameTask(game: Game, busy: Boolean, close: () -> Unit, save: (Command) -> Unit) {
    var selected by rememberSaveable(game.id) { mutableStateOf<String?>(null) }
    val reasons = linkedMapOf("regulation" to "规定局数完成", "timeLimit" to "时间限制结束",
        "mercyRule" to "提前结束规则", "forfeit" to "弃权结束", "weather" to "天气或场地原因",
        "suspended" to "比赛中断", "scorerDecision" to "记录员结束记录")
    ProductPage("结束或中断比赛", busy, close, backLabel = "取消", modal = true) {
        CardBlock {
            Text("时间、球数和投手局数限制只负责提醒，请按现场裁判或赛事规定选择结束原因。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        reasons.forEach { (reason, label) ->
            ProductActionRow(label,
                if (reason == "suspended") "保存当前局面，比赛仍保留在正在进行中" else "冻结计时并保存为已结束比赛",
                Icons.Outlined.CheckCircle, "finish-$reason", enabled = !busy) { selected = reason }
        }
    }
    selected?.let { reason ->
        AlertDialog(modifier = Modifier.semantics { testTagsAsResourceId = true }, onDismissRequest = { if (!busy) selected = null },
            title = { Text(if (reason == "suspended") "确认中断比赛？" else "确认结束比赛？") },
            text = { Text("${game.away.shortName} ${game.awayRuns} : ${game.homeRuns} ${game.home.shortName}\n${reasons[reason]}") },
            confirmButton = { TextButton({ save(Command(if (reason == "suspended") "suspend" else "finish", text = reason)) },
                enabled = !busy, modifier = Modifier.testTag("confirm-finish-game")) { Text("确认保存") } },
            dismissButton = { TextButton({ selected = null }, enabled = !busy) { Text("取消") } })
    }
}
