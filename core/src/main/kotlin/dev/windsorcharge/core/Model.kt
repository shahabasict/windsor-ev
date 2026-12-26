package dev.windsorcharge.core

/**
 * One successful poll of the car, normalized from whatever the MG servers sent.
 * Times are epoch milliseconds. Every car-reported value can be missing.
 */
data class CarReading(
    /** When the phone got this reading. */
    val polledAt: Long,
    /** The car's own status time, if sent. */
    val carTime: Long? = null,
    /** Battery state of charge, percent. */
    val soc: Double? = null,
    val rangeKm: Double? = null,
    val odometerKm: Double? = null,
    /** 12 V battery voltage. */
    val auxVoltage: Double? = null,
    /** Null when MG sent no charging status (common on secondary accounts on the older server). */
    val isPluggedIn: Boolean? = null,
    val isCharging: Boolean? = null,
    /** Charging power, kW (V × A / 1000), only meaningful while charging. */
    val powerKw: Double? = null,
    val chargeRemainingMin: Int? = null,
    val batteryEnergyKwh: Double? = null,
    /** Pack capacity as the car reports it, kWh (often not sent). */
    val capacityKwh: Double? = null,
    /** The car's own counters, reset at every charge. */
    val kmSinceLastCharge: Double? = null,
    val kwhSinceLastCharge: Double? = null,
    /** The car's charge start/end times (epoch ms). The end time is that of the previous charge while charging. */
    val chargeStartAt: Long? = null,
    val chargeEndAt: Long? = null,
    /** The dataset: "mg" for the real car, "fake" for demo mode. Sessions never mix datasets. */
    val source: String = "mg",
    /** Which MG server answered ("new", "old"), or "fake". For diagnostics only. */
    val server: String? = null,
)

enum class ChargeKind { FAST, SLOW, UNKNOWN }

/** One plug-in, from the first reading that showed the car charging to the first that didn't. */
data class ChargeSession(
    /** 0 until the app stores it. */
    val id: Long = 0,
    val startAt: Long,
    /** Null while the session is open. */
    val endAt: Long? = null,
    val startSoc: Double? = null,
    val endSoc: Double? = null,
    val capacityKwh: Double,
    val startOdometerKm: Double? = null,
    val endOdometerKm: Double? = null,
    /** From the change in SoC × capacity, never from adding up power readings. */
    val kwhAdded: Double = 0.0,
    val avgPowerKw: Double? = null,
    val peakPowerKw: Double? = null,
    /** Readings with a power value, and how many of those were at or above [ChargeLedger.FAST_CHARGE_KW]. */
    val powerSamples: Int = 0,
    val fastSamples: Int = 0,
    val kind: ChargeKind = ChargeKind.UNKNOWN,
    /** The car's "since last charge" counters, snapshotted when this session opened: the previous cycle's mileage. */
    val kmSincePrevCharge: Double? = null,
    val kwhSincePrevCharge: Double? = null,
    /** Battery percent used between the previous charge's end and this one's start. */
    val socUsedSincePrevCharge: Double? = null,
    /** True if readings were more than 45 minutes apart while the session was open. */
    val gapFlag: Boolean = false,
    /** True when the car sent no charging status and the session was inferred from SoC rising. */
    val inferred: Boolean = false,
    val lastReadingAt: Long,
    val open: Boolean = true,
    val source: String = "mg",
) {
    val durationMs: Long? get() = endAt?.let { it - startAt }
    val percentAdded: Double? get() = if (startSoc != null && endSoc != null) (endSoc - startSoc).coerceAtLeast(0.0) else null
}
