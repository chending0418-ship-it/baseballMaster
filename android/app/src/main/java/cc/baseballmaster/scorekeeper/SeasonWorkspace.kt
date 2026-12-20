package cc.baseballmaster.scorekeeper

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import cc.baseballmaster.core.*
import kotlinx.coroutines.*

internal class SeasonWorkspace(
    val facts: SeasonFacts,
    val book: SeasonBook,
    val groups: List<AuthorizedCups>,
    val saving: Boolean,
    val save: SaveBook,
)

/** Reload the authorized snapshot on changes to games, rosters, shared access or foreground state.
 * Neither the user's current team nor the original Room games are modified by this screen.
 */
@Composable
internal fun rememberSeasonWorkspace(
    sharing: AndroidTeamSharing, games: List<Game>, rosters: List<Team>, shared: SharedStatisticsResult, refresh: Int,
): Result<SeasonWorkspace>? {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { SeasonStore(app) }
    val changes by sharing.scheduleChanges.collectAsState()
    var resume by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(sharing) {
        resume++
        onPauseOrDispose { }
    }
    val source = seasonValue(games, rosters, changes, resume, shared, refresh) {
        val writers = withContext(Dispatchers.IO) { sharing.local.db.dao().writerGameIDs().toSet() }
        val state = sharing.state()
        val groups = shared.groups.filter { it.validFor(state) }
        SeasonFacts.read(rosters, games, state, writers, groups) to groups
    }
    val loaded = seasonValue(store, resume, refresh) { withContext(Dispatchers.IO) { store.load() } }
    var changed by remember(resume) { mutableStateOf<SeasonBook?>(null) }
    var saving by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    issue?.let { message ->
        AlertDialog(onDismissRequest = { issue = null }, title = { Text("赛会未保存") },
            text = { Text(message) },
            confirmButton = { TextButton({ issue = null; resume++ }) { Text("重新读取") } })
    }
    if (source == null || loaded == null) return null
    if (loaded.isFailure) return Result.failure(requireNotNull(loaded.exceptionOrNull()))
    val book = changed ?: loaded.getOrThrow()
    return source.map { (facts, groups) ->
        SeasonWorkspace(facts, book, groups, saving) { next, finish ->
            if (!saving) {
                saving = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.save(next, book) }
                        changed = next
                        finish()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        issue = if (error is IllegalStateException) error.message
                        else "无法保存本机赛会，请核对存储空间后重试。"
                    } finally {
                        saving = false
                    }
                }
            }
        }
    }
}
