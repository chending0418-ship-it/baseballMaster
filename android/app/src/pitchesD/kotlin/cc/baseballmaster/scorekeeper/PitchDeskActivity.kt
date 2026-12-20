package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.ui.semantics.testTagsAsResourceId
import cc.baseballmaster.core.*

class PitchDeskActivity : ComponentActivity() {
    private val model by viewModels<PitchDeskModel>()
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { BaseballTheme { DeskScreen(model) } }
    }
}

@Composable
private fun DeskScreen(model: PitchDeskModel) {
    val ui = model.ui
    BackHandler(ui.deciding) { model.cancel() }
    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            val scroll = rememberScrollState()
            LaunchedEffect(ui.desk, ui.panel, ui.editing, ui.proposed) { scroll.scrollTo(0) }
            Column(Modifier.widthIn(max = 680.dp).fillMaxSize().verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LessonHeader(model)
                val desk = ui.desk
                if (desk != null) {
                    val frame = desk.frame
                    PitchBoard("北岸", "海鹰", frame.awayRuns, frame.homeRuns, frame.inning, frame.top,
                        frame.balls, frame.strikes, frame.outs, frame.bases.map { it != 0 }, frame.final, frame.pitches)
                    if (!frame.final && frame.pending.isEmpty()) Runners(frame)
                    if (ui.error != null) Text(ui.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("desk-error"))
                    if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (ui.notice != null || (desk.canRedo && !ui.deciding)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(ui.notice.orEmpty(), Modifier.weight(1f).testTag("desk-notice"),
                                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            if (desk.canRedo && !ui.deciding) TextButton(model::redo, Modifier.testTag("desk-redo"),
                                enabled = !ui.busy) { Text("重做") }
                        }
                    }
                    when {
                        ui.proposed != null -> CorrectionReview(model, desk, ui.proposed)
                        ui.panel == PitchPanel.FOURTH -> WalkChoices(model)
                        ui.panel == PitchPanel.THIRD -> ThirdOutChoices(model)
                        ui.panel == PitchPanel.TIMING -> TimingChoices(model)
                        ui.panel == PitchPanel.RESULTS -> OtherPlays(model)
                        ui.editing -> PitchControls(model)
                        frame.final -> FinishedGame(model)
                        frame.pending.isNotEmpty() -> PendingGame(model)
                        else -> {
                            if (desk.steps.isNotEmpty()) LastPlay(model)
                            PitchControls(model)
                        }
                    }
                    PitchNote("仅供练习，不影响正式比赛。退出后不保存。", Modifier.align(Alignment.CenterHorizontally))
                } else if (ui.error != null) {
                    PitchCard("desk-failed") {
                        PitchHeading("无法载入练习")
                        PitchNote(ui.error)
                        DeskButton("重新载入", "desk-retry", true) { model.changeLesson(ui.lesson) }
                    }
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LessonHeader(model: PitchDeskModel) {
    val ui = model.ui
    var menu by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PitchHeading(ui.lesson.title)
        PitchMark(if (ui.editing) "当前局面" else "练习")
        Spacer(Modifier.weight(1f))
        if (ui.deciding) TextButton(model::cancel, Modifier.testTag("desk-cancel"), enabled = !ui.busy) { Text("取消") }
        else Box {
            TextButton({ menu = true }, Modifier.testTag("desk-menu"), enabled = !ui.busy) {
                Text("切换局面")
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (lesson in PitchLesson.entries) DropdownMenuItem(
                    text = { Text(lesson.title) },
                    onClick = { menu = false; model.changeLesson(lesson) },
                    trailingIcon = { if (lesson == ui.lesson) Icon(Icons.Default.Check, "当前局面") })
                HorizontalDivider()
                DropdownMenuItem(text = { Text("重新练习当前局面") }, onClick = { menu = false; reset = true })
            }
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false }, title = { Text("重新练习${ui.lesson.title}？") },
        text = { Text("此局面的投球和改判记录将清空，其他练习保持不变。") },
        confirmButton = { TextButton({ reset = false; model.changeLesson(ui.lesson, true) }) { Text("重新练习") } },
        dismissButton = { TextButton({ reset = false }) { Text("取消") } })
}

internal fun orderLabel(order: Int): String = when (order) {
    in 1..9 -> "${"一二三四五六七八九"[order - 1]}棒"
    0 -> "空"
    else -> "第 $order 棒"
}

@Composable
private fun Runners(frame: DeskFrame) {
    Row(Modifier.fillMaxWidth().testTag("desk-runners"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        PitchMark("打者 · 第 ${frame.batter} 棒", true)
        for (i in 0 until 3) {
            Text("${"一二三"[i]}垒 ${orderLabel(frame.bases[i])}", fontSize = 13.sp,
                color = if (frame.bases[i] > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DeskButton(label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag(tag), enabled = enabled, shape = pitchButtonShape) {
        Text(label, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

internal fun PitchDesk.reason(): String {
    val runs = frame.lastRuns
    val step = steps.last()
    val scored = if (runs > 0) "计入 $runs 分" else "没有得分"
    return when (step.action) {
        "fourthBallWP", "fourthBallPB" -> if (runs == 2 && previous?.bases?.all { it > 0 } == true)
            "三垒跑者因保送得分，二垒跑者趁${lastLabel}回本垒。" else "四坏保送，跑者趁${lastLabel}推进，$scored。"
        "ball" -> if (previous?.balls == 3) {
            if (runs == 1) "只计强迫进垒的 1 分，打者保送上一垒。" else "打者保送上一垒，$scored。"
        } else "本打席 ${frame.balls} 坏 ${frame.strikes} 好。"
        "timingTag" -> if (runs > 0) "触杀前已有 $runs 人踩到本垒，$scored。已换边。" else "触杀前无人踩到本垒。已换边。"
        "timingForce" -> "第三出局是封杀，本次得分不计。已换边。"
        "confirm" -> "局面已确认，可以继续记分。"
        "reopen" -> "终场已撤销，请核对比分和最后一球。"
        else -> when {
            previous?.top != frame.top -> "第三出局，已换边。"
            previous?.batter != frame.batter -> "$scored，下一位是第 ${frame.batter} 棒。"
            else -> "本打席 ${frame.balls} 坏 ${frame.strikes} 好。"
        }
    }
}

@Composable
private fun LastPlay(model: PitchDeskModel) {
    val desk = requireNotNull(model.ui.desk)
    PitchCard("desk-last") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val heading = when {
                desk.corrected -> "已改判 · ${desk.lastLabel}"
                desk.steps.last().action == "reopen" -> "比赛已重新开启"
                desk.steps.last().action == "confirm" -> "已确认局面"
                else -> "上一球 · ${desk.lastLabel}"
            }
            PitchHeading(heading, Modifier.weight(1f).testTag("desk-last-label"))
            if (desk.frame.lastRuns > 0) PitchMark("+${desk.frame.lastRuns} 分", true)
        }
        PitchNote(desk.reason())
        HistoryActions(model)
    }
}

@Composable
internal fun HistoryActions(model: PitchDeskModel) {
    val ui = model.ui
    val desk = requireNotNull(ui.desk)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (desk.canCorrect) OutlinedButton(model::correct, Modifier.weight(1f).heightIn(min = 48.dp).testTag("desk-correct"),
            enabled = !ui.busy, shape = pitchButtonShape) { Text("改判上一球") }
        if (desk.canUndo) OutlinedButton(model::undo, Modifier.weight(1f).heightIn(min = 48.dp).testTag("desk-undo"),
            enabled = !ui.busy, shape = pitchButtonShape) {
            Text(when {
                desk.corrected -> "撤销改判"
                desk.steps.last().action in listOf("confirm", "reopen") -> "撤回上一步"
                else -> "撤回上一球"
            })
        }
    }
}

@Composable
private fun PendingGame(model: PitchDeskModel) {
    val ui = model.ui
    val desk = requireNotNull(ui.desk)
    val frame = desk.frame
    val winner = when {
        frame.homeRuns > frame.awayRuns -> "海鹰"
        frame.awayRuns > frame.homeRuns -> "北岸"
        else -> null
    }
    val walkoff = frame.pending == "finish" && !frame.top && frame.homeRuns > frame.awayRuns && frame.lastRuns > 0
    val (heading, hint, action) = when (frame.pending) {
        "finish" -> Triple(if (walkoff && desk.steps.last().action in listOf("single","double","triple","homeRun")) "再见安打" else "比赛达到结束条件",
            if (walkoff) "末局下半，海鹰凭${desk.lastLabel}取得领先。核对比分后即可确认终场。"
            else if (winner != null) "$winner 领先。请核对比分后确认终场。" else "请核对双方比分后确认终场。", "确认终场")
        "extra" -> Triple("双方平分", "常规局已结束，可以进入延长赛。", "进入延长赛")
        else -> Triple("本半局待确认", "请核对比分和垒况，再结束本半局。", "确认结束半局")
    }
    PitchCard("desk-pending") {
        PitchHeading(heading)
        PitchNote(hint)
        DeskButton(action, "desk-confirm", !ui.busy) { model.submit("confirm") }
        HistoryActions(model)
    }
}

@Composable
private fun FinishedGame(model: PitchDeskModel) {
    val ui = model.ui
    val frame = requireNotNull(ui.desk).frame
    val winner = when {
        frame.homeRuns > frame.awayRuns -> "海鹰获胜"
        frame.awayRuns > frame.homeRuns -> "北岸获胜"
        else -> "双方战平"
    }
    PitchCard("desk-final") {
        PitchHeading(winner)
        PitchNote("终场比分已确认。如需继续记分，可重新开启比赛，已记的逐球记录会保留。")
        DeskButton("重新开启比赛", "desk-reopen", !ui.busy) { model.submit("reopen") }
    }
}
