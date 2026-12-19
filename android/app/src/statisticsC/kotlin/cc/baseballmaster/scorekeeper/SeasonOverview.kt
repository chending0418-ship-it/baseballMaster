package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*
import kotlinx.serialization.json.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke

internal val seasonCategories = linkedMapOf("batting" to "打击", "pitching" to "投手", "fielding" to "守备")
internal val Team.seasonRole get() = when {
    source == "shared" -> "共享球队"
    source == "sharedOpponent" -> "共享比赛对手"
    isOpponent -> "对手"
    else -> "本队"
}
internal fun JsonObject.display(key: String) = seasonText(key)?.takeIf { it.isNotBlank() } ?: "—"
internal fun SeasonResult.record() = listOf("wins" to "胜", "losses" to "负", "ties" to "平")
    .mapNotNull { (key, unit) -> raw.seasonInt(key).takeIf { it > 0 }?.let { "$it $unit" } }
    .joinToString("  ").ifEmpty { "暂无战绩" }

internal fun SeasonResult.pairing(row: JsonObject): String {
    val score = if (row.seasonText("awayRuns") != null && row.seasonText("homeRuns") != null)
        "${row.display("awayRuns")} : ${row.display("homeRuns")}" else "vs"
    return "${name(row.seasonText("away"))}   $score   ${name(row.seasonText("home"))}"
}

internal fun JsonObject.gameCaption(): String = listOfNotNull(
    seasonText("date")?.replace('-', '.') ?: "日期待核对",
    when (seasonText("status")) { "scheduled" -> "待开赛"; "inProgress" -> "进行中"; else -> null },
    "观赛".takeIf { seasonText("observation") == "true" }
).joinToString("  ·  ")

@Composable
internal fun SeasonHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SeasonHeading(text: String, note: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (note != null) SeasonHint(note)
    }
}

@Composable
internal fun SeasonBadge(value: String) {
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = .10f)),
        contentAlignment = Alignment.Center) {
        Text(value, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SeasonRow(title: String, detail: String, tag: String, badge: String? = null, onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }) {
    Row(Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
        .testTag(tag).heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (badge != null) SeasonBadge(badge)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) SeasonHint(detail)
        }
        trailing()
    }
}

@Composable
private fun SeasonHero(view: SeasonResult) {
    val runs = view.raw.seasonInt("runs")
    val allowed = view.raw.seasonInt("allowed")
    val diff = runs - allowed
    Box(Modifier.fillMaxWidth().clip(ProductCorners.card)
        .background(Brush.linearGradient(listOf(Color(0xFF092A2A), Color(0xFF155C47))))
        .testTag("season-summary")) {
        Canvas(Modifier.matchParentSize()) {
            val r = size.height * .56f
            val center = Offset(size.width - r * .55f, r * .48f)
            val line = Color.White.copy(alpha = .10f)
            val diamond = Path().apply {
                moveTo(center.x, center.y - r)
                lineTo(center.x + r, center.y)
                lineTo(center.x, center.y + r)
                lineTo(center.x - r, center.y)
                close()
            }
            drawPath(diamond, line, style = Stroke(1.2.dp.toPx()))
            drawCircle(line, r * .17f, center, style = Stroke(1.2.dp.toPx()))
            drawCircle(line, 4.dp.toPx(), Offset(center.x - r, center.y))
            drawCircle(line, 4.dp.toPx(), Offset(center.x, center.y + r))
        }
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${view.ids.size} 场比赛", Modifier.weight(1f), fontSize = 17.sp, color = Color.White, fontWeight = FontWeight.Bold)
                Text(view.record(), fontSize = 18.sp, color = Color(0xFFABE7BD), fontWeight = FontWeight.Bold)
            }
            HorizontalDivider(color = Color.White.copy(alpha = .16f))
            Row(Modifier.fillMaxWidth()) {
                listOf("累计得分" to "$runs", "累计失分" to "$allowed", "净胜分" to if (diff > 0) "+$diff" else "$diff")
                    .forEach { (label, value) -> Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(value, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text(label, color = Color(0xFFC5DDD2), fontSize = 12.sp)
                    } }
            }
        }
    }
}

@Composable
private fun SeasonAction(label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SeasonEmpty(view: SeasonResult, page: (String) -> Unit, select: (SeasonQuery) -> Unit) {
    val q = view.query
    val limited = q.cup != null || q.from != null || q.to != null || q.mode != null
    val canRestore = q.selected != null && view.selected.size < view.matches.size
    val (title, hint) = when {
        view.matches.isEmpty() && limited -> "没有符合筛选条件的比赛" to "重置筛选可查看${view.label}的全部比赛。"
        view.matches.isEmpty() -> "${view.label}还没有比赛" to "保存比赛后，成绩会在完赛时自动计入。"
        q.selected?.isEmpty() == true -> "已清空比赛选择" to "当前范围有 ${view.matches.size} 场比赛。恢复全选会保留赛会、日期和比赛模式。"
        view.selected.isEmpty() -> "手选比赛不在当前范围内" to "之前勾选的比赛仍然保留。调整日期或模式，或全选当前范围。"
        view.raw.seasonRows("excluded").any { it.seasonText("reason") == "missingScore" } ->
            "所选比赛暂时没有完整比分" to "请先核对逐场记录，补全比分后会自动计入。"
        else -> "所选比赛尚未完赛" to "比赛结束并保存后，战绩和球员数据会自动计入。"
    }
    CardBlock(Modifier.testTag("season-empty")) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        SeasonHint(hint)
        when {
            canRestore -> Button({ select(q.copy(selected = null)) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("season-restore"), shape = ProductCorners.action) { Text("恢复当前范围全选") }
            limited -> Button({ select(SeasonQuery(team = q.team)) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("season-reset-scope"), shape = ProductCorners.action) { Text("重置筛选") }
            else -> OutlinedButton({ page("teams") },
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("season-switch-empty"), shape = ProductCorners.action) { Text("切换球队") }
        }
    }
}

@Composable
internal fun SeasonOverview(view: SeasonResult, facts: SeasonFacts, page: (String) -> Unit,
    select: (SeasonQuery) -> Unit, player: (String) -> Unit) {
    val team = facts.teams.getValue(requireNotNull(view.query.team))
    val q = view.query
    val cup = view.raw.seasonRows("cups").find { it.seasonText("id") == q.cup }?.seasonText("name")
    val dates = when {
        q.from == null -> "全部时间"
        q.from == q.to -> q.from
        else -> "${q.from} 至 ${q.to}"
    }
    val mode = GameMode.entries.find { it.seasonCode == q.mode }?.title ?: "全部模式"
    Surface(shape = ProductCorners.card, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)) {
            SeasonRow(view.label, team.seasonRole, "season-teams", view.label.take(1), { page("teams") }) {
                SeasonAction("切换球队")
            }
            HorizontalDivider()
            SeasonRow(cup ?: "不限赛会", "", "season-cups", onClick = { page("cups") }) {
                SeasonAction("赛会管理")
            }
            HorizontalDivider()
            SeasonRow("$dates · $mode", "已选 ${view.selected.size} / ${view.matches.size} 场 · 计入 ${view.ids.size} 场",
                "season-filter", onClick = { page("filter") }) {
                SeasonAction("筛选比赛")
            }
        }
    }
    if (facts.unavailable > 0) SeasonHint("${facts.unavailable} 场共享比赛资料暂不可用，未计入统计。")
    if (view.ids.isEmpty()) {
        SeasonEmpty(view, page, select)
        return
    }
    SeasonHero(view)
    if (view.missing > 0 || view.pending > 0) CardBlock(Modifier.testTag("season-missing")) {
        Text("部分记录不完整", fontWeight = FontWeight.Bold)
        if (view.missing > 0) SeasonHint("${view.missing} 场缺少完整的球员记录。已计入比分和胜负，未记录的项目显示为 —，不计作零。")
        if (view.pending > 0) SeasonHint("${view.pending} 条记录待复核。")
    }
    if (view.missing == 0) {
        AnalysisEntry("分析筛选比赛", "season-analysis") { page("analysis") }
    }
    if (view.players.any { row -> seasonCategories.keys.any { row.seasonLine(it).isNotEmpty() } }) {
        var category by rememberSaveable { mutableStateOf("batting") }
        StatisticsSegmented("season", seasonCategories, category) { category = it }
        SeasonPerformance(view, category, player)
    } else SeasonHint("当前范围仅有比赛结果，暂无球员明细。")
    SeasonHeading("逐场战绩", "客队在前")
    CardBlock {
        view.counted.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider()
            val away = row.seasonText("away") == view.query.team
            val net = (row.seasonInt("awayRuns") - row.seasonInt("homeRuns")) * (if (away) 1 else -1)
            SeasonRow(view.pairing(row), row.gameCaption(), "season-result-${row.display("source")}") {
                Text(when { net > 0 -> "胜"; net < 0 -> "负"; else -> "平" }, color =
                    if (net > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SeasonPerformance(view: SeasonResult, category: String, open: (String) -> Unit) {
    val (metric, label) = when (category) {
        "batting" -> "average" to "打率 AVG"
        "pitching" -> "innings" to "局数 IP"
        else -> "fieldingPercentage" to "守备率 FPCT"
    }
    val data = remember(view, category) { view.players.filter { it.seasonLine(category).isNotEmpty() }
        .sortedByDescending { it.seasonText(metric)?.toDoubleOrNull() } }
    var expanded by remember(view, category) { mutableStateOf(false) }
    var search by remember(view, category) { mutableStateOf("") }
    SeasonHeading("球员表现", "$label ↓")
    CardBlock {
        if (data.isEmpty()) SeasonHint("当前范围没有${seasonCategories[category]}记录")
        if (expanded) SeasonSearch(search, "姓名或背号", "season-player-search") { search = it }
        val shown = if (expanded) data.filter { it.display("name").contains(search.trim(), true) || it.display("number").contains(search.trim()) }
            else data.take(3)
        if (expanded && shown.isEmpty()) SeasonHint("没有匹配的球员，请换个姓名或背号。")
        shown.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider()
            val id = row.display("id")
            val line = row.seasonLine(category)
            val detail = when (category) {
                "batting" -> "${line.display("atBats")} 打数  ·  ${line.display("hits")} 安打"
                "pitching" -> "${line.display("pitches")} 球  ·  ${line.display("strikeouts")} 三振"
                else -> "${line.display("putouts")} 刺杀  ·  ${line.display("assists")} 助杀"
            }
            SeasonRow(row.display("name"), "${row.display("games")} 场  ·  $detail", "season-player-$id", row.display("number"), { open(id) }) {
                Text(row.display(metric), fontSize = 18.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
        }
        if (data.size > 3) TextButton({ expanded = !expanded; search = "" }, Modifier.fillMaxWidth()) {
            Text(if (expanded) "收起" else "查看全部 ${data.size} 名球员")
        }
    }
    if (data.isNotEmpty()) {
        SeasonHeading("球队${seasonCategories[category]}", "已记录 ${view.totals.seasonLine("coverage").display(category)} 场")
        CardBlock { SeasonMetrics(view.totals, category) }
    }
}
