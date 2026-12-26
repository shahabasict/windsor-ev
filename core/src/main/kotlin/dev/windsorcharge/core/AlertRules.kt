package dev.windsorcharge.core

enum class AlertType { CHARGING_STARTED, CHARGING_STOPPED, LOW_12V, LOGIN_PROBLEM }

data class Alert(val type: AlertType, val title: String, val text: String)

/** Which alerts the user wants. */
data class AlertSettings(
    val chargingStarted: Boolean = true,
    val chargingStopped: Boolean = true,
    val low12v: Boolean = true,
    val loginProblem: Boolean = true,
) {
    fun allows(type: AlertType) = when (type) {
        AlertType.CHARGING_STARTED -> chargingStarted
        AlertType.CHARGING_STOPPED -> chargingStopped
        AlertType.LOW_12V -> low12v
        AlertType.LOGIN_PROBLEM -> loginProblem
    }
}

/** What has been said already, so nothing is said twice. Persisted by the app. */
data class AlertMemory(
    val lastLow12vAt: Long? = null,
    /** The login problem last shown; the same one is not shown again until it clears. */
    val loginProblemShown: String? = null,
)

object AlertRules {
    const val LOW_12V_ALERT_VOLTS = 12.0
    const val LOW_12V_REPEAT_MS = 24 * 3_600_000L

    data class Result(val alerts: List<Alert>, val memory: AlertMemory)

    /**
     * @param events what the ledger did with this reading (empty when there was no reading).
     * @param reading this poll's reading, or null when the poll failed.
     * @param loginProblem a login problem to report (null when logins are fine).
     */
    fun evaluate(
        events: List<ChargeLedger.Event>,
        reading: CarReading?,
        loginProblem: String?,
        memory: AlertMemory,
        settings: AlertSettings,
        now: Long,
    ): Result {
        val alerts = mutableListOf<Alert>()
        var mem = memory

        for (e in events) {
            when (e) {
                is ChargeLedger.Event.Opened -> alerts += Alert(
                    AlertType.CHARGING_STARTED,
                    "Charging started",
                    "Charging started at ${Format.percent(e.session.endSoc ?: e.session.startSoc)}" +
                        (e.session.peakPowerKw?.let { " (${Format.kw(it)})" } ?: ""),
                )
                is ChargeLedger.Event.Closed -> alerts += Alert(
                    AlertType.CHARGING_STOPPED,
                    "Charging stopped",
                    stoppedText(e.session),
                )
                // A resume is the same charge carrying on: no second "started".
                is ChargeLedger.Event.Resumed, is ChargeLedger.Event.Updated -> Unit
            }
        }

        val volts = reading?.auxVoltage
        if (volts != null && volts < LOW_12V_ALERT_VOLTS && reading.isCharging != true) {
            val last = mem.lastLow12vAt
            if (last == null || now - last >= LOW_12V_REPEAT_MS) {
                alerts += Alert(AlertType.LOW_12V, "12 V battery low", "The car's 12 V battery reads ${Format.oneDecimal(volts)} V. Polling slows down to protect it.")
                mem = mem.copy(lastLow12vAt = now)
            }
        }

        if (loginProblem == null) {
            if (reading != null) mem = mem.copy(loginProblemShown = null)
        } else if (loginProblem != mem.loginProblemShown) {
            alerts += Alert(AlertType.LOGIN_PROBLEM, "MG login problem", loginProblem)
            mem = mem.copy(loginProblemShown = loginProblem)
        }

        return Result(alerts.filter { settings.allows(it.type) }, mem)
    }

    fun stoppedText(s: ChargeSession): String {
        val soc = "${Format.percent(s.startSoc)} → ${Format.percent(s.endSoc)}"
        val kwh = " (+${Format.kwh(s.kwhAdded)})"
        val dur = s.durationMs?.let { " in ${Format.duration(it)}" } ?: ""
        return "Charged $soc$kwh$dur"
    }
}
