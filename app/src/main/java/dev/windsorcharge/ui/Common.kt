package dev.windsorcharge.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val Teal = Color(0xFF0B5D4B)

@Composable
fun WindsorTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF7FD8BE), secondary = Color(0xFFFFD54F))
        else -> lightColorScheme(primary = Teal, secondary = Color(0xFF8D6E00))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

object Fmt {
    private val dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    private val month = DateTimeFormatter.ofPattern("MMMM yyyy")
    private val day = DateTimeFormatter.ofPattern("EEE d MMM")

    private fun zoned(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    fun dateTime(ms: Long?): String = ms?.let { dateTime.format(zoned(it)) } ?: "–"
    fun time(ms: Long?): String = ms?.let { time.format(zoned(it)) } ?: "–"
    fun month(ms: Long): String = month.format(zoned(ms))
    fun day(ms: Long): String = day.format(zoned(ms))

    /** "just now", "12 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long?, now: Long = System.currentTimeMillis()): String {
        ms ?: return "never"
        val min = (now - ms) / 60_000
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            min < 48 * 60 -> "${min / 60} h ago"
            else -> "${min / (24 * 60)} days ago"
        }
    }
}

@Composable
fun SectionCard(title: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun Banner(text: String, error: Boolean = true) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text,
            modifier = Modifier.padding(12.dp),
            color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun LabelValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Simple vertical bars with labels under some of them. */
@Composable
fun BarChart(values: List<Double>, labels: List<String>, height: Dp = 140.dp, highlight: Int? = null) {
    val bar = MaterialTheme.colorScheme.primary
    val dim = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val max = (values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    Column {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val slot = size.width / values.size.coerceAtLeast(1)
            val w = slot * 0.7f
            values.forEachIndexed { i, v ->
                val h = (v / max * size.height).toFloat()
                drawRoundRect(
                    color = if (highlight == null || highlight == i) bar else dim,
                    topLeft = Offset(i * slot + (slot - w) / 2, size.height - h),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(3f, 3f),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            labels.forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/** A line through the points, oldest left. */
@Composable
fun LineChart(values: List<Double>, height: Dp = 160.dp) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    if (values.size < 2) {
        Text("Not enough charge cycles yet", style = MaterialTheme.typography.bodySmall)
        return
    }
    val min = values.min()
    val max = values.max()
    // At least 1 unit of axis, so near-identical values don't look like a steep trend.
    val span = maxOf(max - min, 1.0)
    val base = (min + max) / 2 - span / 2
    Column {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val step = size.width / (values.size - 1)
            fun y(v: Double) = (size.height - (v - base) / span * size.height * 0.9 - size.height * 0.05).toFloat()
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height))
            for (i in 1 until values.size) {
                drawLine(line, Offset((i - 1) * step, y(values[i - 1])), Offset(i * step, y(values[i])), strokeWidth = 5f)
            }
            values.forEachIndexed { i, v -> drawCircle(line, 6f, Offset(i * step, y(v)), style = Stroke(4f)) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("min ${"%.1f".format(min)}", style = MaterialTheme.typography.labelSmall)
            Text("max ${"%.1f".format(max)}", style = MaterialTheme.typography.labelSmall)
        }
    }
}
