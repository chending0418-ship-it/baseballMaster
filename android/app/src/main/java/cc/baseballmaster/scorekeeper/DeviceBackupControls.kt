package cc.baseballmaster.scorekeeper

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Date
import java.text.DateFormat
import kotlinx.coroutines.CancellationException

private suspend fun ContentResolver.readBackup(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    (openInputStream(uri) ?: error("无法打开文件")).use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            require(output.size() + n <= 100_000_000) { "备份超过 100 MB" }
            output.write(buffer, 0, n)
        }
        output.toByteArray()
    }
}

@Composable
internal fun DeviceBackupControls(model: ScorekeeperViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    var merging by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Pair<Uri, DeviceMergePreview>?>(null) }
    var copies by remember { mutableStateOf<List<File>>(emptyList()) }
    var copyName by rememberSaveable { mutableStateOf<String?>(null) }
    var showCopies by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (!busy) copies = withContext(Dispatchers.IO) { MergeRecovery.files(context.noBackupFilesDir) }
    }
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val name = copyName
                val bytes = if (name == null) model.deviceBackupBytes() else withContext(Dispatchers.IO) {
                    val copy = MergeRecovery.files(context.noBackupFilesDir).single { it.name == name }
                    copy.readBytes().also {
                        check(it.mergeDigest() == copy.nameWithoutExtension.substringAfter('-')) { "副本校验失败" }
                        AndroidDeviceBackup.decode(it)
                    }
                }
                withContext(Dispatchers.IO) { (context.contentResolver.openOutputStream(uri) ?: error("无法写入文件")).use { it.write(bytes) } }
                message = if (name != null) "合并前副本已另存，可在空库使用「恢复本机」。" else "本机备份已保存，包含球队、比赛、本机赛会和身份关联、操作记录、纠错草稿及已导入 iOS 比赛的原始来源和续记；已保存的只读 .bmteam 档案原文；不包含共享资料和授权。"
            } catch (e: Exception) { message = "保存失败：${e.message ?: "请检查存储空间"}" } finally { busy = false }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val bytes = context.contentResolver.readBackup(uri)
                if (merging) preview = uri to model.previewDeviceMerge(bytes) else {
                    withContext(Dispatchers.IO) { AndroidDeviceBackup.decode(bytes) }
                    pending = bytes
                }
            } catch (e: CancellationException) { throw e }
            catch (e: MergeBlocked) { message = e.reason }
            catch (e: Exception) {
                message = if (merging) "无法预览，请选择完整的 .bmandroid 或 .bmbackup 备份并核对现有资料。原有资料未修改。"
                    else "备份无法恢复：${e.message ?: "文件格式不受支持"}。原有资料未修改。"
            } finally { busy = false }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { copyName = null; save.launch("BaseballMaster-Android.bmandroid") }, enabled = !busy, modifier = Modifier.testTag("device-backup-save")) { Text("备份本机") }
        TextButton(onClick = { merging = false; open.launch(arrayOf("application/octet-stream", "*/*")) }, enabled = !busy, modifier = Modifier.testTag("device-backup-restore")) { Text("恢复本机") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { merging = true; open.launch(arrayOf("application/octet-stream", "*/*")) },
            enabled = !busy, modifier = Modifier.testTag("device-backup-merge")) { Text("合并导入") }
        if (copies.isNotEmpty()) Box {
            TextButton(onClick = { showCopies = true }, enabled = !busy,
                modifier = Modifier.testTag("device-merge-recovery")) { Text("另存合并前副本") }
            DropdownMenu(showCopies, onDismissRequest = { showCopies = false }) {
                copies.forEach { copy ->
                    DropdownMenuItem(text = { Text(DateFormat.getDateTimeInstance().format(Date(copy.lastModified()))) },
                        onClick = {
                            showCopies = false
                            copyName = copy.name
                            save.launch("BaseballMaster-before-merge.bmandroid")
                        })
                }
            }
        }
    }
    Text(if (busy) "正在处理本机资料…" else "合并导入支持 .bmandroid 和 .bmbackup，可选择新增或接续比赛。恢复本机仅适用于空库。")
    preview?.let { (uri, plan) ->
        DeviceMergeDialog(plan, busy, dismiss = { preview = null }, resolve = { choices ->
            busy = true
            scope.launch {
                try {
                    val next = model.previewDeviceMerge(context.contentResolver.readBackup(uri), choices)
                    if (next.sourceDigest != plan.sourceDigest || next.localDigest != plan.localDigest)
                        throw MergeBlocked("文件或本机资料已变化，请重新预览。")
                    preview = uri to next
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    preview = null
                    message = (e as? MergeBlocked)?.reason ?: "无法核对资料，请重新选择备份并预览。"
                } finally { busy = false }
            }
        }) { selected, confirmed ->
            preview = null
            busy = true
            scope.launch {
                try {
                    // The document provider can replace a file in place while the dialog is open.
                    val bytes = context.contentResolver.readBackup(uri)
                    model.mergeDeviceBackup(bytes, plan, selected, confirmed)
                    message = "已${plan.selectionLabel(selected)}。可另存合并前副本。"
                } catch (e: CancellationException) { throw e }
                catch (e: MergeBlocked) { message = e.reason }
                catch (e: Exception) {
                    message = "导入未完成，原有资料已保留。请核对文件、本机资料和剩余空间，重新预览。"
                } finally { busy = false }
            }
        }
    }
    ArchiveExport()
    if (pending != null) AlertDialog(onDismissRequest = { pending = null }, title = { Text("恢复 Android 本机备份？") }, text = { Text("将恢复备份中的球队、比赛、本机赛会和身份关联、操作记录、纠错草稿、iOS 来源备份与只读球队档案原文。为保护原有资料，只有当前本机没有资料时才能恢复。") },
        confirmButton = { TextButton(onClick = {
            val bytes = pending ?: return@TextButton
            pending = null; busy = true
            scope.launch {
                try { model.restoreDeviceBackup(bytes); message = "本机资料已恢复。" }
                catch (e: Exception) { message = "恢复失败：${e.message ?: "备份不兼容"}。原有资料未修改。" }
                finally { busy = false }
            }
        }, enabled = !busy, modifier = Modifier.testTag("device-backup-confirm")) { Text("确认恢复") } },
        dismissButton = { TextButton(onClick = { pending = null }, enabled = !busy) { Text("取消") } })
    if (message != null) AlertDialog(onDismissRequest = { message = null }, title = { Text("本机备份") }, text = { Text(message.orEmpty()) }, confirmButton = { TextButton(onClick = { message = null }) { Text("完成") } })
}
