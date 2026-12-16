package cc.baseballmaster.scorekeeper

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ArchiveExport() {
    val context = LocalContext.current
    val archive = RecoveryArchive.file(context)
    if (!archive.isFile) return
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    stream.use { dst ->
                        val size = archive.inputStream().use { it.copyTo(dst, 65536) }
                        check(size == archive.length())
                    }
                }
                message = "副本已保存。请私下保管，无需发送。"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message = "保存未完成。本机副本仍在，请换一个位置重试。"
            } finally { busy = false }
        }
    }
    Text("此 ZIP 是本版本首次读取前的本机数据库副本，含球队和比赛资料，未加密。仅供修复，不能用「恢复本机」导入。", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { save.launch("BaseballMaster-Recovery-35.zip") },
        enabled = !busy, modifier = Modifier.testTag("recovery-export")) {
        Text(if (busy) "正在保存…" else "另存原始副本")
    }
    if (message.isNotEmpty()) Text(message)
}

@Composable
internal fun RecoveryBlocked(onRetry: () -> Unit) {
    val saved = RecoveryArchive.file(LocalContext.current).isFile
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("资料暂时无法打开", style = MaterialTheme.typography.headlineMedium)
            Text(if (saved) "已保留原始副本。请勿卸载或清除数据。可先另存副本，再联系支持。"
                else "未能安全读取或备份资料。请勿卸载或清除数据。请检查设备剩余空间后重试。")
            ArchiveExport()
            Button(onClick = onRetry) { Text("重新检查") }
        }
    }
}

@Composable
internal fun RecoveryNotice(teams: Int, games: Int) {
    if (teams + games == 0) return
    var details by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.errorContainer) {
        TextButton(onClick = { details = true },
            modifier = Modifier.fillMaxWidth().testTag("recovery-notice")) {
            Text("暂未载入 $teams 支球队、$games 场比赛 · 查看详情",
                color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text("部分资料需要检查") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("$teams 支球队、$games 场比赛暂时无法读取。没有删除这些记录。其他资料仍可使用，当前列表和统计可能不完整。请勿卸载、清除数据或重复导入。")
                ArchiveExport()
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text("知道了") } },
    )
}
