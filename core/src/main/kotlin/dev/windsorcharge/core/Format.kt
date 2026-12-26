package dev.windsorcharge.core

import java.util.Locale
import kotlin.math.roundToLong

/** Plain-text formatting shared by notifications, the UI and CSV export. */
object Format {
    fun percent(v: Double?): String = if (v == null) "?%" else "${v.roundToLong()}%"

    fun kwh(v: Double?): String = if (v == null) "? kWh" else String.format(Locale.US, "%.1f kWh", v)

    fun kw(v: Double?): String = if (v == null) "? kW" else String.format(Locale.US, "%.1f kW", v)

    fun km(v: Double?): String = if (v == null) "? km" else String.format(Locale.US, "%.0f km", v)

    fun oneDecimal(v: Double?): String = if (v == null) "–" else String.format(Locale.US, "%.1f", v)

    /** "6 h 10 m", "40 m", "0 m". */
    fun duration(ms: Long): String {
        val totalMin = (ms.coerceAtLeast(0) + 30_000) / 60_000
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "$h h $m m" else "$m m"
    }
}
