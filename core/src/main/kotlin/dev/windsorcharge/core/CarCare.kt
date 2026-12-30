package dev.windsorcharge.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** A battery-care suggestion, shown on Home and sent at most once a day. */
data class CareTip(val key: String, val title: String, val text: String)

/** One resting 12 V reading per day, for the trend. [day] is the local epoch day. */
data class DayVolts(val day: Long, val volts: Double)

/** What [CarCare] remembers between readings. The app stores it per dataset. */
data class CareState(
    /** The low-battery alert has fired and waits for the battery to recover before firing again. */
    val lowBatteryAlerted: Boolean = false,
    /** When the app started watching (so "no full charge in a week" doesn't fire on day one). */
    val watchingSince: Long? = null,
    /** Last reading at 99 % or more. */
    val lastFullAt: Long? = null,
    /** Since when the battery has been under 20 % and not plugged in. */
    val lowSince: Long? = null,
    /** Tip key → local epoch day it was last notified. */
    val toldDay: Map<String, Long> = emptyMap(),
    /** Oldest first, at most [CarCare.VOLT_DAYS]. */
    val restingVolts: List<DayVolts> = emptyList(),
    val auxTrendToldAt: Long? = null,
    /** Start time of the charge already checked against the departure time. */
    val byMorningChecked: Long? = null,
) {
    /** As app_meta key/value pairs. */
    fun encode(): Map<String, String?> = mapOf(
        "lowAlerted" to lowBatteryAlerted.toString(),
        "watchingSince" to watchingSince?.toString(),
        "lastFull" to lastFullAt?.toString(),
        "lowSince" to lowSince?.toString(),
        "told" to toldDay.entries.joinToString(",") { "${it.key}:${it.value}" },
        "volts" to restingVolts.joinToString(",") { "${it.day}:${it.volts}" },
        "auxTold" to auxTrendToldAt?.toString(),
        "byMorning" to byMorningChecked?.toString(),
    )

    companion object {
        val KEYS = CareState().encode().keys

        fun decode(m: Map<String, String?>): CareState = CareState(
            lowBatteryAlerted = m["lowAlerted"] == "true",
            watchingSince = m["watchingSince"]?.toLongOrNull(),
            lastFullAt = m["lastFull"]?.toLongOrNull(),
            lowSince = m["lowSince"]?.toLongOrNull(),
            toldDay = m["told"].orEmpty().split(',').mapNotNull { e ->
                val (k, d) = e.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
                d.toLongOrNull()?.let { k to it }
            }.toMap(),
            restingVolts = m["volts"].orEmpty().split(',').mapNotNull { e ->
                val (d, v) = e.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
                val day = d.toLongOrNull() ?: return@mapNotNull null
                v.toDoubleOrNull()?.let { DayVolts(day, it) }
            },
            auxTrendToldAt = m["auxTold"]?.toLongOrNull(),
            byMorningChecked = m["byMorning"]?.toLongOrNull(),
        )
    }
}

/**
 * Battery-care alerts and tips, ideas from Volta (Apache-2.0), re-implemented:
 *  - **Low battery:** under 15 % while parked and not plugged in. Once, until it recovers to 20 % or is plugged in.
 *  - **Tips** for the Windsor's LFP battery, at most one at a time, notified at most once a day each:
 *    "Charge soon" (under 20 % and unplugged for over a day) and "Time for a full charge" (no 100 % in a
 *    week: LFP's % reading drifts unless the car sees full now and then).
 *  - **12 V trend:** the resting 12 V voltage (one reading a day, while not charging) clearly lower this
 *    week than last week, and getting low. At most once a week.
 *  - **Charge won't finish by morning:** an overnight charge whose countdown ends after the user's usual
 *    departure time. Once per charge.
 *
 * Times come from the reading ([CarReading.polledAt]), so demo mode's scripted clock works too.
 */
object CarCare {
    const val LOW_BATTERY_BELOW = 15.0
    const val LOW_BATTERY_RESET_AT = 20.0
    const val CHARGE_SOON_BELOW = 20.0
    const val CHARGE_SOON_AFTER_MS = 24 * 3_600_000L
    const val FULL_AT = 99.0
    const val FULL_EVERY_DAYS = 7L
    const val VOLT_DAYS = 21
    const val TREND_DROP_V = 0.2
    const val TREND_BELOW_V = 12.4
    const val TREND_REPEAT_MS = 7 * 24 * 3_600_000L
    /** Overnight: a charge running between 19:00 and 05:00 is checked against the morning. */
    const val NIGHT_FROM_HOUR = 19
    const val NIGHT_UNTIL_HOUR = 5
    private const val DAY_MS = 24 * 3_600_000L

    data class Result(val alerts: List<Alert>, val state: CareState)

    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    fun evaluate(
        r: CarReading,
        open: ChargeSession?,
        state: CareState,
        settings: AlertSettings,
        zone: ZoneId,
    ): Result {
        val now = r.polledAt
        val alerts = mutableListOf<Alert>()
        var st = state.copy(watchingSince = state.watchingSince ?: now)
        val soc = r.soc
        val charging = r.isCharging == true
        val plugged = r.isPluggedIn == true || charging
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()

        // --- low battery while parked ----------------------------------------------------------
        if (soc != null) {
            if (soc < LOW_BATTERY_BELOW && !plugged && !st.lowBatteryAlerted) {
                alerts += Alert(
                    AlertType.LOW_BATTERY,
                    "Battery low",
                    "${Format.percent(soc)} while parked and not plugged in" + (r.rangeKm?.let { " (about ${Format.km(it)} left)" } ?: "") + ".",
                )
                st = st.copy(lowBatteryAlerted = true)
            } else if (st.lowBatteryAlerted && (soc >= LOW_BATTERY_RESET_AT || plugged)) {
                st = st.copy(lowBatteryAlerted = false)
            }
            // What the tips need to know.
            if (soc >= FULL_AT) st = st.copy(lastFullAt = now)
            st = if (soc < CHARGE_SOON_BELOW && !plugged) st.copy(lowSince = st.lowSince ?: now) else st.copy(lowSince = null)
        }

        // --- one tip, notified at most once a day ----------------------------------------------
        val tip = currentTip(st, r, now)
        if (tip != null && st.toldDay[tip.key] != day) {
            alerts += Alert(AlertType.BATTERY_CARE, tip.title, tip.text)
            st = st.copy(toldDay = st.toldDay + (tip.key to day))
        }

        // --- 12 V trend ---------------------------------------------------------------------------
        val volts = r.auxVoltage
        if (volts != null && !charging && st.restingVolts.none { it.day == day }) {
            st = st.copy(restingVolts = (st.restingVolts + DayVolts(day, volts)).takeLast(VOLT_DAYS))
        }
        trend(st.restingVolts)?.let { (before, nowV) ->
            val told = st.auxTrendToldAt
            if (told == null || now - told >= TREND_REPEAT_MS) {
                alerts += Alert(
                    AlertType.AUX_TREND,
                    "12 V battery getting weaker",
                    "Its resting voltage fell from ${Format.oneDecimal(before)} V to ${Format.oneDecimal(nowV)} V in a week. " +
                        "Worth having it checked before it leaves the car unable to start.",
                )
                st = st.copy(auxTrendToldAt = now)
            }
        }

        // --- overnight charge vs. departure ---------------------------------------------------
        val departure = settings.departureMinute
        val remaining = r.chargeRemainingMin
        if (departure != null && charging && open != null && remaining != null && remaining > 0 && soc != null &&
            st.byMorningChecked != open.startAt
        ) {
            val local = Instant.ofEpochMilli(now).atZone(zone)
            val hour = local.hour
            if (hour >= NIGHT_FROM_HOUR || hour < NIGHT_UNTIL_HOUR) {
                val morning = if (hour >= NIGHT_FROM_HOUR) local.toLocalDate().plusDays(1) else local.toLocalDate()
                val leaveAt = morning.atStartOfDay(zone).plusMinutes(departure.toLong()).toInstant().toEpochMilli()
                val doneAt = now + remaining * 60_000L
                st = st.copy(byMorningChecked = open.startAt)
                if (doneAt > leaveAt && leaveAt > now) {
                    val minutesLeft = (leaveAt - now) / 60_000.0
                    val atLeave = (soc + (100 - soc) * minutesLeft / remaining).coerceAtMost(100.0)
                    alerts += Alert(
                        AlertType.CHARGE_BY_MORNING,
                        "Charge won't finish by ${time(leaveAt, zone)}",
                        "It needs until ${time(doneAt, zone)}. At ${time(leaveAt, zone)} it will be about ${atLeave.roundToInt()}%.",
                    )
                }
            }
        }

        return Result(alerts.filter { settings.allows(it.type) }, st)
    }

    /** The one tip worth showing now, or null. */
    fun currentTip(st: CareState, r: CarReading?, now: Long): CareTip? {
        st.lowSince?.takeIf { now - it > CHARGE_SOON_AFTER_MS }?.let {
            return CareTip(
                "low",
                "Charge soon",
                "It's been under 20% for over a day. Plug in when you can: LFP batteries don't like sitting low.",
            )
        }
        val since = maxOf(st.lastFullAt ?: 0L, st.watchingSince ?: now)
        if (r?.isCharging != true && now - since > FULL_EVERY_DAYS * DAY_MS) {
            val ago = st.lastFullAt?.let { " Last full: ${(now - it) / DAY_MS} days ago." } ?: ""
            return CareTip(
                "full",
                "Time for a full charge",
                "Charge to 100% once this week so the battery % stays accurate: the Windsor's LFP battery needs to see full now and then.$ago",
            )
        }
        return null
    }

    /** (last week's, this week's) median resting voltage when it clearly fell and is getting low; else null. */
    fun trend(days: List<DayVolts>): Pair<Double, Double>? {
        if (days.size < 14) return null
        val thisWeek = median(days.takeLast(7).map { it.volts })
        val lastWeek = median(days.dropLast(7).takeLast(7).map { it.volts })
        return if (lastWeek - thisWeek >= TREND_DROP_V - 1e-9 && thisWeek < TREND_BELOW_V) lastWeek to thisWeek else null
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun time(ms: Long, zone: ZoneId): String = clock.format(Instant.ofEpochMilli(ms).atZone(zone))

    /**
     * How far the charge in the battery takes you at your own mileage: SoC × capacity × km/kWh.
     * Null without a SoC or a measured mileage.
     */
    fun estimatedRangeKm(socPercent: Double?, capacityKwh: Double, kmPerKwh: Double?): Double? {
        if (socPercent == null || kmPerKwh == null || kmPerKwh <= 0 || capacityKwh <= 0) return null
        return socPercent.coerceIn(0.0, 100.0) / 100.0 * capacityKwh * kmPerKwh
    }
}
