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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.windsorcharge.core.Format

@Composable
fun SettingsScreen(vm: MainViewModel, state: UiState, busy: Boolean) {
    var phone by rememberSaveable { mutableStateOf("") }
    // Not rememberSaveable: saved instance state can be written to disk.
    var password by remember { mutableStateOf("") }
    var vin by rememberSaveable { mutableStateOf("") }
    var capacity by rememberSaveable { mutableStateOf(state.settings.capacityOverrideKwh?.toString() ?: "") }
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
            }
        }

        SectionCard("Battery") {
            Text(
                "Used to turn battery % into kWh. Leave empty to use what the car reports" +
                    (state.sync.carCapacityKwh?.let { " (${Format.oneDecimal(it)} kWh)" } ?: "") + ", or 38 kWh. " +
                    "The Pro trims have 52.9 kWh. Now using ${Format.oneDecimal(state.capacityKwh)} kWh.",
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
        }

        SectionCard("Sync") {
            Toggle("Pause sync", s.paused) { vm.setPaused(it) }
            Text(
                "Paused: no reads and no logins. Use it while you need the MG app on the same account.",
                style = MaterialTheme.typography.bodySmall,
            )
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
