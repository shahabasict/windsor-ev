package dev.windsorcharge.core

enum class AlertType {
    CHARGING_STARTED, CHARGING_STOPPED, LOW_12V, LOGIN_PROBLEM,
    LOW_BATTERY, BATTERY_CARE, AUX_TREND, CHARGE_BY_MORNING,
}

data class Alert(val type: AlertType, val title: String, val text: String)

/** Which alerts the user wants. */
data class AlertSettings(
    val chargingStarted: Boolean = true,
    val chargingStopped: Boolean = true,
    val low12v: Boolean = true,
    val loginProblem: Boolean = true,
    val lowBattery: Boolean = true,
    val batteryCare: Boolean = true,
    val auxTrend: Boolean = true,
    val chargeByMorning: Boolean = true,
    /** Usual departure time, minutes after local midnight; null = "won't finish by morning" is off. */
    val departureMinute: Int? = null,
) {
    fun allows(type: AlertType) = when (type) {
        AlertType.CHARGING_STARTED -> chargingStarted
        AlertType.CHARGING_STOPPED -> chargingStopped
        AlertType.LOW_12V -> low12v
        AlertType.LOGIN_PROBLEM -> loginProblem
        AlertType.LOW_BATTERY -> lowBattery
        AlertType.BATTERY_CARE -> batteryCare
        AlertType.AUX_TREND -> auxTrend
        AlertType.CHARGE_BY_MORNING -> chargeByMorning && departureMinute != null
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
    /** A plugged-in charge that ends below this is reported as stopped early. */
    const val STOPPED_EARLY_BELOW = 95.0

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
                is ChargeLedger.Event.Closed -> alerts += stoppedAlert(e.session, reading)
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

    /**
     * "Charging finished", or "Charging stopped … while still plugged in" when the car stopped
     * short of full with the cable still in (a tripped charger, a power cut, a charge limit), an
     * idea from Volta. Only when this reading itself says plugged in and not charging.
     */
    fun stoppedAlert(s: ChargeSession, reading: CarReading?): Alert {
        val end = s.endSoc
        val early = reading?.isPluggedIn == true && reading.isCharging == false && end != null && end < STOPPED_EARLY_BELOW
        return if (early) {
            Alert(AlertType.CHARGING_STOPPED, "Charging stopped", "Stopped at ${Format.percent(end)} while still plugged in. ${stoppedText(s)}.")
        } else {
            Alert(AlertType.CHARGING_STOPPED, "Charging finished", stoppedText(s))
        }
    }

    fun stoppedText(s: ChargeSession): String {
        val soc = "${Format.percent(s.startSoc)} → ${Format.percent(s.endSoc)}"
        val kwh = " (+${Format.kwh(s.kwhAdded)})"
        val dur = s.durationMs?.let { " in ${Format.duration(it)}" } ?: ""
        return "Charged $soc$kwh$dur"
    }
}
