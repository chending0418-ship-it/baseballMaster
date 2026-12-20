package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cc.baseballmaster.core.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TeamStatisticsLinks(model: ScorekeeperViewModel, close: () -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val access = rememberSeasonWorkspace(model.sharing, model.games, model.rosters, SharedStatisticsResult(), retry)
    val workspace = access?.getOrNull()
    ProductPage("合并统计", busy = workspace?.saving == true, onBack = close, backTag = "stats-links-back") {
        if (workspace == null) return@ProductPage CatalogStatus(access?.isFailure == true) { retry++ }
        val facts = workspace.facts
        val book = workspace.book
        val teams = facts.teams.filterKeys { book.team(it) == it || book.team(it) !in facts.teams }
        val team = chosen?.takeIf { it in teams } ?: book.team(model.currentTeamID.orEmpty()).takeIf { it in teams }
            ?: teams.keys.firstOrNull()
        if (team == null) {
            SeasonHint("创建球队或保存比赛后，可以在这里关联球队和球员。")
            return@ProductPage
        }
        val options = teams.mapValues { (_, row) -> "${row.name} · ${row.seasonRole}" }
        CardBlock {
            SeasonOption("球队", options.getValue(team), "links-team", options, team) { chosen = it }
        }
        key(team) { SeasonLinks(facts, book, team, workspace.saving, workspace.save) }
    }
}

@Composable
private fun CatalogStatus(failed: Boolean, retry: () -> Unit) {
    if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth())
    else CardBlock {
        Text("暂时无法读取赛会，原记录已保留。")
        TextButton(retry) { Text("重新读取") }
    }
}

@Composable
internal fun TournamentsTab(model: ScorekeeperViewModel, select: (SeasonQuery) -> Unit) {
    var kind by rememberSaveable { mutableStateOf("personal") }
    ProductTabHeader("赛会")
    StatisticsSegmented("tournaments", mapOf("personal" to "个人赛会", "team" to "球队赛会"), kind) { kind = it }
    if (kind == "team") TeamTournaments(model, select)
    else {
        // No enrollment or network request for a personal tournament.
        var retry by remember { mutableIntStateOf(0) }
        val access = rememberSeasonWorkspace(model.sharing, model.games, model.rosters, SharedStatisticsResult(), retry)
        val workspace = access?.getOrNull()
        val catalog = workspace?.let { seasonValue(it.facts, it.book) { it.facts.overview(it.book, SeasonQuery()) } }
        val all = catalog?.getOrNull()
        if (workspace == null || catalog?.isFailure == true) {
            CatalogStatus(access?.isFailure == true || catalog?.isFailure == true) { retry++ }
        } else SeasonCups(workspace.facts, workspace.book, all, workspace.saving, workspace.save,
            back = {}, tab = true, select = select)
    }
}

@Composable
private fun TeamTournaments(model: ScorekeeperViewModel, select: (SeasonQuery) -> Unit) {
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val changes by model.sharing.scheduleChanges.collectAsState()
    LifecycleResumeEffect(model.sharing) {
        refresh++
        onPauseOrDispose { }
    }
    val source = seasonValue(model.sharing, chosen, refresh, changes) {
        model.sharing.sharedStatistics(chosen, preferShared = true, verifyAccess = true, managingCups = true)
    }
    val initial = source?.getOrNull()
    var saved by remember(source) { mutableStateOf<AuthorizedCups?>(null) }
    val shared = saved?.let { initial?.copy(groups = listOf(it)) } ?: initial
    if (source == null) return LinearProgressIndicator(Modifier.fillMaxWidth())
    val options = shared?.memberships.orEmpty().associate { it.id to it.name }
    val team = shared?.groups?.singleOrNull()?.member?.id ?: chosen
    if (options.isNotEmpty()) CardBlock {
        SeasonOption("共享球队", options[team] ?: "请选择", "cups-team", options, team) { chosen = it }
    }
    val retry = { refresh++; Unit }
    if (shared == null || shared.groups.isEmpty()) {
        CardBlock {
            Text(shared?.message ?: shared?.cupIssue ?: when {
                source.isFailure -> "暂时无法读取球队赛会，请检查网络。"
                options.isEmpty() -> "还没有共享球队。可到「球队」中的「球队共享」创建或加入。"
                else -> "请选择一支可访问的共享球队。"
            })
            SeasonHint("个人赛会不受影响，离线也能使用。")
            TextButton(retry, Modifier.testTag("team-cups-refresh")) { Text("刷新") }
        }
        return
    }
    val access = rememberSeasonWorkspace(model.sharing, model.games, model.rosters, shared, refresh)
    val workspace = access?.getOrNull()
    val page = workspace?.groups?.singleOrNull()
    val catalog = workspace?.let { seasonValue(it.facts, it.book) { it.facts.overview(it.book, SeasonQuery()) } }
    val all = catalog?.getOrNull()
    if (workspace == null || page == null || all == null) {
        CatalogStatus(access?.isFailure == true || workspace != null && page == null || catalog?.isFailure == true, retry)
        return
    }
    key(page.member.id, page.member.memberID, page.member.accessEpoch, page.member.role) {
        TeamCupRows(model.sharing, workspace, all, page, retry, { saved = it }, select)
    }
}

@Composable
private fun TeamCupRows(
    sharing: AndroidTeamSharing, workspace: SeasonWorkspace, all: SeasonResult, page: AuthorizedCups,
    refresh: () -> Unit, changed: (AuthorizedCups) -> Unit, select: (SeasonQuery) -> Unit,
) {
    val data = page.list
    val admin = page.member.role == TeamRole.admin
    val scorer = page.member.role == TeamRole.scorer
    val sources = remember(workspace.facts, data.teamID) { workspace.facts.confirmedSources(data.teamID) }
    val rows = remember(all, sources) {
        val matches = all.matches.associateBy { it.display("source") }
        sources.mapNotNull { (id, source) -> matches[source]?.let { id to it } }.toMap()
    }
    val addable = remember(data, rows) { data.addableGameIDs.filter { it in rows }.toSet() }
    var active by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val current = data.cups.firstOrNull { it.id == active }
    val mayEdit = admin || scorer && addable.isNotEmpty()
    val action: (@Composable () -> Unit)? = if (!mayEdit) null else { {
        TextButton({ editing = true }, Modifier.testTag("team-cup-edit")) { Text(if (admin) "编辑" else "添加比赛") }
    } }
    SeasonHint(when {
        admin -> "全队可见。管理员可新建、编辑和删除本队赛会。"
        scorer -> "全队可见。记分员可以把自己负责的正式比赛加入已有赛会。"
        else -> "全队可见。需要调整赛会时，请联系球队管理员。"
    })
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("球队赛会 · ${data.cups.size}", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        TextButton(refresh, Modifier.testTag("team-cups-refresh")) { Text("刷新") }
        if (admin) TextButton({ active = null; editing = true }, Modifier.testTag("team-cup-create")) { Text("新建赛会") }
    }
    CardBlock {
        if (data.cups.isEmpty()) SeasonHint(if (admin) "还没有赛会，点「新建赛会」添加。" else "管理员还没有创建赛会。")
        data.cups.forEachIndexed { index, cup ->
            if (index > 0) HorizontalDivider()
            SeasonRow(cup.name, "${cup.gameIDs.size} 场比赛", "team-cup-${cup.id}", cup.name.take(1), { active = cup.id })
        }
    }
    if (scorer && addable.isEmpty()) SeasonHint("暂时没有由你负责、可加入赛会的正式比赛。")
    if (editing && mayEdit && (current != null || admin && active == null)) {
        key(current?.id, current?.revision) {
            TeamCupEditor(sharing, all, rows, page, current, addable, { editing = false }, refresh) {
                editing = false
                active = null
                changed(it)
            }
        }
    } else if (current != null) {
        val group = workspace.facts.publishedCups.firstOrNull { it.id == "team:${data.teamID}:${current.id}" }
        if (group == null) ProductPage("赛会详情", onBack = { active = null }, backTag = "season-cup-list", headerTrailing = action) {
            SeasonHeading(current.name)
            SeasonHint(if (current.gameIDs.isEmpty()) "还没有比赛。" else "部分比赛无法读取，请返回列表刷新。")
        } else CupDetails(workspace.facts, workspace.book, group.copy(name = current.name),
            sharedStatisticsID(data.teamID), "球队赛会", { active = null }, select, action)
    }
}

@Composable
private fun TeamCupEditor(
    sharing: AndroidTeamSharing, all: SeasonResult, rows: Map<String, kotlinx.serialization.json.JsonObject>,
    page: AuthorizedCups, original: SharedTeamCup?, addable: Set<String>, cancel: () -> Unit,
    refresh: () -> Unit, saved: (AuthorizedCups) -> Unit,
) {
    val admin = page.member.role == TeamRole.admin
    val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    val prior = original?.gameIDs.orEmpty().toSet()
    var selected by rememberSaveable { mutableStateOf(prior) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<TeamCupChange?>(null) }
    val scope = rememberCoroutineScope()
    fun send(remove: Boolean = false) {
        if (busy) return
        busy = true
        issue = null
        scope.launch {
            try {
                val change = pending ?: page.mutation(id, if (remove) requireNotNull(original).name else name,
                    if (remove) emptySet() else selected, remove)
                pending = change
                saved(sharing.changeCups(change))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val fault = failure as? TeamServiceFault
                if (fault == null || fault.status < 500) pending = null
                issue = when {
                    fault?.code == "cup_game_conflict" -> "有比赛已加入另一赛会，请刷新核对。"
                    fault?.code == "cup_changed" -> "赛会已被修改或删除，请刷新核对。"
                    fault?.status in listOf(401, 403, 404) -> "当前权限或可选比赛已有变化，请刷新核对。"
                    pending != null -> "暂未确认保存结果。可重试同一次提交，也可刷新核对。"
                    else -> "无法确认球队赛会，请刷新后重试。"
                }
            } finally { busy = false }
        }
    }
    val title = if (!admin) "添加比赛" else if (original == null) "新建球队赛会" else "编辑球队赛会"
    val valid = name.isNotBlank() && name.trim().length <= 80 && name.trim().none { it.code < 32 || it.code == 127 }
    ProductPage(title, busy = busy, onBack = cancel, backLabel = "取消", actionLabel = "保存赛会",
        actionTag = "team-cup-save", actionEnabled = valid && (admin || selected != prior), onAction = { send() }) {
        if (admin) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().testTag("team-cup-name"),
            singleLine = true, label = { Text("赛会名称") }, isError = name.trim().length > 80)
        else SeasonHeading(name)
        SeasonHint("${page.member.name} · 保存后全队可见，个人赛会不变。")
        if (admin) SeasonHeading("本队正式比赛", "已选 ${selected.size} 场")
        else {
            if (prior.isNotEmpty()) SeasonHint("赛会已有 ${prior.size} 场比赛，添加后仍会保留。")
            SeasonHeading("我负责的比赛", "新增 ${selected.size - prior.size} 场")
        }
        CardBlock {
            val options = (if (admin) prior + addable else addable).filter { it in rows }
                .sortedByDescending { rows[it]?.seasonText("date") }
            if (options.isEmpty()) SeasonHint("没有可添加的正式比赛。")
            if (prior.any { it !in rows }) SeasonHint("未读取到的已有比赛会保留。")
            options.forEachIndexed { index, gameID ->
                if (index > 0) HorizontalDivider()
                val row = rows.getValue(gameID)
                SeasonRow(all.pairing(row), row.gameCaption(), "team-cup-game-$gameID", onClick = {
                    selected = if (gameID in selected) selected - gameID else selected + gameID
                }) { Checkbox(gameID in selected, null) }
            }
        }
        if (admin && original != null) TextButton({ deleting = true }, Modifier.testTag("team-cup-delete")) {
            Text("删除赛会", color = MaterialTheme.colorScheme.error)
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        title = { Text("删除「${original?.name}」？") }, text = { Text("全队将不再看到这个赛会，比赛和个人赛会会保留。") },
        confirmButton = { TextButton({ deleting = false; send(true) }, Modifier.testTag("team-cup-confirm")) { Text("删除赛会") } },
        dismissButton = { TextButton({ deleting = false }) { Text("取消") } })
    issue?.let { message ->
        AlertDialog(onDismissRequest = refresh, title = { Text("请核对球队赛会") }, text = { Text(message) },
            confirmButton = { TextButton(refresh) { Text("刷新") } },
            dismissButton = { if (pending != null) TextButton({ send() }) { Text("重试提交") } })
    }
}
