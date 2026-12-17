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
    dismiss: () -> Unit,
    confirm: (Set<String>) -> Unit,
) {
    var selected by remember(preview) { mutableStateOf(preview.additions) }
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("合并导入", style = MaterialTheme.typography.titleLarge)
                LazyColumn(Modifier.weight(1f).testTag("device-merge-rows"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text("Android 本机备份 · ${preview.teamCount} 队 · ${preview.playerCount} 人")
                        Text("共 ${preview.rows.size} 场 · 进行中 ${preview.unfinished} 场")
                        if (preview.seasons.isNotEmpty()) Text("赛季 " + preview.seasons.joinToString("、"))
                        Text(MergeStatus.entries.mapNotNull { status ->
                            val count = preview.rows.count { it.status == status }
                            if (count > 0) "${status.label} $count" else null
                        }.joinToString(" · "), color = MaterialTheme.colorScheme.primary)
                    }
                    item {
                        Text("只导入勾选的新比赛及关联资料。重复、可续记和有冲突的场次均保留本机版本。共享权限、iOS 来源和只读档案不随本次导入。", style = MaterialTheme.typography.bodySmall)
                        Text("确认后先保存并校验本机副本。不会切换当前比赛。", style = MaterialTheme.typography.bodySmall)
                    }
                    items(preview.rows, key = { it.id }) { row ->
                        val checked = row.id in selected
                        val canAdd = row.status == MergeStatus.NEW
                        HorizontalDivider()
                        Row(
                            Modifier.fillMaxWidth().testTag("device-merge-row-${row.id}").toggleable(
                                value = checked, role = Role.Checkbox, enabled = canAdd,
                                onValueChange = { selected = if (it) selected + row.id else selected - row.id },
                            ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(row.title, style = MaterialTheme.typography.titleSmall)
                                Text(row.detail, style = MaterialTheme.typography.bodySmall)
                                Text("${row.status.label} · ${row.reason}", style = MaterialTheme.typography.bodySmall,
                                    color = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (canAdd) Checkbox(checked, onCheckedChange = null)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = dismiss) { Text("取消") }
                    Button(onClick = { confirm(selected) }, enabled = selected.isNotEmpty(),
                        modifier = Modifier.testTag("device-merge-confirm")) { Text("新增 ${selected.size} 场") }
                }
            }
        }
    }
}
