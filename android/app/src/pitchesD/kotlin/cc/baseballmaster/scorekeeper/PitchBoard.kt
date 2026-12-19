package cc.baseballmaster.scorekeeper

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke

internal val pitchCardShape = RoundedCornerShape(12.dp)
internal val pitchButtonShape = RoundedCornerShape(10.dp)
internal val pitchMarkShape = RoundedCornerShape(8.dp)
private val boardLabel = Color(0xFFC7E4D7)
private val occupied = Color(0xFFFFD384)

@Composable
internal fun PitchCard(tag: String, block: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().testTag(tag), shape = pitchCardShape, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = block)
    }
}

@Composable
internal fun PitchNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun PitchHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
}

@Composable
internal fun PitchMark(label: String, emphasis: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(label, Modifier.background(if (emphasis) colors.primaryContainer else colors.onSurface.copy(alpha = .06f),
        pitchMarkShape).padding(horizontal = 9.dp, vertical = 5.dp), fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp, color = if (emphasis) colors.onPrimaryContainer else colors.onSurfaceVariant)
}

@Composable
private fun Diamond(occupiedBases: List<Boolean>, label: String) {
    Canvas(Modifier.size(width = 66.dp, height = 49.dp).semantics { contentDescription = label }) {
        val r = size.height * .39f
        val c = center
        val corners = listOf(Offset(c.x + r, c.y), Offset(c.x, c.y - r), Offset(c.x - r, c.y), Offset(c.x, c.y + r))
        fun diamond(c: Offset, radius: Float) = Path().apply {
            moveTo(c.x, c.y - radius)
            lineTo(c.x + radius, c.y)
            lineTo(c.x, c.y + radius)
            lineTo(c.x - radius, c.y)
            close()
        }
        drawPath(diamond(c, r), Color.White.copy(alpha = .45f), style = Stroke(1.5.dp.toPx()))
        for (i in 0..2) {
            val path = diamond(corners[i], 6.dp.toPx())
            drawPath(path, if (occupiedBases[i]) occupied else Color(0xFF184C40))
            drawPath(path, if (occupiedBases[i]) occupied else boardLabel, style = Stroke(1.6.dp.toPx()))
        }
        val home = corners.last()
        drawPath(Path().apply {
            val w = 4.dp.toPx()
            moveTo(home.x - w, home.y - w); lineTo(home.x + w, home.y - w)
            lineTo(home.x + w, home.y); lineTo(home.x, home.y + w); lineTo(home.x - w, home.y); close()
        }, boardLabel)
    }
}

@Composable
private fun CountLights(title: String, value: Int, max: Int, color: Color, tag: String) {
    Column(Modifier.testTag(tag), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$value $title", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(max) { n ->
                Box(Modifier.size(10.dp).background(if (n < value) color else Color.White.copy(alpha = .19f), CircleShape))
            }
        }
    }
}

@Composable
private fun TeamOnBoard(name: String, away: Boolean, atBat: Boolean, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val side = if (away) "客队" else "主队"
        Text(if (atBat) "$side · 进攻" else side, fontSize = 12.sp, color = if (atBat) occupied else boardLabel)
        Text(name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 2,
            textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun PitchBoard(away: String, home: String, awayRuns: Int, homeRuns: Int, inning: Int, top: Boolean,
    balls: Int, strikes: Int, outs: Int, bases: List<Boolean>, final: Boolean, pitches: Int) {
    val names = listOf("一", "二", "三").filterIndexed { index, _ -> bases[index] }
    val runners = when (names.size) {
        0 -> "垒上无人"
        3 -> "满垒"
        else -> names.joinToString("、") + "垒有人"
    }
    Column(Modifier.fillMaxWidth().clip(pitchCardShape)
        .background(Brush.linearGradient(listOf(Color(0xFF092A2A), Color(0xFF145740))))
        .padding(horizontal = 14.dp, vertical = 13.dp).testTag("desk-board"),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val status = if (final) "比赛结束" else "${inning} 局${if (top) "上" else "下"}"
            Text(status, Modifier.weight(1f).testTag("desk-inning"), color = Color.White,
                fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text("本段已记 $pitches 球", Modifier.testTag("desk-pitches"), color = boardLabel, fontSize = 13.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TeamOnBoard(away, true, top && !final, Modifier.weight(1f))
            Text("$awayRuns : $homeRuns", Modifier.testTag("desk-score").padding(horizontal = 8.dp),
                fontSize = 35.sp, color = Color.White, fontWeight = FontWeight.Bold)
            TeamOnBoard(home, false, !top && !final, Modifier.weight(1f))
        }
        if (!final) {
            HorizontalDivider(color = Color.White.copy(alpha = .2f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceAround) {
                    CountLights("坏球", balls, 3, Color(0xFF85E5A6), "desk-balls")
                    CountLights("好球", strikes, 2, occupied, "desk-strikes")
                    CountLights("出局", outs, 2, Color(0xFFFF9A88), "desk-outs")
                }
                Column(Modifier.widthIn(min = 92.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Diamond(bases, runners)
                    Text(runners, Modifier.testTag("desk-bases"), fontSize = 12.sp, color = if (names.isNotEmpty()) occupied else boardLabel)
                }
            }
        }
    }
}
