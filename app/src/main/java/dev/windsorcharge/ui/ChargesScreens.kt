package dev.windsorcharge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.windsorcharge.core.ChargeKind
import dev.windsorcharge.core.ChargeSession
import dev.windsorcharge.core.Format
import dev.windsorcharge.core.StatsCalculator

@Composable
fun ChargesScreen(state: UiState, onOpen: (Long) -> Unit) {
    if (state.sessions.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("No charges yet", style = MaterialTheme.typography.titleLarge)
            Text(
                "Charges are logged automatically while the app reads the car. Try demo mode in Settings to see how it looks.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    val grouped = remember(state.sessions) { state.sessions.groupBy { Fmt.month(it.startAt) } }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        grouped.forEach { (month, sessions) ->
            item(key = "h-$month") {
                Text(month, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            }
            items(sessions, key = { it.id }) { s -> ChargeRow(s) { onOpen(s.id) } }
        }
    }
}

@Composable
private fun KindChip(kind: ChargeKind) {
    AssistChip(onClick = {}, label = { Text(when (kind) { ChargeKind.FAST -> "FAST"; ChargeKind.SLOW -> "SLOW"; ChargeKind.UNKNOWN -> "?" }) })
}

@Composable
private fun ChargeRow(s: ChargeSession, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${Fmt.day(s.startAt)}, ${Fmt.time(s.startAt)}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    "${Format.percent(s.startSoc)} → ${Format.percent(s.endSoc)} · +${Format.kwh(s.kwhAdded)} · " +
                        (if (s.open) "charging now" else s.durationMs?.let { Format.duration(it) } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (s.open) AssistChip(onClick = {}, label = { Text("NOW") }) else KindChip(s.kind)
        }
    }
}

@Composable
fun ChargeDetailScreen(vm: MainViewModel, id: Long) {
    val flow = remember(id) { vm.session(id) }
    val s by flow.collectAsStateWithLifecycle(initialValue = null)
    val session = s ?: return
    val cycle = StatsCalculator.cycleMileage(session)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("${Fmt.day(session.startAt)} charge", style = MaterialTheme.typography.headlineSmall)
        if (session.gapFlag) Banner("The app missed readings for a while during this charge. kWh still comes from the battery %, so it's right; the power figures may be less precise.", error = false)
        if (session.inferred) Banner("MG sent no charging status, so this charge was worked out from the battery % rising while parked.", error = false)
        SectionCard("Charge") {
            LabelValue("Start", Fmt.dateTime(session.startAt))
            LabelValue("End", if (session.open) "still charging" else Fmt.dateTime(session.endAt))
            LabelValue("Duration", session.durationMs?.let { Format.duration(it) } ?: "–")
            LabelValue("Battery", "${Format.percent(session.startSoc)} → ${Format.percent(session.endSoc)}")
            LabelValue("Added", "${Format.percent(session.percentAdded)} · ${Format.kwh(session.kwhAdded)}")
            LabelValue("Average power", Format.kw(session.avgPowerKw))
            LabelValue("Peak power", Format.kw(session.peakPowerKw))
            LabelValue("Type", when (session.kind) { ChargeKind.FAST -> "Fast"; ChargeKind.SLOW -> "Slow"; ChargeKind.UNKNOWN -> "Unknown" })
            LabelValue("Power readings", "${session.powerSamples} (${session.fastSamples} at 10 kW or more)")
            LabelValue("Capacity used", "${Format.oneDecimal(session.capacityKwh)} kWh")
        }
        SectionCard("Driving before this charge") {
            LabelValue("Distance", Format.km(session.kmSincePrevCharge))
            LabelValue("Energy used", Format.kwh(session.kwhSincePrevCharge))
            LabelValue("Mileage", cycle?.kmPerKwh?.let { "${Format.oneDecimal(it)} km/kWh" } ?: "–")
            LabelValue("Consumption", cycle?.whPerKm?.let { "${it.toInt()} Wh/km" } ?: "–")
            LabelValue("Per 1% battery", cycle?.kmPerPercent?.let { "${Format.oneDecimal(it)} km" } ?: "–")
            LabelValue("Battery used", session.socUsedSincePrevCharge?.let { Format.percent(it) } ?: "–")
        }
        SectionCard("Odometer") {
            LabelValue("At start", Format.km(session.startOdometerKm))
            LabelValue("At end", Format.km(session.endOdometerKm))
        }
    }
}
