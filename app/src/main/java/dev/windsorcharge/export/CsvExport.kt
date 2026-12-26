package dev.windsorcharge.export

import dev.windsorcharge.core.ChargeSession
import dev.windsorcharge.core.StatsCalculator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Charge sessions as CSV, one row per session, local times. */
object CsvExport {
    private val header = listOf(
        "start", "end", "duration_min", "start_soc", "end_soc", "percent_added", "kwh_added",
        "avg_kw", "peak_kw", "kind", "capacity_kwh", "km_since_prev_charge", "kwh_since_prev_charge",
        "km_per_kwh", "km_per_percent", "start_odometer_km", "end_odometer_km", "gap", "inferred", "open",
    )

    fun sessions(sessions: List<ChargeSession>, zone: ZoneId): String {
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
        fun t(ms: Long?) = ms?.let { time.format(Instant.ofEpochMilli(it)) } ?: ""
        fun n(v: Double?, digits: Int = 2) = v?.let { String.format(Locale.US, "%.${digits}f", it) } ?: ""
        val rows = sessions.sortedBy { it.startAt }.map { s ->
            val cycle = StatsCalculator.cycleMileage(s)
            listOf(
                t(s.startAt), t(s.endAt), s.durationMs?.let { (it / 60_000).toString() } ?: "",
                n(s.startSoc, 1), n(s.endSoc, 1), n(s.percentAdded, 1), n(s.kwhAdded),
                n(s.avgPowerKw), n(s.peakPowerKw), s.kind.name, n(s.capacityKwh, 1),
                n(s.kmSincePrevCharge, 1), n(s.kwhSincePrevCharge, 1), n(cycle?.kmPerKwh), n(cycle?.kmPerPercent),
                n(s.startOdometerKm, 1), n(s.endOdometerKm, 1), s.gapFlag.toString(), s.inferred.toString(), s.open.toString(),
            ).joinToString(",")
        }
        return (listOf(header.joinToString(",")) + rows).joinToString("\n", postfix = "\n")
    }
}
