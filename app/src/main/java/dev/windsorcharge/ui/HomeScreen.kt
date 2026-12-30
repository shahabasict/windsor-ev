package dev.windsorcharge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.windsorcharge.core.Format

@Composable
fun HomeScreen(state: UiState, busy: Boolean, onRefresh: () -> Unit, onSetup: () -> Unit) {
    val r = state.latest
    val sync = state.sync
    val now = System.currentTimeMillis()
    val backgroundOk = rememberBackgroundUnrestricted()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // What needs the owner's attention first.
        when {
            state.settings.demoMode -> Banner("Demo mode: a scripted car, no contact with MG.", error = false)
            !state.hasCredentials -> {
                Banner("Add your MG side account in Settings to start logging charges.")
                Button(onClick = onSetup) { Text("Open Settings") }
            }
            state.settings.paused -> Banner("Sync is paused. Nothing is read from MG until you resume it in Settings.", error = false)
        }
        if (!state.settings.demoMode && state.hasCredentials && !state.settings.paused && !backgroundOk) {
            val context = LocalContext.current
            Banner("Battery optimisation may stop the background reads, so charges could be missed.", error = false)
            OutlinedButton(onClick = { BackgroundAccess.request(context) }) { Text("Allow background reads") }
        }
        if (!state.settings.demoMode) {
            val blocked = sync.loginBlockedUntil?.takeIf { it > now }
            sync.loginProblem?.let { Banner(it) }
            if (blocked != null && sync.loginProblem == null) Banner("MG login on hold until ${Fmt.time(blocked)}.")
            if (sync.loginProblem == null && sync.lastError != null) Banner(sync.lastError)
        }

        SectionCard(null) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Format.percent(r?.soc), style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Bold)
                Text(Format.km(r?.rangeKm) + " range", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp))
            }
            r?.soc?.let { LinearProgressIndicator(progress = { (it / 100.0).toFloat() }, modifier = Modifier.fillMaxWidth()) }
            state.estimatedRangeKm?.let { km ->
                Text(
                    "≈ ${Format.km(km)} at your mileage (${Format.oneDecimal(state.rangeKmPerKwh)} km/kWh)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    r?.isCharging == true -> AssistChip(onClick = {}, label = { Text("Charging") }, leadingIcon = { Icon(Icons.Filled.BatteryChargingFull, null) })
                    r?.isPluggedIn == true -> AssistChip(onClick = {}, label = { Text("Plugged in") }, leadingIcon = { Icon(Icons.Filled.Power, null) })
                    r?.isPluggedIn == false -> AssistChip(onClick = {}, label = { Text("Not plugged in") }, leadingIcon = { Icon(Icons.Filled.PowerOff, null) })
                    r != null -> AssistChip(onClick = {}, label = { Text("Charging status not sent") })
                }
            }
            if (r?.isCharging == true) {
                LabelValue("Charging power", Format.kw(r.powerKw))
                r.chargeRemainingMin?.let { LabelValue("Full in", Format.duration(it * 60_000L)) }
            }
        }

        state.careTip?.let { tip ->
            SectionCard(tip.title) {
                Text(tip.text, style = MaterialTheme.typography.bodyMedium)
            }
        }

        state.openSession?.let { s ->
            SectionCard("This charge") {
                LabelValue("Started", Fmt.dateTime(s.startAt))
                LabelValue("Battery", "${Format.percent(s.startSoc)} → ${Format.percent(s.endSoc)}")
                LabelValue("Added so far", Format.kwh(s.kwhAdded))
                LabelValue("Peak power", Format.kw(s.peakPowerKw))
            }
        }

        state.stats?.sinceLastCharge?.let { since ->
            SectionCard("Since last charge") {
                LabelValue("Driven", Format.km(since.km))
                LabelValue("Energy used", Format.kwh(since.kwh))
                LabelValue("Mileage", since.kmPerKwh?.let { "${Format.oneDecimal(it)} km/kWh" } ?: "–")
                LabelValue("Per 1% battery", since.kmPerPercent?.let { "${Format.oneDecimal(it)} km" } ?: "–")
            }
        }

        SectionCard("Car") {
            LabelValue("12 V battery", r?.auxVoltage?.let { "${Format.oneDecimal(it)} V" } ?: "–")
            LabelValue("Odometer", Format.km(r?.odometerKm))
            LabelValue("Last reading", "${Fmt.ago(r?.polledAt)} (${Fmt.time(r?.polledAt)})")
            if (!state.settings.demoMode) {
                LabelValue("Next read", sync.nextPollAt?.let { "${Fmt.time(it)}${sync.nextPollReason?.let { r -> " · $r" } ?: ""}" } ?: "–")
                sync.lastServer?.let { LabelValue("MG server", if (it == "new") "newer" else "older") }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onRefresh, enabled = !busy && (state.hasCredentials || state.settings.demoMode)) {
                Icon(Icons.Filled.Refresh, null)
                Text(if (state.settings.demoMode) "  Next demo step" else "  Refresh now")
            }
            if (busy) CircularProgressIndicator(Modifier.size(24.dp))
        }
        if (!state.settings.demoMode) {
            Text(
                "A sleeping car can take a minute to answer. Each read wakes the car, so the app reads gently on its own.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
