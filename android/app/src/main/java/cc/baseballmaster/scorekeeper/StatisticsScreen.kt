package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Share
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTag as semanticTestTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import cc.baseballmaster.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Year
import java.util.Locale

private enum class StatsCategory(val label: String) { BATTING("打击"), PITCHING("投手"), FIELDING("守备") }
private enum class StatsMetric(val label: String, val category: StatsCategory, val lowFirst: Boolean = false) {
    AVG("打率 AVG", StatsCategory.BATTING), OPS("攻击指数 OPS", StatsCategory.BATTING),
    HITS("安打 H", StatsCategory.BATTING), TOTAL_BASES("打击总垒数 TB", StatsCategory.BATTING), HOMERS("本垒打 HR", StatsCategory.BATTING),
    RBI("打点 RBI", StatsCategory.BATTING), STOLEN("盗垒 SB", StatsCategory.BATTING),
    PA("打席 PA", StatsCategory.BATTING), ERA("防御率 ERA", StatsCategory.PITCHING, true),
    WHIP("每局被上垒率 WHIP", StatsCategory.PITCHING, true), SO("三振 SO", StatsCategory.PITCHING),
    IP("投球局数 IP", StatsCategory.PITCHING), PITCHES("用球数 P", StatsCategory.PITCHING),
    FPCT("守备率 FPCT", StatsCategory.FIELDING), PO("刺杀 PO", StatsCategory.FIELDING),
    ASSISTS("助杀 A", StatsCategory.FIELDING), ERRORS("失误 E", StatsCategory.FIELDING, true),
    DOUBLE_PLAYS("参与双杀 DP", StatsCategory.FIELDING),
    CATCHER_CAUGHT_STEALING("捕手阻杀 CCS", StatsCategory.FIELDING),
    PASSED_BALLS("捕逸 PB", StatsCategory.FIELDING, true),
}
internal fun rate(n: Double?): String = n?.let { String.format(Locale.US, "%.3f", it).let { formatted -> if (it < 1) formatted.removePrefix("0") else formatted } } ?: "—"
internal fun pitchRate(n: Double?): String = n?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
private fun avg(b: BattingLine) = if (b.atBats > 0) b.average else null
private fun ops(b: BattingLine) = if (b.atBats > 0) b.onBasePercentage + b.slugging else null
internal fun era(p: PitchingLine) = if (p.outsRecorded > 0) p.earnedRuns * 21.0 / p.outsRecorded else null
private fun whip(p: PitchingLine) = if (p.outsRecorded > 0) (p.walks + p.hits) * 3.0 / p.outsRecorded else null
private fun fpct(f: FieldingLine) = (f.putouts + f.assists + f.errors).let { if (it > 0) (f.putouts + f.assists).toDouble() / it else null }
private fun innings(p: PitchingLine) = "${p.outsRecorded / 3}.${p.outsRecorded % 3}"
private fun recorded(row: SeasonPlayerStatistics, category: StatsCategory): Boolean = when (category) {
    StatsCategory.BATTING -> row.batting != BattingLine()
    StatsCategory.PITCHING -> row.pitching != PitchingLine()
    StatsCategory.FIELDING -> row.fielding != FieldingLine()
}
private fun metricValue(row: SeasonPlayerStatistics, metric: StatsMetric): Double? = when (metric) {
    StatsMetric.AVG -> avg(row.batting); StatsMetric.OPS -> ops(row.batting)
    StatsMetric.TOTAL_BASES -> row.batting.totalBases.toDouble()
    StatsMetric.HITS -> row.batting.hits.toDouble(); StatsMetric.HOMERS -> row.batting.homeRuns.toDouble()
    StatsMetric.RBI -> row.batting.runsBattedIn.toDouble(); StatsMetric.STOLEN -> row.batting.stolenBases.toDouble()
    StatsMetric.PA -> row.batting.plateAppearances.toDouble(); StatsMetric.ERA -> era(row.pitching)
    StatsMetric.WHIP -> whip(row.pitching); StatsMetric.SO -> row.pitching.strikeouts.toDouble()
    StatsMetric.IP -> row.pitching.outsRecorded.toDouble(); StatsMetric.PITCHES -> row.pitching.pitches.toDouble()
    StatsMetric.FPCT -> fpct(row.fielding); StatsMetric.PO -> row.fielding.putouts.toDouble()
    StatsMetric.ASSISTS -> row.fielding.assists.toDouble(); StatsMetric.ERRORS -> row.fielding.errors.toDouble()
    StatsMetric.DOUBLE_PLAYS -> row.fielding.doublePlays.toDouble()
    StatsMetric.CATCHER_CAUGHT_STEALING -> row.fielding.catcherCaughtStealing?.toDouble()
    StatsMetric.PASSED_BALLS -> row.fielding.passedBalls?.toDouble()
}

@Composable
private fun StatsPicker(label: String, selected: String, values: Map<String, String>, tag: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button) { open = true }
            .semantics { contentDescription = label }
            .testTag(tag).padding(horizontal = 3.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(values[selected].orEmpty(), color = MaterialTheme.colorScheme.primary, fontSize = 16.sp,
                modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(open, { open = false }, Modifier.semantics { testTagsAsResourceId = true }) {
            values.forEach { (key, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onSelect(key) },
                    modifier = Modifier.testTag("$tag-option-$key"))
            }
        }
    }
}

@Composable
internal fun StatisticsSegmented(label: String, values: Map<String, String>, selected: String, onSelect: (String) -> Unit) {
    val shape = ProductCorners.segment
    val columns = if (values.size > 2 && LocalDensity.current.fontScale > 1.2f) 2 else values.size
    Column(Modifier.fillMaxWidth().clip(ProductCorners.segmented).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)).selectableGroup()) {
        values.entries.toList().chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(3.dp),verticalAlignment=Alignment.CenterVertically) {
                row.forEach { (key,text) ->
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                        .background(if (selected == key) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                        .toggleable(value = selected == key, role = Role.RadioButton, onValueChange = { if (it) onSelect(key) })
                        .testTag("choice-$label-$key"), contentAlignment = Alignment.Center) {
                        Text(text, Modifier.padding(horizontal = 3.dp, vertical = 5.dp), fontSize = 12.sp,
                            fontWeight = if (selected == key) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected == key) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
                repeat(columns-row.size) {Spacer(Modifier.weight(1f))}
            }
        }
    }
}

@Composable
private fun StatisticsMetricGrid(values: List<Pair<String, String>>, tagPrefix: String? = null) {
    BoxWithConstraints {
        val minimum = if (LocalDensity.current.fontScale > 1.2f) 132 else 92
        val count = (maxWidth.value / minimum).toInt().coerceIn(2, 6)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            values.chunked(count).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { (label, value) ->
                        val metricModifier = if (tagPrefix == null) Modifier else Modifier.semantics(mergeDescendants = true) {
                            semanticTestTag = "$tagPrefix-$label"; contentDescription = "$label：$value"
                        }
                        Column(Modifier.weight(1f).then(metricModifier), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(value, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PlayerStatisticsMetrics(category: StatsCategory, row: SeasonPlayerStatistics, coachOnly: Boolean) {
    if (category == StatsCategory.BATTING) {
        val b = row.batting
        Column(Modifier.fillMaxWidth().testTag("stats-player-summary-BATTING"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PlayerBattingHighlights(b)
            CardBlock {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("筛选范围统计", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text("${row.games} 场", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("打席 ${b.plateAppearances} · 打数 ${b.atBats} · 安打 ${b.hits} · 打点 ${b.runsBattedIn}",
                    Modifier.testTag("stats-player-batting-totals"), fontSize = 12.sp)
                StatisticsMetricGrid(listOf(
                    "打席 PA" to "${b.plateAppearances}", "打数 AB" to "${b.atBats}", "安打 H" to "${b.hits}",
                    "得分 R" to "${b.runs}", "打点 RBI" to "${b.runsBattedIn}", "二垒安打 2B" to "${b.doubles}",
                    "三垒安打 3B" to "${b.triples}", "本垒打 HR" to "${b.homeRuns}", "保送 BB" to "${b.walks}",
                    "触身球 HBP" to "${b.hitByPitch}", "三振 SO" to "${b.strikeouts}", "盗垒 SB" to "${b.stolenBases}",
                    "盗垒失败 CS" to "${b.caughtStealing}", "牺牲打 SAC" to "${b.sacrifices}", "打击总垒数 TB" to "${b.totalBases}",
                ), "stats-player-batting")
            }
        }
        return
    }
    CardBlock(Modifier.testTag("stats-player-summary-${category.name}")) {
        Text(category.label, fontWeight = FontWeight.Bold)
        when (category) {
            StatsCategory.BATTING -> Unit
            StatsCategory.PITCHING -> if (coachOnly) {
                Text("教练投手模式：投手数据不适用", Modifier.testTag("stats-player-pitching-not-applicable"))
            } else {
                val p = row.pitching
                StatisticsMetricGrid(listOf(
                    "投球局数 IP" to innings(p), "防御率 ERA" to pitchRate(era(p)), "每局被上垒率 WHIP" to pitchRate(whip(p)),
                    "用球数 P" to "${p.pitches}", "好球 S" to "${p.strikes}", "面对打者 BF" to "${p.battersFaced}",
                    "被安打 H" to "${p.hits}", "失分 R" to "${p.runs}", "自责分 ER" to "${p.earnedRuns}",
                    "保送 BB" to "${p.walks}", "触身球 HBP" to "${p.hitByPitch}", "三振 SO" to "${p.strikeouts}",
                    "暴投 WP" to "${p.wildPitches}",
                ), "stats-player-pitching")
            }
            StatsCategory.FIELDING -> {
                val f = row.fielding
                StatisticsMetricGrid(listOf(
                    "守备率 FPCT" to rate(fpct(f)), "守备机会 TC" to "${f.putouts + f.assists + f.errors}",
                    "刺杀 PO" to "${f.putouts}", "助杀 A" to "${f.assists}", "失误 E" to "${f.errors}", "参与双杀 DP" to "${f.doublePlays}",
                    "捕手阻杀 CCS" to (f.catcherCaughtStealing?.toString() ?: "—"), "捕逸 PB" to (f.passedBalls?.toString() ?: "—"),
                ), "stats-player-fielding")
                CatcherStatisticsNote()
            }
        }
    }
}

/** Primary rates are readable before the longer counting-statistics grid. */
@Composable
private fun PlayerBattingHighlights(b: BattingLine) {
    val values = listOf(
        Triple("打率 AVG", "AVG", rate(avg(b))),
        Triple("上垒率 OBP", "OBP", rate(if (b.atBats + b.walks + b.hitByPitch + b.sacrifices > 0) b.onBasePercentage else null)),
        Triple("长打率 SLG", "SLG", rate(if (b.atBats > 0) b.slugging else null)),
        Triple("攻击指数 OPS", "OPS", rate(ops(b))),
    )
    val largeType = LocalDensity.current.fontScale > 1.25f
    BoxWithConstraints {
        val columns = if (maxWidth < 300.dp || largeType) 2 else 4
        // Keep five-character rates such as 1.100 on one line on a narrow cover display.
        val horizontalPadding = if (columns == 4 && maxWidth < 320.dp) 5.dp else 6.dp
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            values.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { (label, short, value) ->
                        val tint = when (short) { "AVG" -> MaterialTheme.colorScheme.primary; "OPS" -> ProductAmber; else -> MaterialTheme.colorScheme.onSurface }
                        Surface(Modifier.weight(1f).semantics(mergeDescendants = true) {
                            semanticTestTag = "stats-player-batting-$label"; contentDescription = "$label：$value"
                        }, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))) {
                            Column(Modifier.padding(horizontal = horizontalPadding, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(value, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = tint)
                                Text(short, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerRecentSummary(title: String, tag: String, row: SeasonPlayerStatistics) {
    CardBlock(Modifier.testTag(tag)) {
        Text(title, fontWeight = FontWeight.Bold)
        Text("${row.games} 场 · ${row.batting.hits} 安打 · ${row.batting.atBats} 打数 · ${row.batting.runsBattedIn} 打点",
            Modifier.testTag("$tag-totals"), fontSize = 12.sp)
        StatisticsMetricGrid(listOf("打率 AVG" to rate(avg(row.batting)), "攻击指数 OPS" to rate(ops(row.batting))), tag)
    }
}

@Composable
internal fun ReportShareButton(
    label: String,
    tag: String,
    mime: String = "application/pdf",
    iconOnly: Boolean = false,
    previewTitle: String = label,
    generate: (android.content.Context) -> java.io.File,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var choose by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var previewPath by rememberSaveable(tag) { mutableStateOf<String?>(null) }
    val isPdf = mime == "application/pdf"

    fun runExport(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                operation()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                error = failure.message ?: "导出未完成"
            } finally {
                busy = false
            }
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null) runExport {
            val snapshot = previewPath
            withContext(Dispatchers.IO) {
                val file = if (snapshot != null) java.io.File(snapshot) else generate(context)
                context.contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
                    ?: error("无法写入所选文件")
            }
            saved = true
        }
    }
    fun share(file: java.io.File?) = runExport {
        ReportExport.share(context, file ?: withContext(Dispatchers.IO) { generate(context) })
    }
    fun open() {
        if (isPdf) runExport { previewPath = withContext(Dispatchers.IO) { generate(context).absolutePath } }
        else choose = true
    }
    if (iconOnly) IconButton(onClick = { open() }, enabled = !busy, modifier = Modifier.size(48.dp).testTag(tag)) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "正在生成报告" }, strokeWidth = 2.dp)
        else Icon(Icons.Outlined.Share, contentDescription = label, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
    } else TextButton(onClick = { open() }, enabled = !busy, modifier = Modifier.testTag(tag)) {
        Text(if (busy) "正在生成…" else label)
    }
    previewPath?.let { path ->
        val file = java.io.File(path)
        ReportPdfPreview(file, previewTitle, busy, onClose = { previewPath = null },
            onSave = { saveLauncher.launch(file.name) }, onShare = { share(file) })
    }
    if (choose) AlertDialog(onDismissRequest = { choose = false }, title = { Text(label) },
        confirmButton = { TextButton({ choose = false; saveLauncher.launch("比赛海报.png") }) { Text("保存到文件") } },
        dismissButton = { TextButton({ choose = false; share(null) }) { Text("系统分享") } })
    if (error != null) AlertDialog(onDismissRequest = { error = null }, title = { Text("导出未完成") }, text = { Text(error.orEmpty()) }, confirmButton = { TextButton({ error = null }) { Text("知道了") } })
    if (saved) AlertDialog(onDismissRequest = { saved = false }, title = { Text("已保存") }, confirmButton = { TextButton({ saved = false }) { Text("完成") } })
}

@Composable
internal fun StatisticsScreen(
    model: ScorekeeperViewModel,
    sharing: AndroidTeamSharing = model.sharing,
    localRosters: List<Team> = model.rosters,
    localGames: List<Game> = model.games,
    scopedSharedTeamID: String? = null,
) {
    val scoped = scopedSharedTeamID != null
    val localTeams = remember(localRosters, localGames, scoped) {
        if (scoped) emptyList() else LocalMatchSource.statisticsTeams(localRosters, localGames)
    }
    var teamID by rememberSaveable { mutableStateOf<String?>(null) }
    var refreshCount by remember { mutableIntStateOf(0) }
    var shared by remember { mutableStateOf(SharedStatisticsResult()) }
    var syncing by remember { mutableStateOf(true) }
    val preferShared = !scoped && localTeams.isEmpty()
    val selectedSharedID = scopedSharedTeamID ?: teamID?.takeIf { it.startsWith("shared:") }?.removePrefix("shared:")
    LaunchedEffect(sharing, selectedSharedID, preferShared, refreshCount) {
        syncing = true
        if (scoped) shared = SharedStatisticsResult()
        try {
            shared = sharing.sharedStatistics(selectedSharedID, preferShared, verifyAccess = scoped)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            shared = SharedStatisticsResult(message = "暂时无法读取共享统计，请重试。")
        } finally {
            syncing = false
        }
    }
    val access = if (!scoped) rememberSeasonWorkspace(sharing, localGames, localRosters, shared, refreshCount) else null
    val workspace = access?.getOrNull()
    val teams = if (scopedSharedTeamID != null) {
        // The dedicated shared-team view never falls back to local identities.
        listOfNotNull(shared.team?.takeIf { !syncing && it.id == sharedStatisticsID(scopedSharedTeamID) })
    } else workspace?.facts?.teams.orEmpty().values.filter { team ->
        val canonical = workspace?.book?.team(team.id)
        canonical == team.id || canonical !in workspace?.facts?.teams.orEmpty()
    }
    LaunchedEffect(syncing, shared.memberships, scoped) {
        if (!scoped && !syncing && selectedSharedID != null && shared.memberships.none { it.id == selectedSharedID }) teamID = null
    }
    var from by rememberSaveable { mutableStateOf<String?>("${Year.now().value}-01-01") }
    var to by rememberSaveable { mutableStateOf<String?>("${Year.now().value}-12-31") }
    var cupID by rememberSaveable { mutableStateOf<String?>(null) }
    var manageCupID by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableStateOf("") }
    val overlays = rememberSaveableStateHolder()
    var scopeOwnerTeamID by rememberSaveable { mutableStateOf<String?>(null) }
    var modeKey by rememberSaveable { mutableStateOf("all") }
    var categoryName by rememberSaveable { mutableStateOf(StatsCategory.BATTING.name) }
    var metricName by rememberSaveable { mutableStateOf(StatsMetric.AVG.name) }
    var metricMenu by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var recordsOnly by rememberSaveable { mutableStateOf(true) }
    var ascending by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<Set<String>?>(null) }
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    var filterDraft by rememberSaveable { mutableStateOf<Set<String>?>(null) }
    var playerID by rememberSaveable { mutableStateOf<String?>(null) }
    if (!scoped && workspace == null) {
        ProductTabHeader("统计")
        if (access == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else CardBlock {
            Text("无法读取统计或赛会资料，原记录已保留。")
            TextButton({ refreshCount++ }) { Text("重新读取") }
        }
        return
    }
    if (teams.isEmpty()) {
        if (!scoped) ProductTabHeader("统计")
        CardBlock(Modifier.testTag(if (scoped) "shared-stats-access-state" else "stats-empty")) {
            when {
                syncing -> Text("正在核对共享球队访问权限…")
                shared.message != null || scoped -> {
                    Text(shared.message ?: "当前设备无法访问这支共享球队。")
                    TextButton({ refreshCount++ }, Modifier.testTag("stats-retry-shared")) { Text("重试") }
                }
                else -> {
                    Text("还没有球队", fontWeight = FontWeight.Bold)
                    Text("可在球队页面创建球队或加入共享球队。")
                }
            }
        }
        return
    }
    val team = teams.firstOrNull { it.id == teamID }
        ?: teams.firstOrNull { it.id == workspace?.book?.team(model.currentTeamID.orEmpty()) }
        ?: teams.firstOrNull { it.id == model.currentTeamID } ?: teams.first()
    val sharedTeam = team.source == "shared"
    val matchingShared = shared.team?.id == team.id
    val games = if (sharedTeam) shared.games.takeIf { matchingShared }.orEmpty() else localGames
    val sharedNote = if (!sharedTeam) null else when {
        syncing || !matchingShared -> "正在刷新共享球队统计。"
        shared.message != null -> shared.message
        shared.unavailableCount > 0 -> "有 ${shared.unavailableCount} 场已结束比赛暂无法计入。"
        else -> "按最近同步的已结束比赛汇总。"
    }
    // The Tab's SaveableStateHolder can restore these slots after the current
    // team has changed elsewhere. Save the owner, not only remember inputs, so
    // the first frame never applies another team's IDs or opens its old detail.
    val ownsScope = scopeOwnerTeamID == null || scopeOwnerTeamID == team.id
    SideEffect {
        if (scopeOwnerTeamID == null) scopeOwnerTeamID = team.id
        if (!ownsScope) {
            selected = null
            filterOpen = false
            filterDraft = null
            playerID = null
            scopeOwnerTeamID = team.id
        }
    }
    val mode = GameMode.entries.firstOrNull { it.name == modeKey }
    val category = StatsCategory.valueOf(categoryName)
    val metric = StatsMetric.valueOf(metricName)
    val requested = SeasonQuery(team.id, cupID, from, to, mode?.seasonCode, if (ownsScope) selected else null)
    fun applyScope(next: SeasonQuery) {
        next.team?.let { if (it != team.id) teamID = it; scopeOwnerTeamID = it }
        cupID = next.cup
        from = next.from
        to = next.to
        selected = next.selected
        modeKey = GameMode.entries.firstOrNull { it.seasonCode == next.mode }?.name ?: "all"
        filterOpen = false
        filterDraft = null
        playerID = null
        page = ""
    }
    val response = if (workspace == null) null else seasonValue(workspace.facts, workspace.book, requested) {
        val (view, choices) = workspace.facts.teamOverview(workspace.book, requested)
        Triple(view, workspace.facts.summary(view, workspace.book), choices)
    }
    val view = response?.getOrNull()?.first
    val choices = response?.getOrNull()?.third.orEmpty()
    val request = view?.query ?: requested
    val teamSelection = request.selected
    val year = request.calendarYear ?: Year.now().value
    fun manageCups(id: String?) {
        overlays.removeState("cups")
        manageCupID = id
        page = "cups"
    }
    if (request.cup != cupID) SideEffect {
        cupID = request.cup
        selected = null
        playerID = null
    }
    val eligible = if (scoped) remember(team, games, year, mode) {
        SeasonStatisticsCalculator.calculate(team, games, year, mode)
    } else null
    val eligibleIDs = remember(eligible, view) {
        view?.matches?.mapTo(linkedSetOf()) { it.display("source") } ?: eligible?.games.orEmpty().map { it.id }.toSet()
    }
    val selectedValid = teamSelection?.intersect(eligibleIDs)
    val summary = if (scoped) remember(eligible, selectedValid) {
        if (selectedValid == null) requireNotNull(eligible) else SeasonStatisticsCalculator.calculate(team, games, year, mode, selectedValid)
    } else response?.getOrNull()?.second
    if (workspace != null && page == "links") {
        ProductPage("合并统计", onBack = { page = "" }, busy = workspace.saving, backTag = "stats-links-back") {
            SeasonLinks(workspace.facts, workspace.book, team.id, workspace.saving, workspace.save)
        }
    }
    if (summary == null) {
        ProductTabHeader("统计")
        if (response == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else CardBlock {
            Text("当前统计资料存在冲突，请核对比赛来源和合并统计的记录。")
            TextButton({ page = "links" }) { Text("检查合并统计") }
        }
        return
    }
    val scopeLabel = view?.title?.takeIf { request.cup != null || request.calendarYear == null }
    val export: @Composable () -> Unit = {
        if (!sharedTeam || matchingShared && !syncing) {
            ReportShareButton("导出 PDF", "export-team-season-pdf", iconOnly = true, previewTitle = if (scopeLabel == null) "球队年度报告" else "球队统计报告") { context ->
                ReportExport.team(context, team, year, mode, summary, isFiltered = selectedValid != null, sourceNote = sharedNote, range = scopeLabel)
            }
        }
    }
    if (scoped) {
        Row(Modifier.fillMaxWidth().testTag("shared-stats-scope"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(team.name, style = MaterialTheme.typography.titleLarge)
                Text("共享球队 · 已结束的正式比赛", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            export()
        }
    } else {
        ProductTabHeader("统计", leading = { StatisticsHelp { page = "links" } }, trailing = export)
    }
    Surface(shape = if (useReducedCorners) ProductCorners.card else RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)) {
            val teamLabels = teams.associate { candidate -> candidate.id to (candidate.name + when {
                candidate.source == "shared" -> " · 共享球队"
                candidate.source == "sharedSnapshot" -> " · 本机共享名单记录"
                candidate.source == "sharedOpponent" -> " · 共享比赛对手"
                candidate.archived -> " · 已归档"
                candidate.isOpponent -> " · 对手"
                else -> " · 本机"
            }) }
            val periodKey = request.calendarYear?.toString() ?: if (from == null && to == null) "all" else "dates"
            val yearLabels = remember(games, year, from, to, scoped) {
                buildMap {
                    if (!scoped) put("all", "全部时间")
                    for (value in (SeasonStatisticsCalculator.years(games) + year).distinct().sortedDescending()) {
                        put(value.toString(), "$value 年")
                    }
                    if (periodKey == "dates") put("dates", if (from == to) from.orEmpty() else "$from 至 $to")
                }
            }
            if (!scoped) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StatsPicker("球队", team.id, teamLabels, "stats-team-picker", Modifier.weight(1f)) {
                        teamID = it
                        applyScope(request.copy(team = it, selected = null))
                    }
                    TextButton({ manageCups(request.cup) }, Modifier.testTag("stats-open-cups")) { Text("赛会管理") }
                }
                HorizontalDivider()
            }
            StatsPicker("年度", periodKey, yearLabels, "stats-season-picker") { key ->
                if (key != "dates") {
                    from = key.toIntOrNull()?.let { "$it-01-01" }
                    to = key.toIntOrNull()?.let { "$it-12-31" }
                }
            }
            if (choices.isNotEmpty()) {
                SeasonCupMenu(choices, request.cup, "stats-cup") { applyScope(request.forCup(it)) }
            } else if (scoped) Text("按比赛日期自动归入年度，无需创建或划分赛季。",
                modifier = Modifier.padding(vertical = 5.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if(team.source=="sharedSnapshot") Text("本机统计 · 未计入球队正式档案", Modifier.testTag("stats-shared-snapshot-note"), fontSize=12.sp)
            if (sharedTeam) {
                Text(requireNotNull(sharedNote), Modifier.testTag("stats-shared-source-note"), fontSize = 12.sp)
                TextButton({ refreshCount++ }, enabled = !syncing, modifier = Modifier.testTag("stats-refresh-shared")) { Text("刷新球队统计") }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stats-open-game-filter").clickable(role = Role.Button) {
                overlays.removeState("filter")
                filterDraft = selectedValid ?: eligibleIDs
                filterOpen = true
            }, horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.List, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text("筛选比赛", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                Text("已选 ${selectedValid?.size ?: eligibleIDs.size} / ${eligibleIDs.size} 场", Modifier.testTag("stats-game-scope"),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (teamSelection != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ selected = null }, Modifier.testTag("stats-reset-games")) { Text("恢复当前范围全选") }
                if (!scoped && !selectedValid.isNullOrEmpty()) {
                    TextButton({ overlays.removeState("destination"); page = "destination" },
                        Modifier.testTag("stats-add-cup")) { Text("加入赛会") }
                }
            }
        }
    }
    if (sharedTeam && !matchingShared) return
    StatisticsSegmented("比赛模式", mapOf("all" to "全部模式", *GameMode.entries.map { it.name to it.title }.toTypedArray()), modeKey) { modeKey = it }
    CardBlock {
        if (view != null && view.conflictingSources > 0) {
            Text("比赛库中有 ${view.conflictingSources} 场的本机与共享记录不一致，暂未计入。其他比赛照常统计。",
                style = MaterialTheme.typography.bodySmall)
        }
        if (summary.incomplete > 0) Text(if (scoped) "含待复核比赛" else "${summary.incomplete} 场个人记录不完整，比分仍计入。", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        Text("${summary.games.size} 场比赛 · ${summary.wins}胜${summary.losses}负${summary.ties}平", Modifier.testTag("stats-team-record"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        StatisticsMetricGrid(listOf("累计得分" to "${summary.runs}", "累计失分" to "${summary.runsAllowed}", "净胜分" to "${summary.runs - summary.runsAllowed}"))
    }
    if (summary.games.isNotEmpty() && (!sharedTeam || matchingShared && !syncing)) {
        val filtered = selectedValid != null || mode != null || scopeLabel != null
        AnalysisEntry(if (filtered) "分析筛选比赛" else "分析全年比赛", "stats-open-game-analysis") {
            model.openSeasonAnalysis(team, year, summary, filtered, scopeLabel)
        }
    }
    if (summary.pending > 0) Text("${summary.pending} 条记录待确认", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
    StatisticsSegmented("统计分类", StatsCategory.entries.associate { it.name to it.label }, categoryName) {
        categoryName = it
        val first = StatsMetric.entries.first { metric -> metric.category.name == it }
        metricName = first.name; ascending = first.lowFirst
    }
    CardBlock(Modifier.testTag("stats-summary-${category.name}")) {
        if (category == StatsCategory.PITCHING && (mode == GameMode.coachPitch ||
            summary.games.isNotEmpty() && summary.games.all { it.rules.mode == GameMode.coachPitch })) {
            Text("教练投手模式：投手数据不适用")
        }
        else when (category) {
            StatsCategory.BATTING -> {
                val b = summary.batting
                StatisticsMetricGrid(listOf("打率 AVG" to rate(avg(b)), "上垒率 OBP" to rate(if (b.atBats + b.walks + b.hitByPitch + b.sacrifices > 0) b.onBasePercentage else null), "长打率 SLG" to rate(if (b.atBats > 0) b.slugging else null), "攻击指数 OPS" to rate(ops(b)), "打席 PA" to "${b.plateAppearances}", "打数 AB" to "${b.atBats}", "安打 H" to "${b.hits}", "打击总垒数 TB" to "${b.totalBases}", "本垒打 HR" to "${b.homeRuns}", "打点 RBI" to "${b.runsBattedIn}", "保送 BB" to "${b.walks}", "三振 SO" to "${b.strikeouts}", "盗垒 SB" to "${b.stolenBases}"))
            }
            StatsCategory.PITCHING -> {
                val p = summary.pitching
                StatisticsMetricGrid(listOf("投球局数 IP" to innings(p), "防御率 ERA" to pitchRate(era(p)), "每局被上垒率 WHIP" to pitchRate(whip(p)), "用球数 P" to "${p.pitches}", "好球 S" to "${p.strikes}", "面对打者 BF" to "${p.battersFaced}", "被安打 H" to "${p.hits}", "失分 R" to "${p.runs}", "自责分 ER" to "${p.earnedRuns}", "保送 BB" to "${p.walks}", "三振 SO" to "${p.strikeouts}", "暴投 WP" to "${p.wildPitches}"))
            }
            StatsCategory.FIELDING -> {
                val f = summary.fielding
                StatisticsMetricGrid(listOf("守备率 FPCT" to rate(fpct(f)), "守备机会 TC" to "${f.putouts + f.assists + f.errors}", "刺杀 PO" to "${f.putouts}", "助杀 A" to "${f.assists}", "失误 E" to "${f.errors}", "参与双杀 DP" to "${f.doublePlays}",
                    "捕手阻杀 CCS" to (f.catcherCaughtStealing?.toString() ?: "—"), "捕逸 PB" to (f.passedBalls?.toString() ?: "—")), "stats-team-fielding")
                CatcherStatisticsNote()
            }
        }
    }
    if (summary.games.isEmpty()) CardBlock {
        Text(if (eligibleIDs.isEmpty()) "当前范围没有比赛" else if (selectedValid?.isEmpty() == true) "当前未选择比赛" else "当前范围还没有已结束的比赛")
        if (!scoped && eligibleIDs.isEmpty()) {
            TextButton({ applyScope(SeasonQuery(team = team.id)) }, Modifier.testTag("stats-clear-scope")) { Text("查看全部时间") }
        } else if (selectedValid?.isEmpty() != true) Text("完成并保存比赛后会自动加入可选范围。", fontSize = 12.sp)
    }
    Text("球员表现", fontWeight = FontWeight.Bold, fontSize = 16.sp)
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("stats-search"),
        label = { Text("搜索姓名、英文名或背号") }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        trailingIcon = if (query.isNotEmpty()) {
            { TextButton({ query = "" }, Modifier.testTag("stats-clear-search")) { Text("清空") } }
        } else null)

    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(recordsOnly, { recordsOnly = it }, Modifier.testTag("stats-records-only"))
        Text("仅显示有记录球员")
        Spacer(Modifier.weight(1f))
        TextButton({ ascending = !ascending }, Modifier.testTag("stats-sort-direction")) { Text(if (ascending) "升序" else "降序") }
    }
    val rows = remember(summary.players, query, recordsOnly, category, metric, ascending) { summary.players.filter { row ->
        (!recordsOnly || recorded(row, category)) && listOf(row.player.name, row.player.englishName, row.player.jerseyNumbers.joinToString(" ")).any { it.contains(query.trim(), ignoreCase = true) }
    }.sortedWith { a, b ->
        val x = metricValue(a, metric)
        val y = metricValue(b, metric)
        when { x == null && y != null -> 1; x != null && y == null -> -1; x != null && y != null && x != y -> if (ascending) x.compareTo(y) else y.compareTo(x); else -> compareValuesBy(a, b, { it.player.number.toIntOrNull() ?: 0 }, { it.player.name }, { it.player.id }) }
    } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton({ metricMenu = true }, Modifier.testTag("stats-sort-picker")) { Text("排序：${metric.label}") }
            DropdownMenu(expanded = metricMenu, onDismissRequest = { metricMenu = false }) {
                StatsMetric.entries.filter { it.category == category }.forEach { option ->
                    DropdownMenuItem(text = { Text(option.label) }, onClick = {
                        metricName = option.name; ascending = option.lowFirst; metricMenu = false
                    })
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("${rows.size} 名球员", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    }
    if (rows.isEmpty()) CardBlock { Text("没有符合条件的球员"); Text("可清空搜索或关闭“仅显示有记录球员”。", fontSize = 12.sp) }
    rows.forEach { row ->
        CardBlock(Modifier.testTag("stats-player-${row.player.id}").clickable { playerID = row.player.id }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.player.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("#${row.player.number} · ${row.games} 场" + if (row.currentRoster) "" else " · 历史球员", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(when (category) { StatsCategory.BATTING -> "打率 ${rate(avg(row.batting))} · 安打 ${row.batting.hits} · TB ${row.batting.totalBases} · 打点 ${row.batting.runsBattedIn}"; StatsCategory.PITCHING -> "ERA ${pitchRate(era(row.pitching))} · ${innings(row.pitching)} 局 · 三振 ${row.pitching.strikeouts}"; StatsCategory.FIELDING -> "守备率 ${rate(fpct(row.fielding))} · 刺杀 ${row.fielding.putouts} · 助杀 ${row.fielding.assists}" })
        }
    }
    if (workspace != null && view != null) {
        if (page == "cups") overlays.SaveableStateProvider("cups") {
            SeasonCups(workspace.facts, workspace.book, view, workspace.saving, workspace.save, { page = "" },
                ::applyScope, initialCup = manageCupID)
        }
        if (page == "destination" && ownsScope) overlays.SaveableStateProvider("destination") {
            SeasonCupDestination(workspace.facts, workspace.book, selectedValid.orEmpty(), workspace.saving,
                workspace.save, { page = "" }) { saved ->
                    val target = workspace.facts.participants(workspace.book, saved, team.id)
                    if (target.suggestedTeam != null) applyScope(SeasonQuery(team = target.suggestedTeam, cup = saved.id))
                    else manageCups(saved.id)
                }
        }
        if (ownsScope && filterOpen) overlays.SaveableStateProvider("filter") {
            SeasonFilters(workspace.facts, workspace.book, view, { filterOpen = false; filterDraft = null },
                originalControls = true, teamCups = choices, apply = ::applyScope)
        }
    } else if (ownsScope && filterOpen && eligible != null) {
        val draft = filterDraft ?: selectedValid ?: eligibleIDs
        FormPage("筛选比赛", false, true, "stats-save-filter", "完成", { filterOpen = false; filterDraft = null }, {
            val validDraft = draft.intersect(eligibleIDs)
            selected = if (validDraft == eligibleIDs) null else validDraft
            filterOpen = false; filterDraft = null
        }) {
            Text("选择参与统计的比赛", fontWeight = FontWeight.Bold)
            Row { TextButton({ filterDraft = eligibleIDs }) { Text("全选") }; TextButton({ filterDraft = emptySet() }) { Text("清除") } }
            eligible.games.forEach { game ->
                Row(Modifier.fillMaxWidth().clickable { filterDraft = if (game.id in draft) draft - game.id else draft + game.id }) {
                    Checkbox(game.id in draft, { checked -> filterDraft = if (checked) draft + game.id else draft - game.id }, Modifier.testTag("stats-team-game-${game.id}"))
                    Column(Modifier.weight(1f).padding(top = 8.dp)) {
                        Text("${game.away.name} vs ${game.home.name}")
                        Text("${game.awayRuns} : ${game.homeRuns} · ${game.rules.mode.title}", fontSize = 12.sp)
                        Text(MatchDates.label(game), Modifier.testTag("stats-team-game-date-${game.id}"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    val player = if (ownsScope) summary.players.firstOrNull { it.player.id == playerID } else null
    if (player != null) key(team.id, player.player.id) {
        val allYears = if (workspace != null && scopeLabel == null) seasonValue(workspace.facts, workspace.book, team.id) {
            val all = workspace.facts.overview(workspace.book, SeasonQuery(team = team.id))
            workspace.facts.selectedGames(all, workspace.book)
        } else null
        val detailGames = when {
            workspace == null -> games
            scopeLabel != null -> summary.games
            else -> allYears?.getOrNull()
        }
        if (detailGames != null) PlayerStatisticsDetail(team, player, model, year, modeKey, categoryName,
            selectedValid ?: eligibleIDs, statisticsGames = detailGames, sourceNote = sharedNote, sharing = sharing,
            scopeLabel = scopeLabel, season = workspace?.facts) { playerID = null }
        else if (allYears?.isFailure == true) AlertDialog(onDismissRequest = { playerID = null },
            title = { Text("无法读取完整统计") }, text = { Text("请检查球员身份关联后重试。") },
            confirmButton = { TextButton({ playerID = null }) { Text("完成") } })
    }
}

/** Roster and statistics visits share the same projections and selection behavior. */
@Composable
internal fun PlayerStatisticsDetail(
    team: Team,
    player: SeasonPlayerStatistics,
    model: ScorekeeperViewModel,
    initialYear: Int = Year.now().value,
    initialModeKey: String = "all",
    initialCategoryName: String = "BATTING",
    initialGameIDs: Set<String>? = null,
    statisticsGames: List<Game> = model.games,
    sourceNote: String? = null,
    sharing: AndroidTeamSharing = model.sharing,
    scopeLabel: String? = null,
    season: SeasonFacts? = null,
    onClose: () -> Unit,
) {
    val sharedTeamID = team.id.takeIf { team.source == "shared" }?.removePrefix("shared:")
    val coroutineScope = rememberCoroutineScope()
    var archive by remember { mutableStateOf<kotlinx.serialization.json.JsonObject?>(null) }
    var openingArchive by remember { mutableStateOf(false) }
    var archiveUnavailable by remember { mutableStateOf(false) }
    var playerYear by rememberSaveable(player.player.id) { mutableIntStateOf(initialYear) }
    var playerModeKey by rememberSaveable(player.player.id) { mutableStateOf(initialModeKey) }
    var playerCategoryName by rememberSaveable(player.player.id) { mutableStateOf(initialCategoryName) }
    // iOS passes the eligible team IDs even when no manual subset was selected. This
    // prevents a personal mode change from escaping the team's initial mode scope.
    var inheritedIDs by rememberSaveable(player.player.id) {
        mutableStateOf<Set<String>?>(initialGameIDs)
    }
    val playerMode = GameMode.entries.firstOrNull { it.name == playerModeKey }
    val playerCategory = StatsCategory.valueOf(playerCategoryName)
    val calendarYear = playerYear.takeIf { scopeLabel == null }
    val allPlayerGames = remember(team, player.player, statisticsGames, calendarYear, playerMode, inheritedIDs) {
        PlayerStatisticsProjection.calculate(team, player.player, statisticsGames, calendarYear, playerMode, inheritedIDs)
    }
    val eligiblePlayerIDs = allPlayerGames.eligibleGames.map { it.id }.toSet()
    // A new visit, year or mode selects all then-eligible games, without mutating the team filter.
    // Later data refreshes intersect the selection instead of silently adding unseen games.
    var selectedPlayerGames by rememberSaveable(player.player.id, playerYear, playerModeKey, inheritedIDs) { mutableStateOf(eligiblePlayerIDs) }
    val projection = remember(allPlayerGames, selectedPlayerGames) {
        if (selectedPlayerGames == eligiblePlayerIDs) allPlayerGames else
            PlayerStatisticsProjection.calculate(team, player.player, statisticsGames, calendarYear, playerMode, inheritedIDs, selectedPlayerGames)
    }
    val playerGames = projection.eligibleGames
    val selectedGames = projection.selectedGames
    val selectedPlayerIDs = selectedGames.map { it.id }.toSet()
    val shown = projection.statistics
    var filterOpen by rememberSaveable(player.player.id) { mutableStateOf(false) }
    var filterDraft by rememberSaveable(player.player.id) { mutableStateOf<Set<String>?>(null) }
    fun closeFilter() { filterOpen = false; filterDraft = null }
    ProductPage("球员统计", onBack = onClose, backTag = "stats-player-close", headerTrailing = {
        ReportShareButton("导出 PDF", "export-player-season-pdf", iconOnly = true, previewTitle = if (scopeLabel == null) "球员年度报告" else "球员统计报告") { context ->
            ReportExport.player(context, team, playerYear, shown, selectedGames, eligibleGameCount = eligiblePlayerIDs.size, sourceNote = sourceNote, range = scopeLabel)
        }
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("stats-player-identity"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = androidx.compose.foundation.shape.CircleShape, color = androidx.compose.ui.graphics.Color(0xFF102A43)) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    Text(player.player.number, fontSize = 19.sp, fontWeight = FontWeight.Black, color = androidx.compose.ui.graphics.Color.White)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(player.player.name, Modifier.testTag("stats-player-name"), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (player.player.englishName.isNotBlank()) Text(player.player.englishName, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(player.player.jerseyNumbers.joinToString(" / ") { "#$it" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        CardBlock(Modifier.testTag("stats-player-scope-card")) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (scopeLabel != null) {
                    Text(scopeLabel, Modifier.testTag("stats-player-scope-title").padding(vertical = 8.dp),
                        fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
                } else StatsPicker("统计年度", playerYear.toString(), (SeasonStatisticsCalculator.years(statisticsGames) + playerYear).distinct().sortedDescending()
                    .associate { it.toString() to "${it} 年" }, "stats-player-season-picker") {
                    val chosen = it.toInt()
                    if (chosen != playerYear) { closeFilter(); inheritedIDs = null; playerYear = chosen }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text((if (scopeLabel == null) "$playerYear 年 · " else "") + "已选 ${selectedGames.size} / ${playerGames.size} 场" + if (player.currentRoster) "" else " · 历史球员",
                        Modifier.weight(1f).testTag("stats-player-game-scope"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ filterDraft = selectedPlayerIDs; filterOpen = true }, Modifier.testTag("stats-player-open-game-filter"),
                        contentPadding = PaddingValues(horizontal = 4.dp)) { Text("筛选比赛", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        StatisticsSegmented("球员比赛模式", mapOf("all" to "全部模式", *GameMode.entries.map { it.name to it.title }.toTypedArray()), playerModeKey) { closeFilter(); playerModeKey = it }
        StatisticsSegmented("球员统计分类", StatsCategory.entries.associate { it.name to it.label }, playerCategoryName) { playerCategoryName = it }
        if (projection.scope.incompleteGames > 0) Text("含待复核比赛", Modifier.testTag("stats-player-incomplete"), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        if (projection.scope.pendingRecords > 0) Text("${projection.scope.pendingRecords} 条记录待确认", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        PlayerStatisticsMetrics(playerCategory, shown, playerMode == GameMode.coachPitch || projection.scope.coachPitchOnly)
        if (playerCategory == StatsCategory.BATTING) {
            key(playerYear, playerModeKey) { PlayerContactSummary(player.player.id, selectedGames) }
            Text("表现总结", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            PlayerRecentSummary("近 3 场", "stats-player-recent3", projection.recent3)
            PlayerRecentSummary("近 10 场", "stats-player-recent10", projection.recent10)
            PlayerRecentSummary(if (inheritedIDs == null && selectedGames.size == playerGames.size) "本年度" else "当前筛选", "stats-player-current", shown)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("逐场比赛", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
            TextButton({ selectedPlayerGames = eligiblePlayerIDs }, Modifier.testTag("stats-player-select-all")) { Text("全选") }
            TextButton({ selectedPlayerGames = emptySet() }, Modifier.testTag("stats-player-clear")) { Text("清除") }
        }
        if (playerGames.isEmpty()) CardBlock { Text("这个范围还没有该球员的已结束比赛"); Text("可切换个人年度或比赛模式。", fontSize = 12.sp) }
        playerGames.forEach { game ->
            CardBlock {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(game.id in selectedPlayerIDs, { checked -> selectedPlayerGames = if (checked) selectedPlayerIDs + game.id else selectedPlayerIDs - game.id }, modifier = Modifier.testTag("stats-player-game-${game.id}"))
                    Column(Modifier.weight(1f)) {
                        Text("${game.away.name} vs ${game.home.name}", fontWeight = FontWeight.Bold)
                        Text("${game.awayRuns} : ${game.homeRuns} · ${game.rules.mode.title}")
                        Text(MatchDates.label(game), Modifier.testTag("stats-player-game-date-${game.id}"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                when (playerCategory) {
                    StatsCategory.BATTING -> game.batting[player.player.id]?.let { Text("打数 ${it.atBats} · 安打 ${it.hits} · TB ${it.totalBases} · 打点 ${it.runsBattedIn}", fontSize = 12.sp) } ?: Text("无打击记录", fontSize = 12.sp)
                    StatsCategory.PITCHING -> if (game.rules.mode == GameMode.coachPitch) Text("教练投手模式：投手数据不适用", fontSize = 12.sp)
                        else game.pitching[player.player.id]?.let { Text("投球 ${innings(it)} 局 · 三振 ${it.strikeouts} · ERA ${pitchRate(era(it))}", fontSize = 12.sp) } ?: Text("无投手记录", fontSize = 12.sp)
                    StatsCategory.FIELDING -> game.reportFielding[player.player.id]?.let {
                        Text("刺杀 ${it.putouts} · 助杀 ${it.assists} · 失误 ${it.errors} · CCS ${it.catcherCaughtStealing ?: "—"} · PB ${it.passedBalls ?: "—"}", fontSize = 12.sp)
                    } ?: Text("无守备记录", fontSize = 12.sp)
                }
                TextButton(onClick = {
                    val target = if (season != null) season.archiveTarget(game.id, team.id)
                        else sharedTeamID?.let { it to game.id }
                    if (target == null) {
                        onClose()
                        model.open(game.id)
                    } else {
                        openingArchive = true
                        coroutineScope.launch {
                            try {
                                val document = sharing.match(target.first, target.second)
                                archive = requireNotNull(document.payload?.takeIf { !document.deleted })
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                archiveUnavailable = true
                            } finally {
                                openingArchive = false
                            }
                        }
                    }
                }, Modifier.testTag("player-view-game-${game.id}"), enabled = !openingArchive) { Text("查看比赛") }
            }
        }
    }
    archive?.let { ArchiveGameHistory(it, secure = true) { archive = null } }
    if (archiveUnavailable) AlertDialog(
        onDismissRequest = { archiveUnavailable = false },
        title = { Text("暂时无法打开共享比赛") },
        text = { Text("请确认网络和球队访问权限后重试。") },
        confirmButton = { TextButton({ archiveUnavailable = false }) { Text("知道了") } },
    )
    if (filterOpen) {
        val draft = filterDraft ?: selectedPlayerIDs
        ProductPage("筛选球员比赛", onBack = ::closeFilter, backLabel = "取消", backTag = "stats-player-filter-cancel",
            actionLabel = "完成", actionTag = "stats-player-filter-save", actionAtTop = true,
            onAction = { selectedPlayerGames = draft.intersect(eligiblePlayerIDs); closeFilter() }) {
            Text("选择参与该球员统计和报告的比赛，完成后应用。取消会保留当前范围。", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${draft.intersect(eligiblePlayerIDs).size} / ${playerGames.size} 场", Modifier.weight(1f).testTag("stats-player-filter-draft-scope"), fontSize = 13.sp)
                TextButton({ filterDraft = eligiblePlayerIDs }, Modifier.testTag("stats-player-filter-select-all")) { Text("全选") }
                TextButton({ filterDraft = emptySet() }, Modifier.testTag("stats-player-filter-clear")) { Text("清除") }
            }
            if (playerGames.isEmpty()) CardBlock { Text("这个范围还没有该球员的已结束比赛") }
            playerGames.forEach { game ->
                CardBlock {
                    Row(Modifier.fillMaxWidth().clickable { filterDraft = if (game.id in draft) draft - game.id else draft + game.id },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(game.id in draft, { checked -> filterDraft = if (checked) draft + game.id else draft - game.id },
                            Modifier.testTag("stats-player-filter-game-${game.id}"))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${game.away.name} vs ${game.home.name}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text("${game.awayRuns} : ${game.homeRuns} · ${game.rules.mode.title}", fontSize = 12.sp)
                            Text(MatchDates.label(game), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatcherStatisticsNote() {
    Text("CCS、PB 只计归属已确认的记录；— 表示无可核对的数据。", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun StatisticsHelp(modifier: Modifier = Modifier, links: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton({open=true},modifier) {Icon(Icons.Outlined.Info,contentDescription="统计口径",Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)}
    if(open) AlertDialog(onDismissRequest={open=false},title={Text("统计口径")},text={
        Text("按所选球队和比赛当地日期统计。已结束的观赛记录计入双方，练习和未结束的比赛不计入。\n\nERA 按 7 局计算。局数的小数位表示出局数，0.1 为 1 人出局。\n\n守备率 =（刺杀 + 助杀）÷ 守备机会；DP 为球员参与次数。\n\n“—”表示缺少计算该比率所需的记录。")
    },confirmButton={TextButton({open=false}) {Text("完成")}},
        dismissButton={TextButton({open=false;links()},Modifier.testTag("stats-links")) {Text("合并统计")}})
}
