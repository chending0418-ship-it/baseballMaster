package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.baseballmaster.core.*
import kotlinx.serialization.json.*
import android.content.Context
import java.io.File
import java.nio.file.Files

private fun JsonObject.metrics(category: String): List<Pair<String, String>> {
    val line = seasonLine(category)
    return when (category) {
        "batting" -> listOf("打率 AVG" to display("average"), "上垒率 OBP" to display("onBasePercentage"),
            "长打率 SLG" to display("slugging"), "攻击指数 OPS" to display("ops"),
            "打席 PA" to line.display("plateAppearances"), "打数 AB" to line.display("atBats"),
            "安打 H" to line.display("hits"), "得分 R" to line.display("runs"),
            "本垒打 HR" to line.display("homeRuns"), "打点 RBI" to line.display("runsBattedIn"),
            "保送 BB" to line.display("walks"), "三振 SO" to line.display("strikeouts"))
        "pitching" -> listOf("局数 IP" to display("innings"), "用球 P" to line.display("pitches"),
            "好球 S" to line.display("strikes"), "打者 BF" to line.display("battersFaced"),
            "被安打 H" to line.display("hits"), "失分 R" to line.display("runs"),
            "自责分 ER" to line.display("earnedRuns"), "三振 SO" to line.display("strikeouts"),
            "保送 BB" to line.display("walks"))
        else -> listOf("守备率 FPCT" to display("fieldingPercentage"), "刺杀 PO" to line.display("putouts"),
            "助杀 A" to line.display("assists"), "失误 E" to line.display("errors"),
            "双杀 DP" to line.display("doublePlays"), "阻杀 CCS" to line.display("catcherCaughtStealing"),
            "捕逸 PB" to line.display("passedBalls"))
    }
}

@Composable
internal fun SeasonMetrics(row: JsonObject, category: String) {
    if (row.seasonLine(category).isEmpty()) {
        SeasonHint("没有记录这项数据")
        return
    }
    row.metrics(category).chunked(3).forEachIndexed { i, metrics ->
        if (i > 0) HorizontalDivider()
        Row(Modifier.fillMaxWidth()) {
            for ((label, value) in metrics) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (i == 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface)
                SeasonHint(label)
            }
            repeat(3 - metrics.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun SeasonPlayer(view: SeasonResult, facts: SeasonFacts, book: SeasonBook, player: JsonObject, back: () -> Unit) {
    val id = player.display("id")
    var category by rememberSaveable(id) { mutableStateOf(seasonCategories.keys.firstOrNull { player.seasonLine(it).isNotEmpty() } ?: "batting") }
    var contacts by rememberSaveable(id) { mutableStateOf(false) }
    val title = "#${player.display("number")}   ${player.display("name")}"
    if (contacts) {
        ProductPage("击球图", onBack = { contacts = false }) {
            SeasonHeading(title, view.title)
            val games = seasonValue(view, player) { facts.selectedGames(view, book, player) }
            games?.getOrNull()?.let { CardBlock { PlayerContactSummary(id, it) } }
            if (games?.isFailure == true) SeasonHint("比赛资料已变化，请返回重新筛选。")
        }
        return
    }
    ProductPage("球员详情", onBack = back, backTag = "season-player-close", headerTrailing = {
        ReportShareButton("球员统计报告", "season-player-pdf", iconOnly = true) { SeasonReport.write(it, view, player) }
    }) {
        CardBlock {
            SeasonRow(player.display("name"), "${view.label} · ${view.title} · ${player.display("games")} 场",
                "season-player-detail", player.display("number")) {
                TextButton({ contacts = true }, Modifier.testTag("season-contacts")) { Text("击球图") }
            }
        }
        StatisticsSegmented("season-player", seasonCategories, category) { category = it }
        CardBlock {
            SeasonHeading("${seasonCategories[category]}数据", "已记录 ${player.seasonLine("coverage").display(category)} 场")
            SeasonMetrics(player, category)
        }
        SeasonHeading("逐场表现", "客队在前")
        CardBlock {
            val lines = player.seasonRows("lines").associateBy { it.seasonText("source") }
            view.counted.filter { it.seasonText("source") in lines }.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                val line = lines.getValue(row.seasonText("source"))
                val detail = line.seasonLine(category)
                val desc = when (category) {
                    "batting" -> "${detail.display("atBats")} 打数  ·  ${detail.display("hits")} 安打"
                    "pitching" -> "${line.display("innings")} 局  ·  ${detail.display("pitches")} 球"
                    else -> "${detail.display("putouts")} 刺杀  ·  ${detail.display("assists")} 助杀"
                }
                SeasonRow(view.pairing(row), row.gameCaption(), "season-line-${row.display("source")}") { SeasonHint(desc) }
            }
        }
    }
}

/** One immutable KMP result drives both the screen and every section of its PDF. */
internal object SeasonReport {
    fun write(context: Context, view: SeasonResult, player: JsonObject? = null): File {
        val root = Files.createDirectories(File(context.cacheDir, "reports").toPath())
        val file = Files.createTempDirectory(root, "pdf-").resolve("BaseballMaster-统计报告.pdf").toFile()
        val ids = player?.seasonIds("ids") ?: view.ids
        val matches = view.counted.filter { it.seasonText("source") in ids }
        check(matches.size == ids.size)
        val title = if (player == null) view.label else "${view.label}  ·  #${player.display("number")}  ${player.display("name")}"
        ReportExport.Writer("统计报告", title, portrait = true, subtitle = "${view.title} · ${matches.size} 场").use { w ->
            if (view.missing > 0 || view.pending > 0) w.line("部分记录不完整或待复核。未记录的项目显示为 —。", bold = true)
            if (player == null) w.metrics(listOf("战绩" to view.record(), "得分" to view.raw.display("runs"), "失分" to view.raw.display("allowed")))
            w.table("逐场记录", listOf("日期", "对阵（客队在前）"),
                matches.map { listOf(it.gameCaption(), view.pairing(it)) }, listOf(2f, 3f))
            val data = player ?: view.totals
            for ((category, label) in seasonCategories) {
                if (data.seasonLine(category).isEmpty()) continue
                val available = data.seasonLine("coverage").display(category)
                w.line("$label · 已记录 $available 场", bold = true)
                data.metrics(category).chunked(4).forEach { w.metrics(it) }
                val rows = if (player == null) view.players else player.seasonRows("lines")
                val columns = when (category) {
                    "batting" -> listOf(0, 4, 5, 6, 7, 9)
                    "pitching" -> listOf(0, 1, 4, 5, 6, 7)
                    else -> listOf(0, 1, 2, 3, 4)
                }
                val headers = listOf(if (player == null) "球员" else "比赛") + columns.map { data.metrics(category)[it].first }
                val values = rows.filter { it.seasonLine(category).isNotEmpty() }.map { row ->
                    val name = if (player == null) "#${row.display("number")} ${row.display("name")}" else
                        view.pairing(matches.single { it.seasonText("source") == row.seasonText("source") })
                    val numbers = row.metrics(category)
                    listOf(name) + columns.map { numbers[it].second }
                }
                w.table("$label 明细", headers, values, listOf(2.4f) + columns.map { 1f })
            }
            w.save(file)
        }
        return file
    }
}
