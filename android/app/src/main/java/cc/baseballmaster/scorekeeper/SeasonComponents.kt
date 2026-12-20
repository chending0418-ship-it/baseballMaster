package cc.baseballmaster.scorekeeper

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Grouping and links belong to this device. Neither Room nor a shared match is edited. */
internal class SeasonStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "statistics-c.json"))
    companion object { private val lock = Any() }
    fun load() = synchronized(lock) { read() }
    private fun read() = try { Json.decodeFromString<SeasonBook>(String(file.readFully())) }
        catch (error: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            SeasonBook()
        }
    fun save(book: SeasonBook, expected: SeasonBook? = null) = synchronized(lock) {
        if (expected != null) check(read() == expected) { "赛会资料已更新，请重新打开核对。" }
        val output = file.startWrite()
        try {
            output.write(Json.encodeToString(book).toByteArray())
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }
}

/** Clear the old result immediately on a change of access, match revision or query. */
@Composable
internal fun <T> seasonValue(vararg keys: Any?, read: suspend () -> T): Result<T>? {
    val state = remember(*keys) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(state) {
        state.value = try { Result.success(withContext(Dispatchers.Default) { read() }) }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { Result.failure(error) }
    }
    return state.value
}

internal val Team.seasonRole get() = when {
    source == "shared" -> "共享球队"
    source == "sharedOpponent" -> "共享比赛对手"
    isOpponent -> "对手"
    else -> "本队"
}
internal fun JsonObject.display(key: String) = seasonText(key)?.takeIf { it.isNotBlank() } ?: "—"
internal fun SeasonResult.record() = listOf("wins" to "胜", "losses" to "负", "ties" to "平")
    .mapNotNull { (key, unit) -> raw.seasonInt(key).takeIf { it > 0 }?.let { "$it $unit" } }
    .joinToString("  ").ifEmpty { "暂无战绩" }

internal fun SeasonResult.pairing(row: JsonObject): String {
    val score = if (row.seasonText("awayRuns") != null && row.seasonText("homeRuns") != null)
        "${row.display("awayRuns")} : ${row.display("homeRuns")}" else "vs"
    return "${name(row.seasonText("away"))}   $score   ${name(row.seasonText("home"))}"
}

internal fun JsonObject.gameCaption(): String = listOfNotNull(
    seasonText("date")?.replace('-', '.') ?: "日期待核对",
    when (seasonText("status")) { "scheduled" -> "待开赛"; "inProgress" -> "进行中"; else -> null },
    "观赛".takeIf { seasonText("observation") == "true" }
).joinToString("  ·  ")

@Composable
internal fun SeasonHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SeasonHeading(text: String, note: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (note != null) SeasonHint(note)
    }
}

@Composable
internal fun SeasonBadge(value: String) {
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = .10f)),
        contentAlignment = Alignment.Center) {
        Text(value, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SeasonRow(title: String, detail: String, tag: String, badge: String? = null, onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }) {
    Row(Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
        .testTag(tag).heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (badge != null) SeasonBadge(badge)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) SeasonHint(detail)
        }
        trailing()
    }
}
