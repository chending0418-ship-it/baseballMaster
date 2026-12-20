package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
internal fun DeviceMergeDialog(
    preview: DeviceMergePreview,
    busy: Boolean,
    dismiss: () -> Unit,
    resolve: (Map<String, String>) -> Unit,
    confirm: (Set<String>, Set<String>) -> Unit,
) {
    // A changed identity may alter both the match and its history. Confirm it again after resolving.
    var selected by remember(preview) { mutableStateOf(preview.additions) }
    var pending by remember(preview) { mutableStateOf<MergeRow?>(null) }
    val relations = remember(preview, selected) { preview.relations(selected) }
    val personal = preview.rows.count { it.personal }
    Dialog(onDismissRequest = { if (!busy) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("合并导入", style = MaterialTheme.typography.titleLarge)
                LazyColumn(Modifier.weight(1f).testTag("device-merge-rows"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text("${preview.formatLabel} · ${preview.teamCount} 队 · ${preview.playerCount} 人")
                        Text("共 ${preview.rows.size - personal} 场 · 进行中 ${preview.unfinished} 场")
                        if (personal > 0) Text("另有 $personal 条个人记录，可单独选择")
                        if (preview.seasons.isNotEmpty()) Text("赛季 " + preview.seasons.joinToString("、"))
                        Text(MergeStatus.entries.mapNotNull { status ->
                            val count = preview.rows.count { it.status == status }
                            if (count > 0) "${status.label} $count" else null
                        }.joinToString(" · "), color = MaterialTheme.colorScheme.primary)
                    }
                    item {
                        Text("默认只选新增资料。接续或同日双赛需逐场确认。重复和有冲突的场次保留本机版本。" +
                            (relations?.let { "\n${it.summary}。" } ?: ""), style = MaterialTheme.typography.bodySmall)
                        Text("写入前会保存本机副本。不会切换比赛或导入共享、直播和上传授权。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (preview.identities.isNotEmpty()) item {
                        Text("核对球队和球员", style = MaterialTheme.typography.titleSmall)
                        Text("请确认是否为同一份资料。每次选择后会重新预览，请最后再勾选场次。", style = MaterialTheme.typography.bodySmall)
                    }
                    items(preview.identities) { identity ->
                        Text(identity.label, style = MaterialTheme.typography.bodyMedium)
                        identity.candidates.forEach { (target, label) ->
                            val chosen = preview.choices[identity.id] == target
                            TextButton(enabled = !busy && !chosen, modifier = Modifier.testTag("device-merge-identity-${identity.id}-$target"),
                                onClick = { resolve(preview.choices + (identity.id to target)) }) {
                                Text(if (chosen) "已选 · $label" else label)
                            }
                        }
                    }
                    items(preview.rows, key = { "game-${it.id}" }) { row ->
                        val checked = row.id in selected
                        val canSelect = row.status.selectable
                        HorizontalDivider()
                        Row(
                            Modifier.fillMaxWidth().testTag("device-merge-row-${row.id}").toggleable(
                                value = checked, role = Role.Checkbox, enabled = !busy && canSelect,
                                onValueChange = {
                                    if (!it) selected -= row.id
                                    else if (row.status.needsConfirmation) pending = row
                                    else selected += row.id
                                },
                            ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(row.title, style = MaterialTheme.typography.titleSmall)
                                Text(row.detail, style = MaterialTheme.typography.bodySmall)
                                Text("${row.status.label} · ${row.reason}", style = MaterialTheme.typography.bodySmall,
                                    color = if (canSelect) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (canSelect) Checkbox(checked, onCheckedChange = null)
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = dismiss, enabled = !busy) { Text("取消") }
                    Button(onClick = { confirm(selected, selected intersect preview.confirmations) },
                        enabled = !busy && (selected.isNotEmpty() || relations?.changed == true), modifier = Modifier.testTag("device-merge-confirm")) {
                        Text(preview.selectionLabel(selected, relations))
                    }
                }
            }
        }
    }
    pending?.let { row ->
        val continuation = row.status == MergeStatus.CONTINUATION
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(if (continuation) "接续本机这场比赛？" else "确认是同日另一场比赛？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.title)
                    Text(row.detail)
                    Text(row.reason)
                    Text(if (continuation) "导入后本机这场比赛将更新到传入进度，包含传入的更正。"
                        else "导入后两场比赛都会保留，并分别计入统计。")
                }
            },
            confirmButton = {
                TextButton(onClick = { selected += row.id; pending = null }, modifier = Modifier.testTag("device-merge-approve")) {
                    Text(if (continuation) "确认接续" else "确认另加一场")
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
        )
    }
}
