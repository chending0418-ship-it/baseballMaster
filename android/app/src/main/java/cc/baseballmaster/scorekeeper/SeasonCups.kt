package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import kotlinx.serialization.encodeToString
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*
import kotlinx.serialization.json.*
import java.util.UUID

internal typealias SaveBook = (SeasonBook, () -> Unit) -> Unit

@Composable
internal fun SeasonCups(facts: SeasonFacts, book: SeasonBook, view: SeasonResult?, busy: Boolean, save: SaveBook,
    back: () -> Unit, tab: Boolean = false, select: (SeasonQuery) -> Unit) {
    var active by rememberSaveable { mutableStateOf(view?.query?.cup) }
    var editing by rememberSaveable(stateSaver = Saver<SeasonCup?, String>(
        save = { Json.encodeToString(it) }, restore = { Json.decodeFromString(it) }
    )) { mutableStateOf<SeasonCup?>(null) }
    // Keep editor and detail navigation mounted while the updated book is reindexed.
    if (view == null) return LinearProgressIndicator(Modifier.fillMaxWidth())
    val edit = editing
    val cup = book.cups.find { it.id == active }
    val all = if (tab) view else seasonValue(facts, book) { facts.overview(book, SeasonQuery()) }?.getOrNull()
    when {
        edit != null && all != null -> SeasonCupEditor(edit, all, book, busy, { editing = null }) { proposal ->
            save(proposal) {
                val saved = proposal.cups.find { it.id == edit.id }
                if (tab) {
                    active = saved?.id
                    editing = null
                } else if (saved == null) {
                    select(if (view.query.cup == edit.id) view.query.forCup(null) else view.query)
                } else {
                    // New cups can be built from any team's games. When no single
                    // team is implied, the detail page lists the actual participants.
                    val team = if (book.cups.none { it.id == saved.id })
                        facts.participants(book, saved, view.query.team).suggestedTeam else null
                    if (team != null) select(SeasonQuery(team = team, cup = saved.id))
                    else {
                        active = saved.id
                        editing = null
                    }
                }
            }
        }
        cup != null -> CupDetails(facts, book, cup, view.query.team, "个人赛会", { active = null }, select) {
            TextButton({ editing = cup }, Modifier.testTag("season-cup-edit")) { Text("编辑") }
        }
        else -> {
            val create = {
                editing = SeasonCup(UUID.randomUUID().toString(), "",
                    if (view.query.selected != null) view.selected.toSet() else emptySet())
            }
            val list: @Composable () -> Unit = {
                CardBlock {
                    if (book.cups.isEmpty()) SeasonHint("还没有个人赛会。可以先新建赛会，稍后再添加比赛。")
                    val counts = remember(all) { all?.matches.orEmpty().mapTo(hashSetOf()) { it.display("source") } }
                    for ((index, item) in book.cups.withIndex()) {
                        if (index > 0) HorizontalDivider()
                        val count = item.members.count { it in counts }
                        SeasonRow(item.name, "$count 场比赛", "season-cup-${item.id}", item.name.take(1), { active = item.id })
                    }
                }
            }
            if (tab) {
                SeasonHint("离线也能用。可选择不同日期、不同球队的比赛，包括只作为对手的球队。")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("个人赛会 · ${book.cups.size}", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    TextButton(create, Modifier.testTag("season-cup-create"), enabled = !busy && all != null) { Text("新建赛会") }
                }
                list()
            } else ProductPage("赛会管理", onBack = back, backTag = "season-cups-close", actionLabel = "新建赛会",
                actionTag = "season-cup-create", actionEnabled = all != null, onAction = create) {
                SeasonHeading("我的赛会", "${book.cups.size} 个")
                list()
            }
        }
    }
}

@Composable
internal fun CupDetails(facts: SeasonFacts, book: SeasonBook, cup: SeasonCup, preferred: String?, origin: String,
    back: () -> Unit, select: (SeasonQuery) -> Unit, action: (@Composable () -> Unit)? = null) {
    val overall = seasonValue(facts, book, cup) {
        val result = facts.overview(book, SeasonQuery(cup = cup.id))
        val teams = facts.participants(book, cup, preferred).teamIds
        result to teams.map { facts.overview(book, SeasonQuery(team = it, cup = cup.id)) }
            .sortedWith(compareByDescending<SeasonResult> { it.raw.seasonInt("wins") }
                .thenByDescending { it.raw.seasonInt("runs") - it.raw.seasonInt("allowed") })
    }
    ProductPage("赛会详情", onBack = back, backTag = "season-cup-list", headerTrailing = action) {
        if (overall == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        overall?.getOrNull()?.let { (result, teams) ->
            val dates = result.matches.mapNotNull { it.seasonText("date") }.sorted()
            val span = if (dates.isEmpty()) "日期待定" else listOf(dates.first(), dates.last()).distinct()
                .joinToString(" – ").replace('-', '.')
            CardBlock(Modifier.testTag("season-cup-detail")) {
                SeasonRow(cup.name, span, "season-cup-name", cup.name.take(1)) {
                    Text("${result.ids.size} 场完赛", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
                HorizontalDivider()
                SeasonHint("${teams.size} 支球队   ·   ${result.matches.size} 场比赛   ·   $origin")
            }
            SeasonHeading("参赛球队", "点按查看该队统计")
            CardBlock {
                if (teams.isEmpty()) SeasonHint("还没有可计入的比赛。")
                for ((index, team) in teams.withIndex()) {
                    if (index > 0) HorizontalDivider()
                    SeasonRow(team.label, "${team.ids.size} 场  ·  ${team.record()}", "season-standings-${team.query.team}",
                        team.label.take(1), { select(team.query) }) {
                        SeasonHint("得 ${team.raw.display("runs")}   失 ${team.raw.display("allowed")}")
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp))
                    }
                }
            }
            SeasonHeading("全部对阵", "客队在前")
            if (result.matches.isNotEmpty()) CardBlock {
                result.matches.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider()
                    SeasonRow(result.pairing(row), row.gameCaption(), "season-match-${row.display("source")}") {
                        SeasonHint(if (row.seasonText("source") in result.ids) "已完赛" else "未计入")
                    }
                }
            }
        }
        if (overall?.isFailure == true) SeasonHint("记录有冲突，请核对球队和球员关联。")
    }
}

/** Reused from statistics and the full match list. An editor always previews
 * the union with the target's existing members before confirming a transfer. */
@Composable
internal fun SeasonCupDestination(facts: SeasonFacts, book: SeasonBook, selected: Set<String>, busy: Boolean,
    save: SaveBook, back: () -> Unit, done: (SeasonCup) -> Unit) {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val createID = rememberSaveable { UUID.randomUUID().toString() }
    val all = seasonValue(facts, book) { facts.overview(book, SeasonQuery()) }
    val available = all?.getOrNull()
    val visible = remember(available) { available?.matches.orEmpty().mapTo(mutableSetOf()) { it.display("source") } }
    val picked = selected.intersect(visible)
    val existing = book.cups.find { it.id == target }
    val edit = if (target == createID) SeasonCup(createID, "", picked)
        else existing?.copy(members = existing.members + picked)
    if (edit != null && available != null && picked.isNotEmpty()) {
        SeasonCupEditor(edit, available, book, busy, { target = null }) { proposal ->
            save(proposal) {
                val saved = proposal.cups.find { it.id == edit.id }
                if (saved == null) back() else done(saved)
            }
        }
    } else ProductPage("加入赛会", onBack = back, backTag = "season-destination-close", busy = busy) {
        if (all == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (all.isFailure || picked.isEmpty()) SeasonHint("所选比赛暂时不可用，请返回核对。")
        else {
            SeasonHeading("已选 ${picked.size} 场比赛")
            CardBlock {
                SeasonRow("新建赛会", "将所选比赛加入新赛会", "season-destination-new", onClick = { target = createID })
            }
            if (book.cups.isNotEmpty()) {
                SeasonHeading("已有赛会")
                CardBlock {
                    for ((index, cup) in book.cups.withIndex()) {
                        if (index > 0) HorizontalDivider()
                        val additions = picked - cup.members
                        val tag = "season-destination-${cup.id}"
                        if (additions.isEmpty()) SeasonRow(cup.name, "已包含所选比赛", tag) { }
                        else SeasonRow(cup.name, "将加入 ${additions.size} 场", tag, onClick = { target = cup.id })
                    }
                }
            }
        }
    }
}

@Composable
internal fun SeasonCupEditor(cup: SeasonCup, all: SeasonResult, book: SeasonBook, busy: Boolean, cancel: () -> Unit,
    submit: (SeasonBook) -> Unit) {
    var name by rememberSaveable(cup.id) { mutableStateOf(cup.name) }
    var selected by rememberSaveable(cup.id) { mutableStateOf(cup.members) }
    var confirm by rememberSaveable(cup.id) { mutableStateOf("") }
    val proposal = cup.copy(name = name.trim(), members = selected)
    val conflict = book.conflicting(proposal)
    val exists = book.cups.any { it.id == cup.id }
    val visible = all.matches.mapTo(mutableSetOf()) { it.display("source") }
    ProductPage(if (exists) "编辑赛会" else "新建赛会", busy = busy, onBack = cancel, backLabel = "取消",
        actionLabel = "保存赛会", actionTag = "season-cup-save",
        actionEnabled = name.isNotBlank() && name.trim().length <= 80, onAction = {
            if (conflict.isNotEmpty()) confirm = "transfer" else submit(book.save(proposal))
        }) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().testTag("season-edit-name"),
            singleLine = true, label = { Text("赛会名称") }, isError = name.trim().length > 80)
        SeasonHeading("选择比赛", "已选 ${selected.intersect(visible).size} 场")
        CardBlock {
            if (all.matches.isEmpty()) SeasonHint("可以先保存赛会，创建比赛时再选择这个赛会。")
            all.matches.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                val id = row.display("source")
                val group = book.cups.find { it.id != cup.id && id in it.members }
                val hint = row.gameCaption() + (group?.let { " · ${it.name}" } ?: "")
                SeasonRow(all.pairing(row), hint, "season-edit-$id", onClick = {
                    selected = if (id in selected) selected - id else selected + id
                }) { Checkbox(id in selected, null) }
            }
        }
        if (exists && book.cups.any { it == cup }) TextButton({ confirm = "delete" }, Modifier.testTag("season-cup-delete")) {
            Text("删除赛会", color = MaterialTheme.colorScheme.error)
        }
        if (confirm.isNotBlank()) {
            val remove = confirm == "delete"
            AlertDialog(onDismissRequest = { confirm = "" },
                title = { Text(if (remove) "删除「${cup.name}」？" else "确认转入比赛？") },
                text = { Text(if (remove) "只移除本机赛会和分组关系，保留全部比赛。" else
                    conflict.joinToString("\n") { "从「${it.name}」转入 ${it.members.intersect(selected).size} 场" }) },
                confirmButton = { TextButton({
                    confirm = ""
                    submit(if (remove) book.delete(cup.id) else book.save(proposal, confirmed = true))
                }, Modifier.testTag("season-confirm")) { Text(if (remove) "删除赛会" else "确认转入") } },
                dismissButton = { TextButton({ confirm = "" }, Modifier.testTag("season-confirm-cancel")) { Text("取消") } })
        }
    }
}

/** Explicit, reversible choices. Never link by jersey number or display name. */
@Composable
internal fun SeasonLinks(facts: SeasonFacts, book: SeasonBook, team: String?, busy: Boolean, save: SaveBook) {
    val candidates = seasonValue(facts, team, book.teamLinks) {
        facts.overview(SeasonBook(teamLinks = book.teamLinks), SeasonQuery(team = team)).players.associate {
            it.display("id") to "#${it.display("number")} ${it.display("name")} · ${it.display("id").takeLast(6)}"
        }
    }?.getOrNull().orEmpty()
    val teams = facts.teams.mapValues { (id, t) -> "${t.name} · ${id.takeLast(6)}" }
    var group by remember { mutableStateOf("team") }
    var from by remember(group) { mutableStateOf("") }
    var to by remember(group) { mutableStateOf("") }
    var pending by remember { mutableStateOf<SeasonBook?>(null) }
    val options = if (group == "team") teams else candidates
    StatisticsSegmented("links", mapOf("team" to "球队", "player" to "当前球队的球员"), group) { group = it }
    val player = group == "player"
    SeasonHeading(if (player) "同一名球员有两份记录？" else "同一支球队有两份记录？")
    val club = team?.let { facts.teams[it]?.name } ?: "当前球队"
    Text(if (player) "例如，球员换了背号后又建了一份资料。选出「$club」里这名球员的两份记录，就能一起看个人数据。"
        else "例如，球队改名后，新旧队名下都有比赛。把旧队名下的比赛计入新队名，就能一起看战绩。")
    SeasonHint("先预览，确认后才生效。原比赛和名单不变，随时可以解除。")
    CardBlock {
        val links = if (group == "team") book.teamLinks else book.playerLinks.filter { it.team == team }.associate { it.from to it.to }
        for ((a,b) in links) {
            SeasonRow(options[a] ?: "历史记录", "关联到 ${options[b] ?: "历史记录"}", "season-link-$a") {
                TextButton({
                    pending = if (group == "team") book.copy(teamLinks = links - a)
                    else book.copy(playerLinks = book.playerLinks.filterNot { it.team == team && it.from == a })
                }) { Text("解除") }
            }
        }
        val sources = options.filterKeys { it !in links && it !in links.values }
        if (sources.isEmpty() || options.keys.count { it !in links } < 2) {
            SeasonHint(if (player) "当前球队没有其他可选球员。" else "没有其他可选球队。")
        } else {
            SeasonOption(if (player) "原球员记录" else "原球队记录", options[from] ?: "请选择", "season-link-from",
                sources) { from = it; to = "" }
            SeasonOption(if (player) "计入球员" else "计入球队", options[to] ?: "请选择", "season-link-to",
                options.filterKeys { it != from && it !in links }) { to = it }
            TextButton({
                pending = if (group == "team") book.copy(teamLinks = links + (from to to))
                else book.copy(playerLinks = book.playerLinks + SeasonLink(requireNotNull(team), from, to))
            }, enabled = from in options && to in options && !busy) { Text("预览合并统计") }
        }
    }
    pending?.let { proposal ->
        // The user can link two teams other than the one currently being viewed.
        val affected = (proposal.teamLinks.keys + book.teamLinks.keys).firstOrNull {
            proposal.teamLinks[it] != book.teamLinks[it]
        } ?: team
        val preview = seasonValue(facts, proposal, affected) {
            facts.overview(proposal, SeasonQuery(affected?.let(proposal::team)))
        }
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("核对统计结果") }, text = {
            when {
                preview == null -> LinearProgressIndicator()
                preview.isFailure -> Text("存在重复上场或同场对阵冲突，请重新选择。")
                else -> with(preview.getOrThrow()) { Text("变更后，$label 共有 ${ids.size} 场已完赛记录，${players.size} 位上场球员。") }
            }
        }, confirmButton = { TextButton({
            save(proposal) { from = ""; to = ""; pending = null }
        }, enabled = preview?.isSuccess == true && !busy) { Text("确认变更") } },
            dismissButton = { TextButton({ pending = null }) { Text("取消") } })
    }
}
