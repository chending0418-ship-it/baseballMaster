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
import androidx.compose.runtime.saveable.rememberSaveable
import cc.baseballmaster.core.DeskFrame
import cc.baseballmaster.core.PitchDesk
import cc.baseballmaster.core.PitchLesson

private val everyday = listOf("ball", "calledStrike", "swingingStrike", "foul")
private val otherPlays = listOf("single", "double", "triple", "homeRun", "groundOut", "flyOut")

@Composable
private fun ChoiceRow(label: String, reason: String, suffix: String, tag: String, enabled: Boolean,
    selected: Boolean = false, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(pitchButtonShape).background(if (selected) colors.primaryContainer else colors.surface)
        .border(BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant), pitchButtonShape)
        .clickable(enabled && !selected, role = Role.Button, onClick = choose)
        .testTag(tag).heightIn(min = 66.dp).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            PitchNote(reason)
        }
        if (suffix.isNotBlank()) PitchMark(suffix, true)
        if (!selected) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            tint = colors.primary, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun PitchControls(model: PitchDeskModel) {
    val ui = model.ui
    val desk = requireNotNull(ui.desk)
    val frame = ui.inputFrame
    val timing = frame.timingPlay && ui.lesson == PitchLesson.timing
    PitchCard("desk-actions") {
        when {
            ui.editing -> {
                PitchHeading("改判上一球")
                PitchNote("原记录为${desk.lastLabel}。选择另一种结果，确认后才会改变记分。")
                PitchNote("投球前 · ${frame.baseLabel()} · ${frame.balls} 坏 ${frame.strikes} 好")
            }
            timing -> {
                PitchHeading("两出局，跑者冲本垒")
                PitchNote("第三出局的方式和先后顺序，决定哪些得分有效。")
            }
            ui.lesson == PitchLesson.walkoff && !frame.top && frame.homeRuns == frame.awayRuns -> {
                PitchHeading("末局平分，海鹰进攻")
                PitchNote("海鹰再得 1 分即可获胜。请按场上结果记分。")
            }
            else -> {
                PitchHeading(if (desk.steps.isEmpty()) "记录投球" else "记录下一球")
                if (frame.fourthBall) PitchNote("下一球若是坏球，请再确认保送后跑者如何进垒。")
            }
        }
        if (frame.timingPlay) {
            DeskButton("判定第三出局", "desk-third", !ui.busy) { model.panel(PitchPanel.THIRD) }
        }
        for (row in everyday.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                for (action in row) {
                    val color = when (action) {
                        "ball" -> ProductGreen
                        "foul" -> Color(0xFF183750)
                        else -> Color(0xFF924A1B)
                    }
                    Button({ model.pitch(action) }, Modifier.weight(1f).heightIn(min = 51.dp).testTag("desk-pitch-$action"),
                        enabled = !ui.busy, shape = pitchButtonShape, contentPadding = PaddingValues(horizontal = 4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White)) {
                        Text(pitchLabels.getValue(action), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            OutlinedButton({ model.submit("single") }, Modifier.weight(1f).heightIn(min = 49.dp).testTag("desk-pitch-single"),
                enabled = !ui.busy, shape = pitchButtonShape, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text("一垒安打", fontSize = 15.sp)
            }
            OutlinedButton({ model.panel(PitchPanel.RESULTS) }, Modifier.weight(1f).heightIn(min = 49.dp).testTag("desk-other"),
                enabled = !ui.busy, shape = pitchButtonShape, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text("更多结果", fontSize = 15.sp)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun OtherPlays(model: PitchDeskModel) {
    PitchCard("desk-results") {
        PitchHeading(if (model.ui.editing) "改判为其他结果" else "选择打席结果")
        for (row in otherPlays.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (action in row) OutlinedButton({ model.submit(action) },
                    Modifier.weight(1f).heightIn(min = 50.dp).testTag("desk-other-$action"),
                    shape = pitchButtonShape, enabled = !model.ui.busy) { Text(pitchLabels.getValue(action)) }
            }
        }
        DeskButton("触身球", "desk-other-hitByPitch", !model.ui.busy) { model.submit("hitByPitch") }
    }
}

private fun DeskFrame.baseLabel() = when (bases.count { it != 0 }) {
    0 -> "垒上无人"
    3 -> "满垒"
    else -> listOf("一","二","三").filterIndexed { index, _ -> bases[index] != 0 }.joinToString("、") + "垒有人"
}

private val DeskFrame.score get() = "$awayRuns : $homeRuns"

@Composable
internal fun CorrectionReview(model: PitchDeskModel, current: PitchDesk, proposed: PitchDesk) {
    val frame = proposed.frame
    PitchCard("desk-correction-review") {
        PitchHeading("将${current.lastLabel}改为${proposed.lastLabel}？")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceAround) {
            for ((label,value) in listOf("当前比分" to current.frame.score, "改判后" to frame.score)) {
                if (label == "改判后") Text("→", fontSize = 24.sp, color = MaterialTheme.colorScheme.primary)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PitchNote(label)
                    Text(value, fontWeight = FontWeight.Bold, fontSize = 26.sp,
                        color = if (label == "改判后") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        PitchNote(proposed.reason())
        val count = if (current.frame.pitches == frame.pitches) "仍记 ${frame.pitches} 球"
            else "投球数 ${current.frame.pitches} → ${frame.pitches}"
        PitchMark("改判后 · ${frame.baseLabel()} · $count", true)
        DeskButton("确认改判", "desk-confirm-correction", !model.ui.busy, model::confirmCorrection)
        OutlinedButton(model::reconsider, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("desk-reconsider"),
            enabled = !model.ui.busy, shape = pitchButtonShape) { Text("返回重选") }
    }
}

@Composable
internal fun WalkChoices(model: PitchDeskModel) {
    val ui = model.ui
    val desk = requireNotNull(ui.desk)
    PitchCard("desk-fourth") {
        PitchHeading(if (ui.editing) "改判第四坏球" else "第四坏球")
        PitchNote(if (ui.editing) "投球前 · ${ui.inputFrame.baseLabel()}。选择新结果后可核对比分，确认前保留原判。"
            else "打者保送。除强迫进垒外，跑者是否还趁漏球推进？")
        for ((action, projected) in ui.choices) {
            val current = ui.editing && action == desk.steps.last().action
            val scored = projected.lastRuns
            val reason = when {
                action == "ball" -> "只强迫进垒"
                action == "fourthBallWP" -> "捕手难以接住"
                action == "fourthBallPB" -> "应接住却漏球"
                else -> "跑者额外推进"
            }
            val title = if (action == "ball") "普通保送" else pitchLabels.getValue(action)
            ChoiceRow(if (current) "$title · 原判" else title, "$reason · ${projected.baseLabel()}",
                if (ui.editing) projected.score else if (scored > 0) "+$scored 分" else "不计分",
                "desk-choice-$action", !ui.busy, current) {
                model.submit(action)
            }
        }
        if (ui.editing) TextButton({ model.panel(PitchPanel.PLAY) }, Modifier.testTag("desk-other-correction"),
            enabled = !ui.busy) { Text("改判为其他投球") }
    }
}

@Composable
internal fun ThirdOutChoices(model: PitchDeskModel) {
    val ui = model.ui
    PitchCard("desk-out-type") {
        PitchHeading("第三出局是哪一种？")
        PitchNote("请确认原一垒跑者在哪里出局。")
        ChoiceRow("冲三垒时被触杀", "打者一垒安打，原一垒跑者已安全到过二垒。", "",
            "desk-tag", !ui.busy) { model.panel(PitchPanel.TIMING) }
        ChoiceRow("在二垒被封杀", "第三出局为封杀，先回本垒也不计分。", "0 分",
            "desk-force", !ui.busy) { model.submit("timingForce") }
    }
}

@Composable
internal fun TimingChoices(model: PitchDeskModel) {
    val ui = model.ui
    val frame = ui.inputFrame
    val origins = listOf(3, 2).filter { frame.bases[it - 1] != 0 }
    var early by rememberSaveable { mutableStateOf<List<Int>>(emptyList()) }
    var late by rememberSaveable { mutableStateOf<List<Int>>(emptyList()) }
    val complete = origins.all { it in early || it in late }
    val invalid = 2 in early && 3 in late
    PitchCard("desk-timing") {
        PitchHeading("触杀前，谁已踩到本垒？")
        PitchNote("${orderLabel(frame.bases[0])}冲三垒时被触杀，形成第三出局。只计触杀前已回本垒的跑者。")
        for (base in origins) {
            val name = orderLabel(frame.bases[base - 1])
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.Bold)
                    PitchNote(if (base == 3) "原三垒" else "原二垒")
                }
                for (first in listOf(true,false)) {
                    val chosen = if (first) base in early else base in late
                    val timing = if (first) "before" else "after"
                    val label = if (first) "已先到" else "未先到"
                    OutlinedButton({
                        early = if (first) (early + base).distinct() else early - base
                        late = if (!first) (late + base).distinct() else late - base
                    }, Modifier.widthIn(min = 95.dp).heightIn(min = 48.dp).testTag("desk-$timing-$base")
                        .semantics { contentDescription = "$name，$label" }, enabled = !ui.busy,
                        colors = ButtonDefaults.outlinedButtonColors(containerColor =
                            if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
                        border = BorderStroke(1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                        contentPadding = PaddingValues(horizontal = 8.dp), shape = pitchButtonShape) {
                        if (chosen) Icon(Icons.Default.Check, null, Modifier.size(16.dp))
                        Text(label)
                    }
                }
            }
        }
        if (invalid) Text("二垒跑者不能越过三垒跑者，请核对两人到达本垒的顺序。",
            Modifier.testTag("desk-invalid-order"), color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
        else if (!complete) PitchNote("请逐位确认每名跑者是否先到。")
        DeskButton(if (complete && !invalid) "确认计入 ${early.size} 分并换边" else "确认得分并换边", "desk-timing-apply",
            complete && !invalid && !ui.busy) { model.submit("timingTag", origins.filter(early::contains)) }
        TextButton({ model.panel(PitchPanel.THIRD) }, enabled = !ui.busy) { Text("重新选择出局方式") }
    }
}
