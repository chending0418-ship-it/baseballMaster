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
