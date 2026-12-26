package dev.windsorcharge.core

import java.time.Instant
import java.time.ZoneId

/**
 * When to ask the car next. Every status read wakes the car's telematics unit, which runs from
 * the 12 V battery, so polling is gentle (intervals from mg-windsor-ha):
 *
 * | Car state                                  | Interval |
 * |--------------------------------------------|----------|
 * | Charging                                   | 10 min   |
 * | Plugged in, not charging / parked           | 30 min   |
 * | 00:00–06:00 local and not charging          | 60 min   |
 * | 12 V below 12.2 V and not charging          | 120 min  |
 * | Login blocked                              | until the block ends |
 * | Sync paused                                | never    |
 */
object PollPolicy {
    const val CHARGING_MIN = 10L
    const val PARKED_MIN = 30L
    const val NIGHT_MIN = 60L
    const val LOW_12V_MIN = 120L
    const val LOW_12V_THRESHOLD = 12.2
    const val NIGHT_START_HOUR = 0
    const val NIGHT_END_HOUR = 6
    /** Never sooner than this, whatever the countdown says. */
    const val MIN_DELAY_MIN = 5L
    /** After this many failed polls in a row, slow down to the night interval at least. */
    const val FAILURES_BEFORE_BACKOFF = 3
    /** Readings older than this don't describe the car any more: treat it as parked. */
    const val STALE_READING_MS = 3 * 3_600_000L

    data class Input(
        val now: Long,
        val zone: ZoneId,
        val lastReading: CarReading?,
        val loginBlockedUntil: Long? = null,
        val paused: Boolean = false,
        val consecutiveFailures: Int = 0,
    )

    sealed interface Decision {
        data object Paused : Decision
        data class After(val delayMs: Long, val reason: String) : Decision
    }

    private fun minutes(m: Long) = m * 60_000L

    fun next(input: Input): Decision {
        if (input.paused) return Decision.Paused
        val blocked = input.loginBlockedUntil
        if (blocked != null && blocked > input.now) {
            return Decision.After(blocked - input.now + minutes(1), "login blocked")
        }
        val r = input.lastReading?.takeIf { input.now - it.polledAt <= STALE_READING_MS }
        val charging = r?.isCharging == true

        var (interval, reason) = when {
            charging -> {
                val remaining = r?.chargeRemainingMin
                if (remaining != null && remaining in 1 until CHARGING_MIN) {
                    // Catch the end of the charge rather than miss it by most of an interval.
                    maxOf(MIN_DELAY_MIN, remaining + 2L) to "charging, nearly full"
                } else CHARGING_MIN to "charging"
            }
            r?.auxVoltage != null && r.auxVoltage < LOW_12V_THRESHOLD -> LOW_12V_MIN to "12 V battery low"
            isNight(input.now, input.zone) -> NIGHT_MIN to "night"
            r?.isPluggedIn == true -> PARKED_MIN to "plugged in"
            else -> PARKED_MIN to "parked"
        }
        if (input.consecutiveFailures >= FAILURES_BEFORE_BACKOFF && interval < NIGHT_MIN) {
            interval = NIGHT_MIN
            reason = "$reason, backing off after failures"
        }
        return Decision.After(minutes(interval), reason)
    }

    fun isNight(now: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(now).atZone(zone).hour.let { it in NIGHT_START_HOUR until NIGHT_END_HOUR }
}
