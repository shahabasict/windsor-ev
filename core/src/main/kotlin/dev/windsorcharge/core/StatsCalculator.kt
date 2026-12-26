package dev.windsorcharge.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Mileage of one charge cycle (the driving between the previous charge and this one). */
data class CycleMileage(
    val sessionId: Long,
    /** When the cycle ended, which is when this session started. */
    val at: Long,
    val km: Double,
    val kwh: Double,
    val kmPerKwh: Double?,
    val whPerKm: Double?,
    val kmPerPercent: Double?,
)

data class SinceLastCharge(
    val km: Double?,
    val kwh: Double?,
    val kmPerKwh: Double?,
    val whPerKm: Double?,
    val socUsed: Double?,
    val kmPerPercent: Double?,
)

data class WeekCount(val weekStart: LocalDate, val charges: Int)

data class Stats(
    val sessions: Int,
    val fastSessions: Int,
    val slowSessions: Int,
    /** Energy-weighted: total km / total kWh over all measurable cycles. */
    val overallKmPerKwh: Double?,
    /** Energy-weighted over the last [StatsCalculator.RECENT_CYCLES] measurable cycles. */
    val recentKmPerKwh: Double?,
    val overallWhPerKm: Double?,
    val avgChargeDurationMin: Double?,
    val avgKwhPerCharge: Double?,
    val avgPercentAdded: Double?,
    /** Plug-ins by local hour of day, 24 buckets. */
    val plugInHours: List<Int>,
    val mostCommonPlugInHour: Int?,
    /** Oldest first, the current week last. */
    val chargesPerWeek: List<WeekCount>,
    val avgChargesPerWeek: Double?,
    /** One point per cycle, oldest first, for the trend chart. */
    val cycles: List<CycleMileage>,
    val sinceLastCharge: SinceLastCharge?,
)

object StatsCalculator {
    const val RECENT_CYCLES = 10
    const val WEEKS = 8
    /** Cycles shorter than this, or using less energy, are too small to quote mileage for. */
    const val MIN_CYCLE_KM = 2.0
    const val MIN_CYCLE_KWH = 0.5
    const val MIN_SOC_USED = 1.0

    fun ratio(numerator: Double?, denominator: Double?): Double? {
        if (numerator == null || denominator == null || denominator == 0.0) return null
        val r = numerator / denominator
        return if (r.isFinite()) r else null
    }

    fun cycleMileage(s: ChargeSession): CycleMileage? {
        val km = s.kmSincePrevCharge ?: return null
        val kwh = s.kwhSincePrevCharge ?: return null
        if (km < MIN_CYCLE_KM || kwh < MIN_CYCLE_KWH) return null
        return CycleMileage(
            sessionId = s.id,
            at = s.startAt,
            km = km,
            kwh = kwh,
            kmPerKwh = ratio(km, kwh),
            whPerKm = ratio(kwh * 1000, km),
            kmPerPercent = s.socUsedSincePrevCharge?.takeIf { it >= MIN_SOC_USED }?.let { ratio(km, it) },
        )
    }

    /** Total km over total kWh: long cycles count for more than short ones. */
    fun weightedKmPerKwh(cycles: List<CycleMileage>): Double? =
        ratio(cycles.sumOf { it.km }.takeIf { cycles.isNotEmpty() }, cycles.sumOf { it.kwh })

    /**
     * @param sessions closed sessions (open ones are ignored), any order.
     * @param latest the latest reading, for "since last charge".
     */
    fun compute(sessions: List<ChargeSession>, latest: CarReading?, now: Long, zone: ZoneId): Stats {
        val closed = sessions.filter { !it.open && it.endAt != null }.sortedBy { it.startAt }
        val cycles = closed.mapNotNull { cycleMileage(it) }
        val overall = weightedKmPerKwh(cycles)
        val recent = weightedKmPerKwh(cycles.takeLast(RECENT_CYCLES))

        val durations = closed.mapNotNull { it.durationMs?.takeIf { d -> d > 0 } }
        val kwhs = closed.map { it.kwhAdded }.filter { it > 0 }
        val percents = closed.mapNotNull { it.percentAdded?.takeIf { p -> p > 0 } }

        val hours = MutableList(24) { 0 }
        for (s in closed) hours[Instant.ofEpochMilli(s.startAt).atZone(zone).hour]++
        val maxHour = hours.maxOrNull() ?: 0
        val mostCommon = if (maxHour > 0) hours.indexOf(maxHour) else null

        val thisWeek = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val weeks = (WEEKS - 1 downTo 0).map { thisWeek.minusWeeks(it.toLong()) }
        val perWeek = weeks.map { start ->
            val end = start.plusWeeks(1)
            WeekCount(start, closed.count {
                val d = Instant.ofEpochMilli(it.startAt).atZone(zone).toLocalDate()
                !d.isBefore(start) && d.isBefore(end)
            })
        }
        // Average over the weeks since the first charge (at most WEEKS), so a new install isn't diluted.
        val firstWeek = closed.firstOrNull()?.let {
            Instant.ofEpochMilli(it.startAt).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        }
        val coveredWeeks = perWeek.filter { firstWeek != null && !it.weekStart.isBefore(firstWeek) }
        val avgPerWeek = if (coveredWeeks.isEmpty()) null else coveredWeeks.sumOf { it.charges }.toDouble() / coveredWeeks.size

        return Stats(
            sessions = closed.size,
            fastSessions = closed.count { it.kind == ChargeKind.FAST },
            slowSessions = closed.count { it.kind == ChargeKind.SLOW },
            overallKmPerKwh = overall,
            recentKmPerKwh = recent,
            overallWhPerKm = overall?.let { 1000.0 / it },
            avgChargeDurationMin = durations.takeIf { it.isNotEmpty() }?.average()?.div(60_000.0),
            avgKwhPerCharge = kwhs.takeIf { it.isNotEmpty() }?.average(),
            avgPercentAdded = percents.takeIf { it.isNotEmpty() }?.average(),
            plugInHours = hours,
            mostCommonPlugInHour = mostCommon,
            chargesPerWeek = perWeek,
            avgChargesPerWeek = avgPerWeek,
            cycles = cycles,
            sinceLastCharge = sinceLastCharge(latest, closed.lastOrNull()),
        )
    }

    fun sinceLastCharge(latest: CarReading?, lastClosed: ChargeSession?): SinceLastCharge? {
        latest ?: return null
        val km = latest.kmSinceLastCharge
        val kwh = latest.kwhSinceLastCharge
        if (km == null && kwh == null) return null
        val socUsed = lastClosed?.endSoc?.let { end -> latest.soc?.let { (end - it).takeIf { u -> u >= 0 } } }
        return SinceLastCharge(
            km = km,
            kwh = kwh,
            kmPerKwh = if ((km ?: 0.0) >= MIN_CYCLE_KM && (kwh ?: 0.0) >= MIN_CYCLE_KWH) ratio(km, kwh) else null,
            whPerKm = if ((km ?: 0.0) >= MIN_CYCLE_KM && (kwh ?: 0.0) >= MIN_CYCLE_KWH) ratio(kwh?.times(1000), km) else null,
            socUsed = socUsed,
            kmPerPercent = socUsed?.takeIf { it >= MIN_SOC_USED }?.let { ratio(km, it) },
        )
    }
}
