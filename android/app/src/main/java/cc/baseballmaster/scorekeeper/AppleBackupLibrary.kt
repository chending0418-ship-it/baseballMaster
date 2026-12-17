package cc.baseballmaster.scorekeeper

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import cc.baseballmaster.core.AppleBackupEnvelope
import cc.baseballmaster.core.AppleRosterBackup
import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

@Composable
internal fun AppleBackupLibrary(model: ScorekeeperViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showing by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var original by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf<List<AppleBackupSummary>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = selected ?: return@rememberLauncherForActivityResult
        val useOriginal = original
        selected = null
        if (uri != null) scope.launch {
            busy = true
            try {
                val bytes = model.appleBackupBytes(id, useOriginal)
                withContext(Dispatchers.IO) {
                    (context.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入文件")).use { it.write(bytes) }
                }
                message = if (useOriginal) "已保存这次导入时的资料。" else "已保存这份来源的最新进度，原有逐球和更正历史仍保留。"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "保存失败，本机资料未修改。目标文件可能不完整，请重新保存。" }
            finally { busy = false }
        }
    }
    LaunchedEffect(showing) {
        if (showing) {
            busy = true
            sources = emptyList()
            try { sources = model.appleBackupSummaries() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "无法读取来源备份，请稍后重试。" }
            finally { busy = false }
        }
    }
    TextButton(onClick = { showing = true }, modifier = Modifier.testTag("open-ios-sources")) { Text("已导入的 iOS 来源备份") }
    if (showing) FormPage("iOS 来源备份", busy || selected != null, true, "", "", { showing = false }, {}) {
        Text("可分别保存导入时的资料和续记后的进度。部分导入只保留所选记录及关联资料，请另存完整原文件。")
        Text("来源资料随本机备份保存，不包含共享授权。", style = MaterialTheme.typography.bodySmall)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (sources.isEmpty()) Text("尚未导入 iOS 比赛或个人记录")
        sources.forEach { source ->
            CardBlock {
                val enabled = !busy && selected == null
                val kind = if (source.gameCount == 0) "个人记录" else "${source.gameCount} 场比赛"
                Text("${source.name} · $kind", style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { viewing = source.id }, enabled = enabled,
                    modifier = Modifier.testTag("ios-source-records-${source.id}")) { Text("查看个人记录") }
                TextButton(onClick = {
                    selected = source.id
                    original = true
                    save.launch("BaseballMaster-导入时.bmbackup")
                }, enabled = enabled) { Text("保存导入时备份") }
                if (source.gameCount > 0) TextButton(onClick = {
                    selected = source.id
                    original = false
                    save.launch("BaseballMaster-含续记.bmbackup")
                }, enabled = enabled) { Text("保存含续记备份") }
            }
        }
    }
    viewing?.let { id -> ApplePersonalRecords(model, id) { viewing = null } }
    message?.let { text -> AlertDialog(onDismissRequest = { message = null }, title = { Text("iOS 来源备份") }, text = { Text(text) }, confirmButton = { TextButton(onClick = { message = null }) { Text("完成") } }) }
}

private data class PersonalRecord(val id: String, val player: String, val game: String, val batting: String)

private fun personalRecords(bytes: ByteArray): List<PersonalRecord> {
    val inspection = AppleBackupEnvelope.inspect(bytes)
    val snapshot = inspection.snapshot
    val records = snapshot.getValue("playerGameRecords").jsonArray
    if (records.isEmpty()) return emptyList()
    val players = AppleRosterBackup.decode(inspection).flatMap { team ->
        team.players.map { player ->
            val label = "${team.name} · #${player.jerseyNumbers.joinToString("/")} ${player.name}"
            player.id.lowercase() to if (player.archived) "$label（已归档）" else label
        }
    }.toMap()
    val seasons = snapshot.getValue("seasons").jsonArray.associate {
        it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("name").jsonPrimitive.content
    }
    val zone = ZoneId.systemDefault()
    return records.map {
        val row = it.jsonObject
        fun field(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        // Foundation Date stores seconds since 2001-01-01 UTC. These records have no time-zone field.
        val date = field("date").toDoubleOrNull()?.takeIf { seconds -> seconds.isFinite() }?.let { seconds ->
            runCatching { Instant.ofEpochSecond(floor(seconds + 978307200.0).toLong()).atZone(zone).toLocalDate() }.getOrNull()
        }
        val opponent = field("opponent").ifEmpty { "对手未记录" }
        val result = field("result").takeIf { value -> value.isNotEmpty() }
        val line = row.getValue("batting").jsonObject
        fun count(key: String) = line.getValue(key).jsonPrimitive.int
        PersonalRecord(
            id = field("id"),
            player = players.getValue(field("playerID").lowercase()),
            game = listOfNotNull(seasons.getValue(field("seasonID")), date?.toString() ?: "日期未记录", opponent, result).joinToString(" · "),
            batting = "打席 ${count("plateAppearances")} · 打数 ${count("atBats")} · 安打 ${count("hits")} · 打点 ${count("runsBattedIn")}\n" +
                "二垒打 ${count("doubles")} · 三垒打 ${count("triples")} · 本垒打 ${count("homeRuns")}\n" +
                "得分 ${count("runs")} · 保送 ${count("walks")} · 触身球 ${count("hitByPitch")} · 三振 ${count("strikeouts")}\n" +
                "牺牲打 ${count("sacrifices")} · 盗垒 ${count("stolenBases")} · 盗垒失败 ${count("caughtStealing")}",
        )
    }
}

@Composable
private fun ApplePersonalRecords(model: ScorekeeperViewModel, sourceID: String, dismiss: () -> Unit) {
    var records by remember(sourceID) { mutableStateOf<List<PersonalRecord>?>(null) }
    var failed by remember(sourceID) { mutableStateOf(false) }
    LaunchedEffect(sourceID) {
        try {
            records = withContext(Dispatchers.IO) {
                personalRecords(model.appleBackupBytes(sourceID, original = false))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = true }
    }
    ProductPage("个人记录", onBack = dismiss, scrollableContent = false) {
        val rows = records
        when {
            failed -> Text("无法读取这份来源的个人记录，请核对备份。")
            rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            rows.isEmpty() -> Text("这份来源没有单独保存的个人记录。比赛统计请在对应场次查看。")
            else -> {
                Text("共 ${rows.size} 条 · 日期按本机时区显示", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.testTag("ios-personal-records"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(rows, key = { it.id }) { row ->
                        CardBlock {
                            Text(row.player, style = MaterialTheme.typography.titleSmall)
                            Text(row.game, style = MaterialTheme.typography.bodyMedium)
                            Text(row.batting, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
