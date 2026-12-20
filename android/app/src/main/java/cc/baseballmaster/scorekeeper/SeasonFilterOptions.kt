package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import kotlinx.serialization.encodeToString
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
internal fun SeasonOption(label: String, value: String, tag: String, items: Map<String, String>,
    selectedKey: String? = null, choose: (String) -> Unit) {
    var open by remember(items, selectedKey) { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { open = true }.testTag(tag),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Text(value, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 360.dp).semantics { testTagsAsResourceId = true }) {
            items.forEach { (key, option) ->
                val active = selectedKey == key
                DropdownMenuItem(text = { Text(option) }, onClick = {
                    open = false
                    if (!active) choose(key)
                }, modifier = Modifier.testTag("$tag-$key").semantics {
                    if (selectedKey != null) selected = active
                }, trailingIcon = if (active) { { Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) } } else null)
            }
        }
    }
}

@Composable
internal fun SeasonCupMenu(cups: List<SeasonCup>, current: String?, tag: String, choose: (String?) -> Unit) {
    val items = remember(cups) { mapOf("" to "不限赛会") + cups.associate { it.id to it.name } }
    val key = current.orEmpty()
    SeasonOption("赛会（${cups.size}）", items[key] ?: "不限赛会", tag, items, selectedKey = key) {
        choose(it.ifBlank { null })
    }
}

@Composable
internal fun SeasonFilters(facts: SeasonFacts, book: SeasonBook, view: SeasonResult, back: () -> Unit,
    originalControls: Boolean = false, allGames: Boolean = false, teamCups: List<SeasonCup> = emptyList(),
    apply: (SeasonQuery) -> Unit) {
    // A statistics filter starts with the full range. Adding to a tournament
    // always starts with an explicit empty selection to prevent accidental moves.
    fun initial() = if (allGames) SeasonQuery(selected = emptySet()) else SeasonQuery(team = view.query.team)
    var draft by rememberSaveable(stateSaver = Saver<SeasonQuery, String>(
        save = { Json.encodeToString(it) }, restore = { Json.decodeFromString(it) }
    )) { mutableStateOf(if (allGames) initial() else view.query) }
    var period by rememberSaveable { mutableStateOf(when {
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
    val cups = if (allGames) book.cups else teamCups
    val modes = mapOf("" to "全部模式") + GameMode.entries.associate { it.seasonCode to it.title }
    fun span(from: String?, to: String?) {
        draft = if (allGames) draft.copy(from = from, to = to) else draft.forPeriod(from, to)
    }
    fun year(value: String) = span("$value-01-01", "$value-12-31")
    fun calendar(value: String, done: (String) -> Unit) {
        val initial = LocalDate.parse(value)
        DatePickerDialog(context, { _, y, m, d -> done(LocalDate.of(y, m + 1, d).toString()) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }
    // A manual check/uncheck only changes the subset. Avoid re-querying and
    // removing the list under the user's finger on each tap.
    val scope = draft.copy(selected = null)
    val preview = seasonValue(facts, book, scope) { facts.overview(book, scope) }
    val result = preview?.getOrNull()
    val available = remember(result) { result?.selected.orEmpty().toSet() }
    val selected = draft.selected?.intersect(available) ?: available
    val count = result?.ids.orEmpty().count { it in selected }
    ProductPage(if (allGames) "全部比赛" else "筛选比赛", onBack = back, backLabel = "取消", backTag = "season-cancel",
        headerTrailing = { TextButton({ draft = initial(); period = "all" },
            Modifier.testTag("season-reset")) { Text("重置") } },
        actionLabel = if (allGames) "加入赛会  ·  已选 ${selected.size} 场" else "应用筛选  ·  计入 $count 场",
        actionTag = if (allGames) "all-games-add" else if (originalControls) "stats-save-filter" else "season-apply",
        actionEnabled = result != null && (!allGames || selected.isNotEmpty()),
        onAction = { apply(if (allGames) draft.copy(selected = selected) else draft) }) {
        SeasonHeading(if (allGames) "勾选比赛加入赛会" else view.label, "按比赛当地日期")
        CardBlock {
            if (cups.isNotEmpty()) {
                if (allGames) {
                    val items = mapOf("" to "不限赛会") + cups.associate { it.id to it.name }
                    SeasonOption("赛会", items[draft.cup.orEmpty()].orEmpty(), "season-cup-select", items) {
                        if (it != draft.cup.orEmpty()) {
                            draft = draft.forCup(it.ifBlank { null }).copy(selected = emptySet())
                            period = "all"
                        }
                    }
                } else SeasonCupMenu(cups, draft.cup, "filter-cup") {
                    draft = draft.forCup(it)
                    period = "all"
                }
                HorizontalDivider()
            }
            SeasonOption("比赛模式", modes[draft.mode.orEmpty()].orEmpty(), "season-mode", modes) {
                draft = if (allGames) draft.copy(mode = it.ifBlank { null }) else draft.forMode(it.ifBlank { null })
            }
            if (cups.isNotEmpty() && (draft.selected != null || draft.mode != null || draft.from != null))
                SeasonHint(if (allGames) "切换赛会将清空勾选，并重置日期和模式。" else "切换赛会会选中整届比赛，并重置日期和模式。")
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
            if (period == "year") SeasonOption("年度", from.take(4), "season-year", years.associateWith { it }, choose = ::year)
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
                Text(if (allGames) "已选 ${selected.size} / ${result.matches.size} 场" else "已选 ${selected.size} · 计入 $count", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                TextButton({ draft = draft.copy(selected = if (allGames) available else null) }, Modifier.testTag("season-all")) { Text("全选") }
                TextButton({ draft = draft.copy(selected = emptySet()) }, Modifier.testTag("season-none")) { Text("清空") }
            }
            val hidden = draft.selected.orEmpty().size - selected.size
            if (hidden > 0) SeasonHint(if (allGames) "范围外的 $hidden 场不加入赛会。" else "另有 $hidden 场手选比赛不在当前范围内，已保留选择。")
            CardBlock {
                if (result.matches.isEmpty()) SeasonHint("没有符合条件的比赛，可点右上角「重置」查看全部。")
                for ((index, row) in result.matches.withIndex()) {
                    if (index > 0) HorizontalDivider()
                    val id = row.display("source")
                    val included = id in selected
                    val toggle = {
                        val active = draft.selected ?: available
                        draft = draft.copy(selected = if (included) active - id else active + id)
                    }
                    if (originalControls) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable(onClick = toggle),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(included, { toggle() }, Modifier.testTag("stats-team-game-$id"))
                            Column(Modifier.weight(1f)) {
                                Text(result.pairing(row))
                                SeasonHint(facts.dateLabel(row) ?: row.gameCaption(), Modifier.testTag("stats-team-game-date-$id"))
                                result.excluded[id]?.let { reason ->
                                    SeasonHint(when (reason) {
                                        "scheduled" -> "未计入 · 尚未开赛"
                                        "inProgress" -> "未计入 · 比赛进行中"
                                        else -> "未计入 · 比分待核对"
                                    }, Modifier.testTag("stats-excluded-$id"))
                                }
                            }
                        }
                    } else SeasonRow(result.pairing(row), row.gameCaption(), "season-select-$id",
                        onClick = toggle) { Checkbox(included, null) }
                }
            }
            SeasonHint("已保存的观赛比赛也可选择。未完赛的场次将在结束后计入统计。")
        }
    }
}
