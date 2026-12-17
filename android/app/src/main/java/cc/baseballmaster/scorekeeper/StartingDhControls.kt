package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*

@Composable
internal fun StartingDhControls(
    team: Team,
    home: Boolean,
    lineup: StartingDhLineup,
    editPitcher: () -> Unit,
    chooseRole: (pitcher: Boolean, id: String) -> Unit,
    moveDh: (Int) -> Unit,
) {
    val side = if (home) "home" else "away"
    val players = team.players.filterNot { it.archived }
    fun name(id: String) = players.first { it.id == id }.let { "#${it.number} ${it.name}" }
    val dhSlot = lineup.order.indexOf(lineup.dh) + 1
    var choosingPitcher by rememberSaveable(team.id) { mutableStateOf<Boolean?>(null) }

    ProductActionRow("先发投手 P · 不打击", "${name(lineup.pitcher)} · 换投手",
        tag = "starting-pitcher-$side") { choosingPitcher = true }
    ProductActionRow("指定打击 DH · 第 $dhSlot 棒", "${name(lineup.dh)} · 换 DH",
        tag = "starting-dh-$side") { choosingPitcher = false }
    CardBlock {
        ProductMenuPicker("DH 棒次", dhSlot.toString(),
            (1..9).associate { it.toString() to "第 $it 棒" }, "starting-dh-slot-$side") { moveDh(it.toInt()) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ chooseRole(true, lineup.dh) }, Modifier.testTag("swap-pitcher-dh-$side")) { Text("投手和 DH 互换") }
            TextButton(editPitcher) { Text("更正投手资料", fontSize = 12.sp) }
        }
    }

    choosingPitcher?.let { pitcher ->
        val current = if (pitcher) lineup.pitcher else lineup.dh
        AlertDialog(
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { choosingPitcher = null },
            title = { Text(if (pitcher) "换投手" else "换 DH") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(players, key = Player::id) { player ->
                        val position = lineup.positions.entries.firstOrNull { it.value == player.id }?.key
                        val role = when {
                            player.id == lineup.dh -> "DH"
                            position != null -> ScoringOptions.positions[position - 1]
                            else -> "替补"
                        }
                        TextButton({
                            choosingPitcher = null
                            chooseRole(pitcher, player.id)
                        }, Modifier.fillMaxWidth().testTag("starter-option-${player.id}"), enabled = player.id != current) {
                            Text("#${player.number} ${player.name}", Modifier.weight(1f), textAlign = TextAlign.Start)
                            Text(role, fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ choosingPitcher = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun StartingRolePreview(
    team: Team,
    before: StartingDhLineup,
    after: StartingDhLineup,
    dismiss: () -> Unit,
    confirm: () -> Unit,
) {
    fun label(id: String): String {
        val player = team.players.first { it.id == id }
        val slot = after.order.indexOf(id) + 1
        return "#${player.number} ${player.name} · " + if (slot == 0) "不打击" else "第 $slot 棒"
    }
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = dismiss,
        title = { Text("确认调整先发？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((position, id) in after.positions.toSortedMap()) {
                    if (id != before.positions[position]) Text("${ScoringOptions.positions[position - 1]}　${label(id)}")
                }
                if (after.dh != before.dh) Text("DH　${label(after.dh)}")
                Text("其他先发和棒次保持不变。", fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(confirm, Modifier.testTag("confirm-starter-swap")) { Text("确认调整") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
    )
}
