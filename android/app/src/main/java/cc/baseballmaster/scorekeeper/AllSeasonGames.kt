package cc.baseballmaster.scorekeeper

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import cc.baseballmaster.core.*

/** The home list and statistics use the same authorized sources. Selecting
 * games must never switch the scoring team or change any match in Room. */
@Composable
internal fun AllSeasonGames(model: ScorekeeperViewModel, close: () -> Unit) {
    val context = LocalContext.current
    var retry by remember { mutableIntStateOf(0) }
    val access = rememberSeasonWorkspace(model.sharing, model.games, model.rosters,
        remember { SharedStatisticsResult() }, retry)
    val workspace = access?.getOrNull()
    val all = workspace?.let {
        seasonValue(it.facts, it.book) { it.facts.overview(it.book, SeasonQuery()) }
    }
    val catalog = all?.getOrNull()
    val state = rememberSaveableStateHolder()
    var batch by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val selected = batch
    when {
        workspace == null || catalog == null -> ProductPage("全部比赛", onBack = close) {
            if (access?.isFailure == true || all?.isFailure == true) {
                Text("暂时无法读取比赛，原记录已保留。")
                TextButton({ retry++ }) { Text("重新读取") }
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        selected == null -> state.SaveableStateProvider("games") {
            SeasonFilters(workspace.facts, workspace.book, catalog, close, allGames = true) { query ->
                batch = ArrayList(query.selected.orEmpty())
            }
        }
        else -> state.SaveableStateProvider("destination") {
            SeasonCupDestination(workspace.facts, workspace.book, selected.toSet(), workspace.saving, workspace.save,
                back = { state.removeState("destination"); batch = null }) { cup ->
                Toast.makeText(context, "已保存「${cup.name}」，可在统计中查看", Toast.LENGTH_SHORT).show()
                close()
            }
        }
    }
}
