package io.github.erikfrish.herdline.ui.chat.tsp

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.tsp.TspNode
import io.github.erikfrish.herdline.core.tsp.plainText
import io.github.erikfrish.herdline.core.tsp.spanStyle
import io.github.erikfrish.herdline.core.tsp.toneOf
import io.github.erikfrish.herdline.ui.chat.ActivityHeader
import io.github.erikfrish.herdline.ui.chat.ChatCard
import io.github.erikfrish.herdline.ui.chat.subagentDuration
import kotlinx.coroutines.delay

/** The host may include console actions in the desktop tray. This surface is strictly informational. */
@Composable
internal fun JobTiles(jobs: List<TspNode>, c: TspColors) {
    var open by rememberSaveable { mutableStateOf(true) }
    val label = pluralStringResource(R.plurals.chat_jobs, jobs.size, jobs.size)
    ActivityHeader(label, open, c.chat, "chat:jobs") { open = !open }
    if (!open) return
    for (job in jobs) {
        val failed = job.str("tone") == "error" || job.str("status") == "failed"
        ChatCard(c.chat, Modifier.fillMaxWidth().padding(bottom = 6.dp), if (failed) c.chat.err else c.outline) {
            for (child in job.shown) JobPart(child, c)
        }
    }
}

@Composable
private fun JobPart(n: TspNode, c: TspColors, modifier: Modifier = Modifier) {
    when (n.kind) {
        "text", "badge" -> {
            val figure = n.role == "omp.job.tile.figure"
            val title = n.role == "omp.job.tile.title" || n.role == "omp.tray.name"
            val style = when {
                figure -> TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                title -> TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium)
                else -> TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
            }
            TspText(n.words(), c, modifier, style, c.tone(toneOf(n.str("tone"))) ?: c.text, maxLines = if (title) 2 else 4)
        }
        "elapsed" -> {
            val stopped = n.double("stopped")
            val age = (stopped ?: n.double("age") ?: return).toLong().coerceAtLeast(0)
            val start = remember(n.id, age) { SystemClock.elapsedRealtime() - age }
            val elapsed by produceState(age, start, stopped) {
                if (stopped != null) value = age else while (true) {
                    value = SystemClock.elapsedRealtime() - start
                    delay(1000)
                }
            }
            Text(subagentDuration(elapsed), modifier, style = monoStyle(12.sp), color = c.muted)
        }
        "meter", "progress" -> {
            val fraction = n.double("value")?.coerceIn(0.0, 1.0)?.toFloat() ?: return
            val ink = c.tone(toneOf(n.str("tone"))) ?: c.accent
            if (n.role == "omp.job.tile.ring") {
                TspText(n.text("label"), c, modifier, monoStyle(12.sp), ink)
            } else {
                Column(modifier) {
                    if (n.has("label")) TspText(n.text("label"), c)
                    TspBar(fraction, ink, c, Modifier.fillMaxWidth().height(5.dp).semantics { contentDescription = "${(fraction * 100).toInt()}%" })
                }
            }
        }
        "chart" -> TspChart(n, c, modifier)
        "row" -> Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (child in n.shown) {
                val width = when {
                    child.role == "omp.job.tile.key" -> Modifier.fillMaxWidth(0.32f)
                    (child.double("grow") ?: 0.0) > 0 -> Modifier.weight(1f)
                    else -> Modifier
                }
                JobPart(child, c, width)
            }
        }
        "col", "section" -> Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (child in n.shown) JobPart(child, c)
        }
    }
}

@Composable
internal fun TspChart(n: TspNode, c: TspColors, modifier: Modifier) {
    val series = n.arr("series") ?: return
    val values = remember(n) {
        (maxOf(0, series.length() - 512) until series.length()).mapNotNull { i ->
            series.optJSONObject(i)?.optDouble("value")?.takeIf { it.isFinite() }
        }
    }
    if (values.isEmpty()) return
    val low = n.double("min") ?: minOf(0.0, values.min())
    val high = n.double("max") ?: values.max()
    val span = high - low
    if (!span.isFinite() || span < 0) return
    val ink = c.tone(spanStyle(n.str("token")).tone) ?: c.accent
    val summary = plainText(n.text("summary")).ifBlank { values.last().toString() }
    Canvas(modifier.fillMaxWidth().height(48.dp).testTag("job:chart").semantics { contentDescription = summary }) {
        val step = size.width / values.size
        fun height(v: Double) = if (span == 0.0) 0f else size.height * ((v - low) / span).coerceIn(0.0, 1.0).toFloat()
        values.forEachIndexed { i, v ->
            val h = height(v)
            drawRect(ink, Offset(i * step, size.height - h), Size(step * 0.85f, h))
        }
        val marks = n.arr("marks")
        for (i in 0 until minOf(32, marks?.length() ?: 0)) {
            val mark = marks?.optJSONObject(i) ?: continue
            val v = mark.optDouble("value")
            if (v !in low..high) continue
            val y = size.height - height(v)
            drawLine(c.tone(toneOf(mark.optString("tone"))) ?: c.muted, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
    }
}
