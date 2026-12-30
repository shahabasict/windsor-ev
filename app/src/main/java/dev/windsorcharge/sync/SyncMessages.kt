package dev.windsorcharge.sync

import dev.windsorcharge.core.CarReading
import dev.windsorcharge.core.Format

/** Plain-language results for the UI. */
object SyncMessages {
    fun serverName(server: String?): String = when (server) {
        "new" -> "MG's newer server"
        "old" -> "MG's older server"
        "fake" -> "the demo car"
        else -> "MG"
    }

    /**
     * What a successful read found, including the two facts that matter most on a new setup:
     * which server answered, and whether MG sent a charging status at all.
     */
    fun ok(r: CarReading): String {
        if (r.source == "fake") return "Demo step: ${Format.percent(r.soc)}"
        val charge = when {
            r.isCharging == true -> "charging status received (charging, ${Format.kw(r.powerKw)})"
            r.isCharging == false -> "charging status received"
            else -> "no charging status from MG (charges will be worked out from the battery %)"
        }
        return "Read OK from ${serverName(r.server)}: ${Format.percent(r.soc)}, $charge"
    }

    fun describe(o: SyncOutcome): String = when (o) {
        is SyncOutcome.Ok -> ok(o.reading)
        is SyncOutcome.Skipped -> o.reason
        is SyncOutcome.Failed -> o.message
    }
}
