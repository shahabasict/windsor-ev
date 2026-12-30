package dev.windsorcharge.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.windsorcharge.BuildConfig
import dev.windsorcharge.WindsorApp
import dev.windsorcharge.core.AlertSettings
import dev.windsorcharge.core.CarCare
import dev.windsorcharge.core.CarReading
import dev.windsorcharge.core.CareState
import dev.windsorcharge.core.CareTip
import dev.windsorcharge.core.ChargeSession
import dev.windsorcharge.core.Stats
import dev.windsorcharge.core.StatsCalculator
import dev.windsorcharge.data.MetaKeys
import dev.windsorcharge.data.SyncStatus
import dev.windsorcharge.data.put
import dev.windsorcharge.data.toCore
import dev.windsorcharge.export.CsvExport
import dev.windsorcharge.settings.AppSettings
import dev.windsorcharge.settings.Credentials
import dev.windsorcharge.sync.SyncMessages
import dev.windsorcharge.sync.SyncOutcome
import dev.windsorcharge.sync.Trigger
import dev.windsorcharge.widget.WidgetUpdater
import dev.windsorcharge.work.PollScheduler
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val settings: AppSettings = AppSettings(),
    val hasCredentials: Boolean = false,
    val latest: CarReading? = null,
    val sessions: List<ChargeSession> = emptyList(),
    val sync: SyncStatus = SyncStatus(),
    val stats: Stats? = null,
    val capacityKwh: Double = 38.0,
    /** The battery-care tip worth showing now, if any. */
    val careTip: CareTip? = null,
    /** How far the current charge goes at your own mileage, and the km/kWh used for it. */
    val estimatedRangeKm: Double? = null,
    val rangeKmPerKwh: Double? = null,
) {
    val openSession: ChargeSession? get() = sessions.firstOrNull { it.open }
    val lastClosed: ChargeSession? get() = sessions.firstOrNull { !it.open }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as WindsorApp).graph
    private val dao = graph.db.dao()
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val busyState = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = busyState.asStateFlow()
    private val messageState = MutableStateFlow<String?>(null)
    /** A one-line result to show in a snackbar. */
    val message: StateFlow<String?> = messageState.asStateFlow()

    val version: String = BuildConfig.VERSION_NAME

    val state: StateFlow<UiState> = graph.settings.flow.flatMapLatest { settings ->
        combine(
            dao.latestReadingFlow(settings.source),
            dao.sessionsFlow(settings.source),
            dao.metaFlow(),
            graph.secure.hasCredentials,
        ) { reading, sessions, meta, hasCreds ->
            val latest = reading?.toCore()
            val list = sessions.map { it.toCore() }
            val sync = SyncStatus.from(meta)
            // Stats use the reading's own clock, so demo data (on a scripted clock) works too.
            val now = maxOf(System.currentTimeMillis(), latest?.polledAt ?: 0)
            val stats = StatsCalculator.compute(list, latest, now, zone)
            val capacity = dev.windsorcharge.core.ChargeLedger.effectiveCapacity(
                settings.capacityOverrideKwh,
                sync.carCapacityKwh ?: sync.learnedCapacityKwh.takeIf { !settings.demoMode },
            )
            val rows = meta.associate { it.key to it.value }
            val care = CareState.decode(CareState.KEYS.associateWith { rows[MetaKeys.care(settings.source, it)] })
            val mileage = stats.recentKmPerKwh ?: stats.overallKmPerKwh ?: stats.sinceLastCharge?.kmPerKwh
            UiState(
                settings = settings,
                hasCredentials = hasCreds,
                latest = latest,
                sessions = list,
                sync = sync,
                stats = stats,
                capacityKwh = capacity,
                careTip = CarCare.currentTip(care, latest, if (settings.demoMode) latest?.polledAt ?: now else now),
                estimatedRangeKm = CarCare.estimatedRangeKm(latest?.soc, capacity, mileage),
                rangeKmPerKwh = mileage,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    fun session(id: Long): Flow<ChargeSession?> = dao.sessionFlow(id).map { it?.toCore() }

    fun consumeMessage() {
        messageState.value = null
    }

    private fun launchBusy(block: suspend () -> Unit) {
        if (busyState.value) return
        busyState.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busyState.value = false
            }
        }
    }

    /** One read now. Real mode: at most once per 2 minutes (the engine enforces it). */
    fun refreshNow() = launchBusy {
        val outcome = withContext(Dispatchers.IO) { graph.engine.sync(Trigger.MANUAL) }
        messageState.value = SyncMessages.describe(outcome)
        withContext(Dispatchers.IO) {
            // A read that reached MG (or failed there) resets the background schedule, so no
            // second read follows minutes later. A skipped one leaves the schedule alone.
            if (outcome is SyncOutcome.Skipped) PollScheduler.ensureRunning(getApplication())
            else PollScheduler.scheduleFromPolicy(getApplication())
        }
    }

    fun saveCredentials(phone: String, password: String, vin: String) = launchBusy {
        val digits = phone.filter { it.isDigit() }
        if (digits.length < 10 || password.isEmpty()) {
            messageState.value = "Enter the 10-digit phone number and the password"
            return@launchBusy
        }
        withContext(Dispatchers.IO) {
            val old = graph.secure.credentials()
            val new = Credentials(digits.takeLast(10), password, vin.trim().ifEmpty { null })
            graph.secure.saveCredentials(new)
            graph.mgSource.reset()
            // Changed credentials may fix a rejected login; the same ones keep waiting out the block.
            if (old != new) graph.engine.clearLoginBlock()
            PollScheduler.restart(getApplication())
        }
        messageState.value = "Saved. The first read happens within a few minutes, or tap Test connection."
    }

    /** One real read, now: counts as a poll. */
    fun testConnection() = refreshNow()

    fun signOut() = launchBusy {
        withContext(Dispatchers.IO) {
            graph.secure.clearAll()
            graph.mgSource.reset()
            PollScheduler.restart(getApplication())
            WidgetUpdater.update(getApplication())
        }
        messageState.value = "Signed out on this phone. Readings and charges are kept."
    }

    fun setCapacity(text: String) {
        val v = text.replace(',', '.').trim().toDoubleOrNull()
        if (text.isNotBlank() && (v == null || v !in 10.0..150.0)) {
            messageState.value = "Capacity must be between 10 and 150 kWh"
            return
        }
        graph.settings.update { it.copy(capacityOverrideKwh = v) }
        messageState.value = if (v == null) "Using the car's capacity (or 38 kWh)" else "Battery capacity set to $v kWh for new charges"
    }

    fun setAlerts(change: (AlertSettings) -> AlertSettings) = graph.settings.update { it.copy(alerts = change(it.alerts)) }

    /** "07:30" (or "7:30") sets the usual departure; empty turns the "won't finish by morning" alert off. */
    fun setDeparture(text: String) {
        val t = text.trim()
        if (t.isEmpty()) {
            graph.settings.update { it.copy(alerts = it.alerts.copy(departureMinute = null)) }
            messageState.value = "Departure time cleared"
            return
        }
        val m = Regex("""^(\d{1,2})[:.](\d{2})$""").find(t)
        val h = m?.groupValues?.get(1)?.toIntOrNull()
        val min = m?.groupValues?.get(2)?.toIntOrNull()
        if (h == null || min == null || h !in 0..23 || min !in 0..59) {
            messageState.value = "Use a 24-hour time like 07:30"
            return
        }
        graph.settings.update { it.copy(alerts = it.alerts.copy(departureMinute = h * 60 + min)) }
        messageState.value = "Usual departure set to %02d:%02d".format(h, min)
    }

    fun setPaused(paused: Boolean) {
        graph.settings.update { it.copy(paused = paused) }
        viewModelScope.launch(Dispatchers.IO) { PollScheduler.restart(getApplication()) }
    }

    fun setDemoMode(on: Boolean) {
        graph.settings.update { it.copy(demoMode = on) }
        viewModelScope.launch(Dispatchers.IO) {
            PollScheduler.restart(getApplication())
            WidgetUpdater.update(getApplication())
        }
    }

    /** Plays one whole loop of the demo script at once. Demo mode only; no network. */
    fun runWholeDemo() = launchBusy {
        if (!graph.settings.current.demoMode) return@launchBusy
        withContext(Dispatchers.IO) {
            repeat(dev.windsorcharge.core.DemoScenario(0).stepsPerLoop) { graph.engine.sync(Trigger.MANUAL) }
        }
        messageState.value = "Played one loop of the demo"
    }

    fun deleteDemoData() = launchBusy {
        withContext(Dispatchers.IO) {
            dao.deleteReadings("fake")
            dao.deleteSessions("fake")
            CareState.KEYS.forEach { dao.put(MetaKeys.care("fake", it), null) }
            WidgetUpdater.update(getApplication())
            graph.fakeSource.reset()
        }
        messageState.value = "Demo data deleted"
    }

    fun exportCsv(uri: Uri) = launchBusy {
        val source = graph.settings.current.source
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val sessions = dao.allSessions(source).map { it.toCore() }
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(CsvExport.sessions(sessions, zone).toByteArray())
                } ?: error("Could not open the file")
                sessions.size
            }
        }
        messageState.value = ok.fold({ "Exported $it charges" }, { "Export failed: ${it.message}" })
    }
}
