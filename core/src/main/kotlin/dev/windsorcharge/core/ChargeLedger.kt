package dev.windsorcharge.core

import kotlin.math.round

/**
 * Turns a time-ordered stream of [CarReading]s into charge sessions. Pure: the app loads the
 * [State] from its database, calls [observe], and stores what the events say.
 *
 * Rules (adapted from odograph's ChargeLedger, MIT):
 *  - A session opens on the first reading that shows the car charging, and snapshots the car's
 *    "since last charge" km and kWh at that moment: that is the mileage of the cycle just ended.
 *  - It stays open across gaps in readings while the car still says it is charging. A gap is
 *    never a reason to close it: the SoC swing still captures what went in.
 *  - It closes on the first reading that shows the car not charging.
 *  - kWh added = change in SoC × capacity. Never an integration of power readings.
 *  - Fast or slow is decided by the majority of power readings, not one spike.
 *  - A charge that stops and restarts within 20 minutes, without the car moving, is the same session.
 *  - Implausible readings (SoC outside 0–100, a big SoC jump while not charging) are ignored.
 */
object ChargeLedger {
    const val FAST_CHARGE_KW = 10.0
    /** With fewer power readings than this, the majority isn't evidence; the average power decides. */
    const val FAST_EVIDENCE_MIN_SAMPLES = 3
    /** Power below this is the idle draw, not a charging sample. */
    const val MIN_POWER_KW = 0.3
    const val GAP_FLAG_MS = 45 * 60_000L
    const val RESUME_WINDOW_MS = 20 * 60_000L
    const val RESUME_MAX_SOC_DROP = 1.0
    /** Odometer moved more than this, km: the car was driven. */
    const val MOVED_KM = 0.5
    /** A SoC rise bigger than this while the car says it is not charging is a bad reading. */
    const val MAX_SOC_JUMP = 30.0
    const val SOC_JUMP_WINDOW_MS = 30 * 60_000L
    /** An open charge followed by a SoC this much lower was over: the car was driven since. */
    const val STALE_SOC_DROP = 1.5
    /** The car's own start time this long after the open charge was last seen means a new charge. */
    const val STALE_START_SKEW_MS = 2 * 60_000L
    /** Without a charging status, SoC rising this much with the car parked means it charged. */
    const val INFER_SOC_RISE = 2.0
    /** The anchor reading for a session's start can be at most this old. */
    const val MAX_ANCHOR_AGE_MS = 12 * 3_600_000L
    /** How far before its last charging reading the car's own end time may lie (clock skew). */
    const val END_TIME_SKEW_MS = 15 * 60_000L

    data class State(
        val open: ChargeSession? = null,
        /** The latest closed session of the same source, for resuming and for SoC used since. */
        val lastClosed: ChargeSession? = null,
        /** The latest stored reading before this one (already sanitized). */
        val previous: CarReading? = null,
    )

    sealed interface Event {
        val session: ChargeSession
        data class Opened(override val session: ChargeSession) : Event
        data class Updated(override val session: ChargeSession) : Event
        data class Resumed(override val session: ChargeSession) : Event
        data class Closed(override val session: ChargeSession) : Event
    }

    data class Result(val state: State, val events: List<Event>, val reading: CarReading)

    /** Capacity to use: the user's override, else what the car reports, else [default]. */
    fun effectiveCapacity(overrideKwh: Double?, reportedKwh: Double?, default: Double = 38.0): Double =
        overrideKwh?.takeIf { it in 10.0..150.0 } ?: reportedKwh?.takeIf { it in 10.0..150.0 } ?: default

    fun energyKwh(startSoc: Double?, endSoc: Double?, capacityKwh: Double): Double {
        if (startSoc == null || endSoc == null || capacityKwh <= 0) return 0.0
        val added = (endSoc.coerceIn(0.0, 100.0) - startSoc.coerceIn(0.0, 100.0)) / 100.0 * capacityKwh
        return round2(added.coerceIn(0.0, capacityKwh))
    }

    fun round2(v: Double): Double = round(v * 100.0) / 100.0

    /** Drops values that cannot be right; the rest of the reading is kept. */
    fun sanitize(r: CarReading, previous: CarReading?): CarReading {
        var soc = r.soc?.takeIf { it.isFinite() && it in 0.0..100.0 }
        val prevSoc = previous?.soc
        if (soc != null && prevSoc != null) {
            val dt = r.polledAt - previous!!.polledAt
            if (r.isCharging == false && soc - prevSoc > MAX_SOC_JUMP && dt in 0..SOC_JUMP_WINDOW_MS) soc = null
        }
        val odo = r.odometerKm?.takeIf { it.isFinite() && it >= 0 }
            ?.takeUnless { previous?.odometerKm != null && it < previous.odometerKm - 1.0 }
        return r.copy(
            soc = soc,
            odometerKm = odo,
            rangeKm = r.rangeKm?.takeIf { it.isFinite() && it in 0.0..1000.0 },
            auxVoltage = r.auxVoltage?.takeIf { it in 6.0..16.5 },
            powerKw = r.powerKw?.takeIf { it.isFinite() && it in 0.0..400.0 },
            capacityKwh = r.capacityKwh?.takeIf { it in 10.0..150.0 },
            kmSinceLastCharge = r.kmSinceLastCharge?.takeIf { it.isFinite() && it in 0.0..2000.0 },
            kwhSinceLastCharge = r.kwhSinceLastCharge?.takeIf { it.isFinite() && it in 0.0..200.0 },
        )
    }

    fun observe(state: State, raw: CarReading, capacityKwh: Double): Result {
        val prev = state.previous
        val r = sanitize(raw, prev)
        val open = state.open
        val charging = chargingNow(r, prev)
        val events = mutableListOf<Event>()

        val newState = when {
            charging == true && open != null && isStale(open, r) -> {
                // The unplug was never seen: the car drove, or a new charge began after the old one.
                // Close the old charge where it was last seen, then start this one on its own.
                val ended = closeStale(open, r)
                val s = openSession(r, prev, ended, capacityKwh, inferred = r.isCharging == null)
                events += Event.Closed(ended)
                events += Event.Opened(s)
                state.copy(open = s, lastClosed = ended)
            }
            charging == true && open != null -> {
                val s = extend(open, r)
                events += Event.Updated(s)
                state.copy(open = s)
            }
            charging == true -> {
                val resumable = state.lastClosed?.takeIf { canResume(it, r) }
                if (resumable != null) {
                    val reopened = extend(
                        resumable.copy(open = true, endAt = null, kind = ChargeKind.UNKNOWN, avgPowerKw = null),
                        r,
                    )
                    events += Event.Resumed(reopened)
                    state.copy(open = reopened, lastClosed = null)
                } else {
                    val s = openSession(r, prev, state.lastClosed, capacityKwh, inferred = r.isCharging == null)
                    events += Event.Opened(s)
                    state.copy(open = s)
                }
            }
            charging == false && open != null -> {
                val s = close(open, r)
                events += Event.Closed(s)
                state.copy(open = null, lastClosed = s)
            }
            charging == null && open != null && r.soc != null && (open.endSoc == null || r.soc > open.endSoc) -> {
                // No charging status this time, but the SoC still climbed: keep the session current.
                val s = open.copy(
                    endSoc = r.soc,
                    startSoc = open.startSoc ?: r.soc,
                    kwhAdded = energyKwh(open.startSoc ?: r.soc, r.soc, open.capacityKwh),
                    gapFlag = open.gapFlag || r.polledAt - open.lastReadingAt > GAP_FLAG_MS,
                    lastReadingAt = r.polledAt,
                    endOdometerKm = r.odometerKm ?: open.endOdometerKm,
                )
                events += Event.Updated(s)
                state.copy(open = s)
            }
            else -> state
        }
        return Result(newState.copy(previous = r), events, r)
    }

    /** True/false when the car (or the evidence) says so; null when it can't be told. */
    internal fun chargingNow(r: CarReading, prev: CarReading?): Boolean? {
        r.isCharging?.let { return it }
        if (r.isPluggedIn == false) return false
        // No charging status: infer from the SoC and the odometer.
        if (prev == null) return null
        if (moved(prev.odometerKm, r.odometerKm)) return false
        val soc = r.soc ?: return null
        val prevSoc = prev.soc ?: return null
        val rise = soc - prevSoc
        return when {
            rise >= INFER_SOC_RISE -> true
            rise <= -1.0 -> false
            else -> null
        }
    }

    private fun moved(fromKm: Double?, toKm: Double?): Boolean =
        fromKm != null && toKm != null && toKm - fromKm > MOVED_KM

    /**
     * Whether [open] is an earlier charge whose end the app never saw (adapted from Volta's
     * ChargeTracker, Apache-2.0): the car has moved since, the battery is lower than the charge
     * left it, or the car says the charge now running began after the open one was last seen.
     */
    internal fun isStale(open: ChargeSession, r: CarReading): Boolean {
        if (moved(open.endOdometerKm ?: open.startOdometerKm, r.odometerKm)) return true
        val soc = r.soc
        val endSoc = open.endSoc
        if (soc != null && endSoc != null && soc < endSoc - STALE_SOC_DROP) return true
        val carStart = r.chargeStartAt
        return carStart != null && carStart > open.lastReadingAt + STALE_START_SKEW_MS && carStart <= r.polledAt
    }

    /** Closes [open] where it was last seen charging. */
    private fun closeStale(open: ChargeSession, r: CarReading): ChargeSession {
        // While a new charge runs, the car's end time is that of the charge before: this one.
        val carEnd = r.chargeEndAt?.takeIf {
            it in (open.lastReadingAt - END_TIME_SKEW_MS)..r.polledAt && it > open.startAt &&
                (r.chargeStartAt == null || it <= r.chargeStartAt)
        }
        val endAt = carEnd?.let { maxOf(it, open.lastReadingAt) } ?: open.lastReadingAt
        val kwh = energyKwh(open.startSoc, open.endSoc, open.capacityKwh)
        val avg = if (endAt - open.startAt >= 5 * 60_000L && kwh > 0) round2(kwh / ((endAt - open.startAt) / 3_600_000.0)) else null
        return open.copy(
            endAt = endAt,
            kwhAdded = kwh,
            avgPowerKw = avg,
            kind = classify(open.powerSamples, open.fastSamples, avg),
            gapFlag = true,
            open = false,
        )
    }

    private fun canResume(last: ChargeSession, r: CarReading): Boolean {
        val endedAt = last.endAt ?: return false
        if (last.source != r.source) return false
        if (r.polledAt - endedAt !in 0..RESUME_WINDOW_MS) return false
        if (moved(last.endOdometerKm, r.odometerKm)) return false
        val soc = r.soc
        val endSoc = last.endSoc
        return soc == null || endSoc == null || soc >= endSoc - RESUME_MAX_SOC_DROP
    }

    private fun powerSample(r: CarReading): Double? = r.powerKw?.takeIf { it >= MIN_POWER_KW }

    private fun openSession(
        r: CarReading,
        prev: CarReading?,
        lastClosed: ChargeSession?,
        capacityKwh: Double,
        inferred: Boolean,
    ): ChargeSession {
        // Anchor the start to the last level seen before charging: a charge begun at 51% may be
        // first seen at 90%, and the 51 -> 90 is real charge that belongs to this session.
        val anchor = prev?.takeIf {
            it.soc != null && r.soc != null && it.soc < r.soc &&
                !moved(it.odometerKm, r.odometerKm) &&
                r.polledAt - it.polledAt in 0..MAX_ANCHOR_AGE_MS &&
                it.isCharging != true
        }
        val startSoc = anchor?.soc ?: r.soc
        val earliest = maxOf(prev?.polledAt ?: Long.MIN_VALUE, lastClosed?.endAt ?: Long.MIN_VALUE, r.polledAt - 24 * 3_600_000L)
        val carStart = r.chargeStartAt?.takeIf { it in earliest..r.polledAt }
        val startAt = carStart ?: anchor?.polledAt ?: r.polledAt

        // The counters may already have been reset when the car started charging; then the
        // reading before this one holds the cycle's real totals.
        val useCurrent = r.kmSinceLastCharge != null &&
            (prev?.kmSinceLastCharge == null || r.kmSinceLastCharge >= prev.kmSinceLastCharge - 0.05)
        val km = if (useCurrent) r.kmSinceLastCharge else prev?.kmSinceLastCharge
        val kwh = if (useCurrent) r.kwhSinceLastCharge else prev?.kwhSinceLastCharge

        val socUsed = lastClosed?.takeIf { it.source == r.source }?.endSoc?.let { end ->
            startSoc?.let { (end - it).takeIf { used -> used >= 0 } }
        }
        val p = powerSample(r)
        return ChargeSession(
            startAt = startAt,
            startSoc = startSoc,
            endSoc = r.soc,
            capacityKwh = capacityKwh,
            startOdometerKm = r.odometerKm ?: prev?.odometerKm,
            endOdometerKm = r.odometerKm,
            kwhAdded = energyKwh(startSoc, r.soc, capacityKwh),
            peakPowerKw = p,
            powerSamples = if (p != null) 1 else 0,
            fastSamples = if (p != null && p >= FAST_CHARGE_KW) 1 else 0,
            kmSincePrevCharge = km,
            kwhSincePrevCharge = kwh,
            socUsedSincePrevCharge = socUsed,
            inferred = inferred,
            lastReadingAt = r.polledAt,
            open = true,
            source = r.source,
        )
    }

    private fun extend(open: ChargeSession, r: CarReading): ChargeSession {
        val p = powerSample(r)
        val startSoc = open.startSoc ?: r.soc
        val endSoc = r.soc ?: open.endSoc
        return open.copy(
            startSoc = startSoc,
            endSoc = endSoc,
            endOdometerKm = r.odometerKm ?: open.endOdometerKm,
            kwhAdded = energyKwh(startSoc, endSoc, open.capacityKwh),
            peakPowerKw = if (p != null) maxOf(open.peakPowerKw ?: 0.0, p) else open.peakPowerKw,
            powerSamples = open.powerSamples + if (p != null) 1 else 0,
            fastSamples = open.fastSamples + if (p != null && p >= FAST_CHARGE_KW) 1 else 0,
            gapFlag = open.gapFlag || r.polledAt - open.lastReadingAt > GAP_FLAG_MS,
            inferred = open.inferred && r.isCharging == null,
            lastReadingAt = r.polledAt,
        )
    }

    private fun close(open: ChargeSession, r: CarReading): ChargeSession {
        val drove = moved(open.endOdometerKm ?: open.startOdometerKm, r.odometerKm)
        // After a drive the reading's SoC is lower than where the charge ended: keep the last charging one.
        val endSoc = if (drove) open.endSoc ?: r.soc else r.soc ?: open.endSoc
        val carEnd = r.chargeEndAt?.takeIf { it in (open.lastReadingAt - END_TIME_SKEW_MS)..r.polledAt && it > open.startAt }
        val endAt = when {
            carEnd != null -> maxOf(carEnd, open.lastReadingAt)
            drove -> open.lastReadingAt
            else -> r.polledAt
        }
        val kwh = energyKwh(open.startSoc, endSoc, open.capacityKwh)
        val hours = (endAt - open.startAt) / 3_600_000.0
        val avg = if (endAt - open.startAt >= 5 * 60_000L && kwh > 0) round2(kwh / hours) else null
        return open.copy(
            endAt = endAt,
            endSoc = endSoc,
            endOdometerKm = if (drove) open.endOdometerKm else r.odometerKm ?: open.endOdometerKm,
            kwhAdded = kwh,
            avgPowerKw = avg,
            kind = classify(open.powerSamples, open.fastSamples, avg),
            gapFlag = open.gapFlag || r.polledAt - open.lastReadingAt > GAP_FLAG_MS,
            open = false,
        )
    }

    /**
     * Fast or slow by the majority of power readings. With too few readings to be a majority,
     * the average power (from the SoC swing) decides, so a single spike never makes a home
     * charge fast. With no power readings and no average either: UNKNOWN.
     */
    fun classify(samples: Int, fast: Int, avgPowerKw: Double?): ChargeKind = when {
        samples >= FAST_EVIDENCE_MIN_SAMPLES -> if (fast * 2 > samples) ChargeKind.FAST else ChargeKind.SLOW
        samples > 0 -> when {
            avgPowerKw != null -> if (avgPowerKw >= FAST_CHARGE_KW) ChargeKind.FAST else ChargeKind.SLOW
            else -> if (fast * 2 > samples) ChargeKind.FAST else ChargeKind.SLOW
        }
        avgPowerKw != null -> if (avgPowerKw >= FAST_CHARGE_KW) ChargeKind.FAST else ChargeKind.SLOW
        else -> ChargeKind.UNKNOWN
    }
}
