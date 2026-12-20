package cc.baseballmaster.scorekeeper

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import cc.baseballmaster.core.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray

private class InspectedSource(
    val summary: String,
    val gameCount: Int,
    val personalCount: Int,
    val book: SeasonBook?,
    val rosters: List<Team>?,
    val bytes: ByteArray?,
) {
    val contents = listOfNotNull(
        if (gameCount > 0) "$gameCount 场比赛" else null,
        if (personalCount > 0) "$personalCount 条个人记录" else null,
        book?.let { "${it.cups.size} 个赛会、${it.teamLinks.size + it.playerLinks.size} 条身份关联" },
    ).joinToString("、")
}

@Composable
internal fun BackupInspection(model: ScorekeeperViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var inspected by remember { mutableStateOf<InspectedSource?>(null) }
    var confirmRosters by remember { mutableStateOf(false) }
    var confirmSource by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val hasLocalData = model.games.isNotEmpty() || model.rosters.isNotEmpty()
    fun clear() { inspected = null; confirmSource = false; confirmRosters = false }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                inspected = withContext(Dispatchers.IO) {
                    val bytes = (context.contentResolver.openInputStream(uri) ?: error("无法打开备份")).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= 100_000_000)
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    val info = AppleBackupEnvelope.inspect(bytes)
                    val personalCount = info.snapshot.getValue("playerGameRecords").jsonArray.size
                    val rosters = runCatching { AppleRosterBackup.decode(info) }.getOrNull()
                    val whole = !hasLocalData && runCatching { AppleSourceBackup.prepare(bytes) }.isSuccess
                    InspectedSource(
                        "格式 ${info.version} · 本队 ${info.teamCount} 支 · 对手 ${info.opponentCount} 支",
                        info.gameCount, personalCount, info.seasonBook, rosters, bytes.takeIf { whole },
                    )
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = "无法核验这份备份，请选择完整的 .bmbackup 文件（不超过 100 MB）。本机资料未修改。" }
            finally { busy = false }
        }
    }
    TextButton(onClick = { launcher.launch(arrayOf("application/json", "application/octet-stream", "*/*")) },
        enabled = !busy && !model.busy && !model.loading, modifier = Modifier.testTag("inspect-ios-backup")) {
        Text(if (busy) "正在核验备份…" else "选择 iOS 备份文件")
    }
    AppleBackupLibrary(model)
    inspected?.let { item ->
        val canImport = item.bytes != null && !hasLocalData
        when {
            confirmRosters -> AlertDialog(
                onDismissRequest = { if (!model.busy) clear() },
                title = { Text("仅导入球队名单？") },
                text = { Text("将添加 ${item.rosters?.size ?: 0} 支球队或对手。比赛、个人记录、赛会、身份关联和共享授权不会导入。编号冲突时保留本机资料。") },
                confirmButton = {
                    TextButton(onClick = {
                        item.rosters?.let { teams ->
                            model.importRosters(teams) {
                                clear()
                                notice = "已导入名单，比赛和个人记录未导入。"
                            }
                        }
                    }, enabled = !model.busy, modifier = Modifier.testTag("confirm-import-rosters")) { Text("确认导入名单") }
                },
                dismissButton = { TextButton(onClick = ::clear, enabled = !model.busy) { Text("取消") } },
            )
            confirmSource && canImport -> AlertDialog(
                onDismissRequest = { if (!model.busy) clear() },
                title = { Text("导入整份 iOS 备份？") },
                text = { Text("将导入${item.contents}及球队名单，保留导入时的来源和更正历史。共享授权不会导入。") },
                confirmButton = {
                    TextButton(onClick = {
                        item.bytes?.let { bytes ->
                            model.importAppleBackup(bytes) { receipt ->
                                clear()
                                notice = if (receipt.alreadyPresent) "这份来源已导入，现有进度已保留。"
                                    else "已导入${item.contents}。可在「已导入的 iOS 来源备份」中查看个人记录或另存备份。"
                            }
                        }
                    }, enabled = !model.busy, modifier = Modifier.testTag("confirm-import-ios-games")) { Text("确认导入") }
                },
                dismissButton = { TextButton(onClick = ::clear, enabled = !model.busy) { Text("取消") } },
            )
            else -> AlertDialog(
                onDismissRequest = ::clear,
                title = { Text("备份核验") },
                text = {
                    Text(buildString {
                        append(item.summary)
                        if (item.contents.isNotEmpty()) append("\n${item.contents}\n\n")
                        when {
                            item.contents.isEmpty() -> append("\n这份备份只有球队名单。")
                            hasLocalData -> append("本机已有资料。请返回上方「合并导入」，逐项核对新增、重复和可接续的记录。")
                            canImport -> append("可整份导入。只选部分记录时，请用上方「合并导入」。")
                            else -> append("这份备份暂不能整批导入。请用上方「合并导入」逐项核对。")
                        }
                        if (item.gameCount > 0) append("\n\n支持接续的比赛可记录同球后续动作、换投和换人，并保留原始逐球和更正历史。")
                        if (item.rosters == null) append("\n名单暂不能单独导入。")
                    }, modifier = Modifier.verticalScroll(rememberScrollState()))
                },
                confirmButton = {
                    Column {
                        if (canImport) TextButton(onClick = { confirmSource = true }, modifier = Modifier.testTag("backup-import-ios-games")) {
                            Text(when { item.gameCount > 0 -> "导入比赛及来源"; item.personalCount > 0 -> "导入个人记录及来源"; else -> "导入赛会与身份关联" })
                        }
                        if (!item.rosters.isNullOrEmpty()) TextButton(onClick = { confirmRosters = true },
                            modifier = Modifier.testTag("backup-import-rosters")) { Text("仅导入名单") }
                    }
                },
                dismissButton = { TextButton(onClick = ::clear) { Text(if (hasLocalData) "返回" else "取消") } },
            )
        }
    }
    notice?.let { text ->
        AlertDialog(onDismissRequest = { notice = null }, title = { Text("iOS 备份") }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("完成") } })
    }
}
