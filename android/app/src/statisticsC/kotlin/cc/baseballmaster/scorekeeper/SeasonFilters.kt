package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*
import kotlinx.serialization.json.*
import android.app.DatePickerDialog
import java.time.LocalDate

@Composable
internal fun SeasonSearch(value: String, hint: String, tag: String, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, change, Modifier.fillMaxWidth().testTag(tag), singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text(hint) },
        trailingIcon = if (value.isNotEmpty()) {
            { TextButton({ change(""); focus.clearFocus() }, Modifier.testTag("$tag-clear")) { Text("清空搜索") } }
        } else null)
}

@Composable
internal fun SeasonTeams(facts: SeasonFacts, book: SeasonBook, view: SeasonResult, back: () -> Unit, choose: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val all = seasonValue(facts, book) { facts.overview(book, SeasonQuery()) }?.getOrNull()
    ProductPage("选择球队", onBack = back) {
        SeasonSearch(search, "搜索球队名称", "season-team-search") { search = it }
        val teams = view.names.filterValues { it.contains(search.trim(), true) }
        SeasonHeading("本队与对手", "全部时间 · ${teams.size} 支球队")
        CardBlock {
            if (teams.isEmpty()) SeasonHint("没有匹配的球队，请更换关键词或清空搜索。")
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                teams.entries.forEachIndexed { index, (id, name) ->
                    if (index > 0) HorizontalDivider()
                    val role = facts.teams[id]?.seasonRole ?: "对手"
                    val n = all?.counted?.count { it.seasonText("home") == id || it.seasonText("away") == id }
                    SeasonRow(name, if (n == null) role else "$role  ·  $n 场已完赛", "season-team-$id", name.take(1), { choose(id) }) {
                        if (view.query.team == id) Icon(Icons.Default.Check, "已选择", tint = MaterialTheme.colorScheme.primary)
                        else Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SeasonOption(label: String, value: String, tag: String, items: Map<String, String>, choose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable { open = true }.testTag(tag),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Text(value, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 190.dp))
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { (key, option) ->
                DropdownMenuItem({ Text(option) }, { open = false; choose(key) }, Modifier.testTag("$tag-$key"))
            }
        }
    }
}

@Composable
internal fun SeasonFilters(facts: SeasonFacts, book: SeasonBook, view: SeasonResult, back: () -> Unit, apply: (SeasonQuery) -> Unit) {
    var draft by remember(view) { mutableStateOf(view.query) }
    var period by remember(view) { mutableStateOf(when {
        draft.from == null -> "all"
        draft.from == draft.to -> "day"
        draft.from?.endsWith("-01-01") == true && draft.to?.endsWith("-12-31") == true &&
            draft.from?.take(4) == draft.to?.take(4) -> "year"
        else -> "range"
    }) }
    val context = LocalContext.current
    val base = seasonValue(facts, book) { facts.overview(book, SeasonQuery(team = view.query.team)) }?.getOrNull()
    val days = base?.matches.orEmpty().mapNotNull { it.seasonText("date") }.sorted()
    val latest = days.lastOrNull() ?: LocalDate.now().toString()
    val years = (days + latest).map { it.take(4) }.distinct().sortedDescending()
    val choices = mapOf("all" to "全部时间", "year" to "年度", "day" to "单日", "range" to "指定时段")
    val cups = mapOf("" to "不限赛会") + book.cups.associate { it.id to it.name }
    val modes = mapOf("" to "全部模式") + GameMode.entries.associate { it.seasonCode to it.title }
    fun span(from: String?, to: String?) { draft = draft.copy(from = from, to = to) }
    fun year(value: String) = span("$value-01-01", "$value-12-31")
    fun calendar(value: String, done: (String) -> Unit) {
        val initial = LocalDate.parse(value)
        DatePickerDialog(context, { _, y, m, d -> done(LocalDate.of(y, m + 1, d).toString()) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }
    val preview = seasonValue(facts, book, draft) { facts.overview(book, draft) }
    val result = preview?.getOrNull()
    ProductPage("筛选比赛", onBack = back, backLabel = "取消", backTag = "season-cancel",
        headerTrailing = { TextButton({ draft = SeasonQuery(team = view.query.team); period = "all" },
            Modifier.testTag("season-reset")) { Text("重置") } },
        actionLabel = "应用筛选  ·  计入 ${result?.ids?.size ?: 0} 场", actionTag = "season-apply",
        actionEnabled = result != null, onAction = { apply(draft) }) {
        SeasonHeading(view.label, "按比赛当地日期")
        CardBlock {
            SeasonOption("赛会", cups[draft.cup.orEmpty()].orEmpty(), "season-cup-select", cups) {
                if (it != draft.cup.orEmpty()) {
                    draft = draft.forCup(it.ifBlank { null })
                    period = "all"
                }
            }
            HorizontalDivider()
            SeasonOption("比赛模式", modes[draft.mode.orEmpty()].orEmpty(), "season-mode", modes) {
                draft = draft.copy(mode = it.ifBlank { null })
            }
            if (book.cups.isNotEmpty() && (draft.selected != null || draft.mode != null || draft.from != null))
                SeasonHint("切换赛会会选中整届比赛，并重置日期和模式。")
        }
        StatisticsSegmented("period", choices, period) { new ->
            period = new
            when (new) {
                "year" -> year(latest.take(4))
                "day" -> span(latest, latest)
                "range" -> span(days.firstOrNull() ?: latest, latest)
                else -> span(null, null)
            }
        }
        if (period != "all") CardBlock {
            val from = draft.from ?: latest
            val to = draft.to ?: latest
            if (period == "year") SeasonOption("年度", from.take(4), "season-year", years.associateWith { it }, ::year)
            else {
                SeasonRow(if (period == "day") "比赛日期" else "起始日期", "", "season-start", onClick = {
                    calendar(from) { span(it, if (period == "day") it else to) }
                }) { Text(from, color = MaterialTheme.colorScheme.primary) }
                if (period == "range") SeasonRow("结束日期", "", "season-end", onClick = {
                    calendar(to) { span(from, it) }
                }) { Text(to, color = MaterialTheme.colorScheme.primary) }
            }
        }
        if (preview?.isFailure == true) Text("请确认起始日期不晚于结束日期。", color = MaterialTheme.colorScheme.error)
        if (result != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${result.selected.size} / ${result.matches.size} 场", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                TextButton({ draft = draft.copy(selected = null) }, Modifier.testTag("season-all")) { Text("全选") }
                TextButton({ draft = draft.copy(selected = emptySet()) }, Modifier.testTag("season-none")) { Text("清空") }
            }
            val hidden = draft.selected.orEmpty().size - result.selected.size
            if (hidden > 0) SeasonHint("另有 $hidden 场手选比赛不在当前范围内，已保留选择。")
            CardBlock {
                if (result.matches.isEmpty()) SeasonHint("没有符合条件的比赛，可点右上角「重置」查看全部。")
                for ((index, row) in result.matches.withIndex()) {
                    if (index > 0) HorizontalDivider()
                    val id = row.display("source")
                    val included = id in result.selected
                    SeasonRow(result.pairing(row), row.gameCaption(), "season-select-$id", onClick = {
                        val active = draft.selected ?: result.selected.toSet()
                        draft = draft.copy(selected = if (included) active - id else active + id)
                    }) { Checkbox(included, null) }
                }
            }
            SeasonHint("已保存的观赛比赛也可选择。未完赛的场次将在结束后计入统计。")
        }
    }
}
