package dev.windsorcharge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.windsorcharge.core.Format
import dev.windsorcharge.sync.SyncMessages

@Composable
fun SettingsScreen(vm: MainViewModel, state: UiState, busy: Boolean) {
    var phone by rememberSaveable { mutableStateOf("") }
    // Not rememberSaveable: saved instance state can be written to disk.
    var password by remember { mutableStateOf("") }
    var vin by rememberSaveable { mutableStateOf("") }
    var capacity by rememberSaveable { mutableStateOf(state.settings.capacityOverrideKwh?.toString() ?: "") }
    var departure by rememberSaveable {
        mutableStateOf(state.settings.alerts.departureMinute?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "")
    }
    var confirmSave by rememberSaveable { mutableStateOf(false) }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.exportCsv(uri)
    }
    val s = state.settings

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard("MG account") {
            Text(
                "Use a side (secondary) account linked to the car that no MG app is signed into. MG allows one " +
                    "session per account: signing in here signs that account out everywhere else. Two-step (SMS) " +
                    "login must be off for it.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (state.hasCredentials) {
                Text("An account is saved on this phone (encrypted).", style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedTextField(phone, { phone = it }, label = { Text("Phone number (10 digits)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(vin, { vin = it }, label = { Text("VIN (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { confirmSave = true }, enabled = !busy && phone.isNotBlank() && password.isNotBlank()) { Text("Save") }
                OutlinedButton(onClick = vm::testConnection, enabled = !busy && state.hasCredentials && !s.demoMode) { Text("Test connection") }
                if (state.hasCredentials) TextButton(onClick = { confirmSignOut = true }, enabled = !busy) { Text("Sign out") }
            }
            if (!s.demoMode) {
                Text("Logins sent to MG from this phone: ${state.sync.loginsSent}", style = MaterialTheme.typography.bodySmall)
                state.latest?.let { r ->
                    Text(
                        "Last read ${Fmt.ago(r.polledAt)} from ${SyncMessages.serverName(r.server)}: " +
                            if (r.isCharging != null) "charging status received." else "no charging status.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        SectionCard("Battery") {
            Text(
                "Used to turn battery % into kWh. Leave empty to use what the car reports" +
                    (state.sync.carCapacityKwh?.let { " (${Format.oneDecimal(it)} kWh)" } ?: "") +
                    ", or what the app has measured from the car's own energy readings" +
                    (state.sync.learnedCapacityKwh?.let { " (${Format.oneDecimal(it)} kWh)" } ?: " (after a few reads at 20 % or more)") +
                    ", or 38 kWh. The Pro trims have 52.9 kWh. Now using ${Format.oneDecimal(state.capacityKwh)} kWh.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(capacity, { capacity = it }, label = { Text("Capacity, kWh") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                Button(onClick = { vm.setCapacity(capacity) }) { Text("Set") }
            }
        }

        SectionCard("Notifications") {
            Toggle("Charging started", s.alerts.chargingStarted) { v -> vm.setAlerts { it.copy(chargingStarted = v) } }
            Toggle("Charging stopped", s.alerts.chargingStopped) { v -> vm.setAlerts { it.copy(chargingStopped = v) } }
            Toggle("12 V battery low", s.alerts.low12v) { v -> vm.setAlerts { it.copy(low12v = v) } }
            Toggle("MG login problems", s.alerts.loginProblem) { v -> vm.setAlerts { it.copy(loginProblem = v) } }
            Toggle("Low battery while parked", s.alerts.lowBattery) { v -> vm.setAlerts { it.copy(lowBattery = v) } }
            Text("Below 15% and not plugged in.", style = MaterialTheme.typography.bodySmall)
            Toggle("Battery care tips", s.alerts.batteryCare) { v -> vm.setAlerts { it.copy(batteryCare = v) } }
            Text("A full charge once a week, and \"charge soon\" after a day under 20%. At most one a day.", style = MaterialTheme.typography.bodySmall)
            Toggle("12 V battery getting weaker", s.alerts.auxTrend) { v -> vm.setAlerts { it.copy(auxTrend = v) } }
            Toggle("Charge won't finish by departure", s.alerts.chargeByMorning) { v -> vm.setAlerts { it.copy(chargeByMorning = v) } }
            Text(
                "For overnight charges: warns when the car's countdown ends after your usual departure." +
                    (s.alerts.departureMinute?.let { " Now: %02d:%02d.".format(it / 60, it % 60) } ?: " Set a time to turn it on."),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(departure, { departure = it }, label = { Text("Usual departure (HH:MM)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                Button(onClick = { vm.setDeparture(departure) }) { Text("Set") }
            }
        }

        SectionCard("Sync") {
            Toggle("Pause sync", s.paused) { vm.setPaused(it) }
            Text(
                "Paused: no reads and no logins. Use it while you need the MG app on the same account.",
                style = MaterialTheme.typography.bodySmall,
            )
            val unrestricted = rememberBackgroundUnrestricted()
            val context = LocalContext.current
            LabelValue("Background reads", if (unrestricted) "allowed" else "may be stopped")
            if (!unrestricted) {
                Text(
                    "Android's battery optimisation can stop the background reads for hours, and charges get missed. " +
                        "Allow WindsorCharge to run in the background. On a Samsung, also check Settings → Battery → " +
                        "Background usage limits: WindsorCharge must not be in \"Sleeping\" or \"Deep sleeping\" apps.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = { BackgroundAccess.request(context) }) { Text("Allow background reads") }
            }
        }

        SectionCard("Demo") {
            Toggle("Demo mode", s.demoMode) { vm.setDemoMode(it) }
            Text(
                "Swaps in a scripted car (drives, an overnight slow charge, a fast charge, a 12 V dip) and never contacts MG. " +
                    "It steps every 20 seconds. Demo data is kept apart from real data.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::runWholeDemo, enabled = !busy && s.demoMode) { Text("Play a whole loop") }
                TextButton(onClick = vm::deleteDemoData, enabled = !busy) { Text("Delete demo data") }
            }
        }

        SectionCard("Export") {
            OutlinedButton(onClick = { export.launch("windsorcharge-charges.csv") }, enabled = !busy) {
                Text(if (s.demoMode) "Export demo charges as CSV" else "Export charges as CSV")
            }
        }

        Text("WindsorCharge ${vm.version} · unofficial, not affiliated with MG Motor India", style = MaterialTheme.typography.bodySmall)
    }

    if (confirmSave) {
        AlertDialog(
            onDismissRequest = { confirmSave = false },
            title = { Text("Save this MG account?") },
            text = { Text("The app will sign in with it within a few minutes. Any MG app signed in with the same account will be signed out.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSave = false
                    vm.saveCredentials(phone, password, vin)
                    password = ""
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { confirmSave = false }) { Text("Cancel") } },
        )
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("Removes the account and session from this phone and stops reading the car. Logged charges are kept.") },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; vm.signOut() }) { Text("Sign out") } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
