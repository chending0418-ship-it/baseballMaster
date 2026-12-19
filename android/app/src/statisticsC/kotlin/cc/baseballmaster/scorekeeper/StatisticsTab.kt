package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import android.content.Context
import android.util.AtomicFile
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import java.io.File

internal const val useReducedCorners = true

/** Grouping and links belong to this device. Neither Room nor a shared match is edited. */
internal class SeasonStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "statistics-c.json"))
    fun load() = try { Json.decodeFromString<SeasonBook>(String(file.readFully())) }
        catch (error: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            SeasonBook()
        }
    fun save(book: SeasonBook) {
        val output = file.startWrite()
        try {
            output.write(Json.encodeToString(book).toByteArray())
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }
}

/** Clear the old result immediately on a change of access, match revision or query. */
@Composable
internal fun <T> seasonValue(vararg keys: Any?, read: suspend () -> T): Result<T>? {
    val value by key(keys.toList()) {
        produceState<Result<T>?>(null) {
            value = try { Result.success(withContext(Dispatchers.Default) { read() }) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { Result.failure(error) }
        }
    }
    return value
}

@Composable
internal fun StatisticsTab(model: ScorekeeperViewModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("statistics-c", Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", true)) }
    fun switch(on: Boolean) {
        enabled = on
        prefs.edit().putBoolean("enabled", on).apply()
    }
    if (!enabled) {
        TextButton({ switch(true) }, Modifier.testTag("season-enable")) { Text("启用跨赛季统计") }
        StatisticsScreen(model)
        return
    }

    val store = remember { SeasonStore(context) }
    val saved = seasonValue(store) { withContext(Dispatchers.IO) { store.load() } }
    val changes by model.sharing.scheduleChanges.collectAsState()
    var resume by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(model) {
        resume++
        onPauseOrDispose { }
    }
    val games = model.games
    val rosters = model.rosters
    val source = seasonValue(games, rosters, changes, resume) {
        val writers = withContext(Dispatchers.IO) { model.sharing.local.db.dao().writerGameIDs() }
        SeasonFacts.read(rosters, games, model.sharing.state(), writers.toSet())
    }
    var changed by remember { mutableStateOf<SeasonBook?>(null) }
    var issue by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val facts = source?.getOrNull()
    val book = changed ?: saved?.getOrNull()
    val save: (SeasonBook, () -> Unit) -> Unit = { newBook, finish ->
        if (!saving) {
            saving = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { store.save(newBook) }
                    changed = newBook
                    finish()
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { issue = true }
                finally { saving = false }
            }
        }
    }

    var queryJson by rememberSaveable { mutableStateOf("{}") }
    val request = remember(queryJson) { Json.decodeFromString<SeasonQuery>(queryJson) }
    fun select(q: SeasonQuery) { queryJson = Json.encodeToString(q) }
    val team = request.team ?: model.currentTeamID?.takeIf { it in facts?.teams.orEmpty() } ?: facts?.teams?.keys?.firstOrNull()
    val query = request.copy(team = team?.let { book?.team(it)?.takeIf { key -> key in facts?.teams.orEmpty() } ?: it })
    val response = if (facts != null && book != null) seasonValue(facts, book, query) {
        facts.overview(book, query)
    } else null
    val view = response?.getOrNull()
    var page by rememberSaveable { mutableStateOf("") }
    var player by rememberSaveable { mutableStateOf<String?>(null) }
    val back = { page = ""; player = null }
    ProductTabHeader("统计", leading = {
        IconButton({ page = "settings" }, Modifier.testTag("season-settings")) {
            Icon(Icons.Default.Settings, "统计设置", tint = MaterialTheme.colorScheme.primary)
        }
    }, trailing = {
        if (view != null && view.ids.isNotEmpty() && view.query.team != null) {
            key(view) {
                ReportShareButton("导出统计报告", "season-pdf", iconOnly = true) { SeasonReport.write(it, view) }
            }
        }
    })

    if (page == "settings") {
        ProductPage("统计设置", onBack = back) {
            CardBlock {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("跨赛季统计", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Switch(true, { switch(false); back() }, Modifier.testTag("season-disable"))
                }
                SeasonHint("关闭后恢复原来的年度统计，已保存的比赛和赛会都会保留。")
            }
            if (facts != null && book != null) {
                SeasonLinks(facts, book, query.team, saving, save)
            }
        }
    }
    if (issue) AlertDialog(onDismissRequest = { issue = false }, title = { Text("未能保存，请重试") },
        confirmButton = { TextButton({ issue = false }) { Text("知道了") } })
    if (source?.isFailure == true || saved?.isFailure == true || response?.isFailure == true) {
        CardBlock {
            val message = when (response?.exceptionOrNull()?.message) {
                "SOURCE_CONFLICT" -> "同一比赛的两个版本内容不一致。请先核对原始记录。"
                "IDENTITY_CONFLICT", "PLAYER_CONFLICT" -> "身份关联与出场记录冲突，请在统计设置中解除关联。"
                else -> "当前范围不可用，请核对比赛记录与球队权限。"
            }
            Text(message)
            TextButton({ select(SeasonQuery()); resume++; back() }) { Text("重置并刷新") }
            TextButton({ switch(false) }) { Text("使用年度统计") }
        }
    } else if (view == null || facts == null || book == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (query.team == null) {
        CardBlock { Text("目前没有可查看的球队"); SeasonHint("保存正式比赛后，就能在这里查看球队和球员表现。") }
    } else {
        SeasonOverview(view, facts, { page = it }, ::select) { player = it; page = "player" }
        when (page) {
            "teams" -> SeasonTeams(facts, book, view, back) {
                if (it != query.team) select(query.copy(team = it, selected = null))
                back()
            }
            "filter" -> SeasonFilters(facts, book, view, back) { select(it); back() }
            "cups" -> SeasonCups(facts, book, view, saving, save, back) { select(it); back() }
            "player" -> player?.let { id ->
                val detail = seasonValue(facts, view, id) { facts.detail(view, book, id) }
                detail?.getOrNull()?.let { full ->
                    SeasonPlayer(full, facts, book, full.players.single { it.seasonText("id") == id }, back)
                }
                if (detail?.isFailure == true) AlertDialog(onDismissRequest = back, title = { Text("球员资料已变化") },
                    confirmButton = { TextButton(back) { Text("返回统计") } })
            }
            "analysis" -> {
                val report = seasonValue(facts, view) { facts.analysis(view, book) }
                if (report?.isSuccess == true) AnalysisScreen(report.getOrThrow(), model.sharing, back)
                else if (report?.isFailure == true) AlertDialog(onDismissRequest = back,
                    title = { Text("暂时无法分析") },
                    text = { Text(report.exceptionOrNull()?.message ?: "请缩小统计范围后重试") },
                    confirmButton = { TextButton(back) { Text("知道了") } })
            }
        }
    }
}
