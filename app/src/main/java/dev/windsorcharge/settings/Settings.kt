package dev.windsorcharge.settings

import android.content.Context
import android.content.SharedPreferences
import dev.windsorcharge.core.AlertSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User choices. Not secret: credentials live in [SecureStore]. */
data class AppSettings(
    /** Battery capacity the user set, kWh; null = use what the car reports, else 38. */
    val capacityOverrideKwh: Double? = null,
    val alerts: AlertSettings = AlertSettings(),
    val paused: Boolean = false,
    val demoMode: Boolean = false,
) {
    /** The dataset the app reads and writes: the real car or the demo. */
    val source: String get() = if (demoMode) "fake" else "mg"
}

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val flow: StateFlow<AppSettings> = state.asStateFlow()
    val current: AppSettings get() = state.value

    private fun read() = AppSettings(
        capacityOverrideKwh = prefs.getString("capacityOverrideKwh", null)?.toDoubleOrNull(),
        alerts = AlertSettings(
            chargingStarted = prefs.getBoolean("alertStarted", true),
            chargingStopped = prefs.getBoolean("alertStopped", true),
            low12v = prefs.getBoolean("alertLow12v", true),
            loginProblem = prefs.getBoolean("alertLogin", true),
            lowBattery = prefs.getBoolean("alertLowBattery", true),
            batteryCare = prefs.getBoolean("alertBatteryCare", true),
            auxTrend = prefs.getBoolean("alertAuxTrend", true),
            chargeByMorning = prefs.getBoolean("alertByMorning", true),
            departureMinute = prefs.getInt("departureMinute", -1).takeIf { it in 0 until 24 * 60 },
        ),
        paused = prefs.getBoolean("paused", false),
        demoMode = prefs.getBoolean("demoMode", false),
    )

    fun update(change: (AppSettings) -> AppSettings) {
        val s = change(state.value)
        prefs.edit()
            .putString("capacityOverrideKwh", s.capacityOverrideKwh?.toString())
            .putBoolean("alertStarted", s.alerts.chargingStarted)
            .putBoolean("alertStopped", s.alerts.chargingStopped)
            .putBoolean("alertLow12v", s.alerts.low12v)
            .putBoolean("alertLogin", s.alerts.loginProblem)
            .putBoolean("alertLowBattery", s.alerts.lowBattery)
            .putBoolean("alertBatteryCare", s.alerts.batteryCare)
            .putBoolean("alertAuxTrend", s.alerts.auxTrend)
            .putBoolean("alertByMorning", s.alerts.chargeByMorning)
            .putInt("departureMinute", s.alerts.departureMinute ?: -1)
            .putBoolean("paused", s.paused)
            .putBoolean("demoMode", s.demoMode)
            .apply()
        state.value = s
    }
}
