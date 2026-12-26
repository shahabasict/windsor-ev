package dev.windsorcharge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.windsorcharge.core.Format
import java.time.format.DateTimeFormatter

@Composable
fun StatsScreen(state: UiState) {
    val st = state.stats
    if (st == null || st.sessions == 0) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("No stats yet", style = MaterialTheme.typography.titleLarge)
            Text("Stats appear after the first logged charge.", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("km/kWh overall", Format.oneDecimal(st.overallKmPerKwh), Modifier.weight(1f))
            StatTile("km/kWh last 10", Format.oneDecimal(st.recentKmPerKwh), Modifier.weight(1f))
            StatTile("Wh/km", st.overallWhPerKm?.toInt()?.toString() ?: "–", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("avg charge time", st.avgChargeDurationMin?.let { Format.duration((it * 60_000).toLong()) } ?: "–", Modifier.weight(1f))
            StatTile("avg kWh/charge", Format.oneDecimal(st.avgKwhPerCharge), Modifier.weight(1f))
            StatTile("avg % added", st.avgPercentAdded?.let { Format.percent(it) } ?: "–", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("charges", "${st.sessions} (${st.fastSessions} fast)", Modifier.weight(1f))
            StatTile("charges/week", Format.oneDecimal(st.avgChargesPerWeek), Modifier.weight(1f))
            StatTile("usual plug-in", st.mostCommonPlugInHour?.let { "%02d:00".format(it) } ?: "–", Modifier.weight(1f))
        }

        SectionCard("Mileage per charge cycle (km/kWh)") {
            LineChart(st.cycles.mapNotNull { it.kmPerKwh })
        }
        SectionCard("Plug-in time of day") {
            BarChart(
                values = st.plugInHours.map { it.toDouble() },
                labels = listOf("0", "6", "12", "18", "23"),
                highlight = st.mostCommonPlugInHour,
            )
        }
        SectionCard("Charges per week (last 8 weeks)") {
            val fmt = DateTimeFormatter.ofPattern("d/M")
            BarChart(
                values = st.chargesPerWeek.map { it.charges.toDouble() },
                labels = listOf(st.chargesPerWeek.first().weekStart.format(fmt), st.chargesPerWeek.last().weekStart.format(fmt)),
            )
        }
        Text(
            "km/kWh comes from the car's own \"since last charge\" counters for each cycle, weighted by energy.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
