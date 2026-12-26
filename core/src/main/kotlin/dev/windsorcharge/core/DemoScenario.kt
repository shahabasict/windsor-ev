package dev.windsorcharge.core

import kotlin.math.roundToInt

/**
 * A scripted car for demo mode, so the whole app can be tried without contacting MG.
 *
 * One loop of the script (about 1.5 days of car time):
 *  - parked at 62 %, then a 48 km drive (to about 42 %), parked for the evening;
 *  - plugged in at 21:30, a slow 3.2 kW charge to 100 % overnight, unplugged;
 *  - the 12 V battery dips to 11.9 V once in the morning;
 *  - a 195 km drive down to about 20 %, then a 45 kW fast charge to 80 % in about 40 minutes;
 *  - plugged in but finished for a while, unplugged, and a short drive.
 *
 * Readings are spaced the way [PollPolicy] would space them. The script loops forever: each
 * loop continues the clock and the odometer, so sessions and stats keep building up.
 */
class DemoScenario(
    /** Epoch ms of the first reading. Its local time of day should be about 08:00. */
    private val startAt: Long,
    private val capacityKwh: Double = 38.0,
) {
    private val oneLoop: List<CarReading> = buildLoop()
    private val loopSpanMs: Long = oneLoop.last().polledAt - oneLoop.first().polledAt + 30 * MIN
    private val loopKm: Double = (oneLoop.last().odometerKm ?: 0.0) - START_ODO

    val stepsPerLoop: Int get() = oneLoop.size

    /** The reading for step [index] (0, 1, 2, …), continuing across loops. */
    fun reading(index: Int): CarReading {
        val loop = index / oneLoop.size
        val r = oneLoop[index % oneLoop.size]
        return r.copy(
            polledAt = r.polledAt + loop * loopSpanMs,
            carTime = r.carTime?.plus(loop * loopSpanMs),
            chargeStartAt = r.chargeStartAt?.plus(loop * loopSpanMs),
            chargeEndAt = r.chargeEndAt?.plus(loop * loopSpanMs),
            odometerKm = r.odometerKm?.plus(loop * loopKm),
        )
    }

    private companion object {
        const val MIN = 60_000L
        const val START_ODO = 12_480.0
        const val KM_PER_KWH = 6.4
    }

    private class Car(var t: Long, var soc: Double, var odo: Double, var kmSince: Double, var kwhSince: Double) {
        var aux = 12.6
        var pluggedIn = false
        var charging = false
        var powerKw = 0.0
        var chargeStart: Long? = null
        var chargeEnd: Long? = null
    }

    private fun buildLoop(): List<CarReading> {
        val out = mutableListOf<CarReading>()
        val car = Car(startAt, 62.0, START_ODO, 120.0, 120.0 / KM_PER_KWH)

        fun snap() {
            val remaining = if (car.charging && car.powerKw > 0)
                ((100.0 - car.soc) / 100.0 * capacityKwh / car.powerKw * 60).roundToInt() else null
            out += CarReading(
                polledAt = car.t,
                carTime = car.t - 20_000,
                soc = round1(car.soc),
                rangeKm = round1(car.soc / 100.0 * capacityKwh * KM_PER_KWH),
                odometerKm = round1(car.odo),
                auxVoltage = car.aux,
                isPluggedIn = car.pluggedIn,
                isCharging = car.charging,
                powerKw = if (car.charging) car.powerKw else 0.0,
                chargeRemainingMin = remaining,
                batteryEnergyKwh = round1(car.soc / 100.0 * capacityKwh),
                capacityKwh = null,
                kmSinceLastCharge = round1(car.kmSince),
                kwhSinceLastCharge = round1(car.kwhSince),
                chargeStartAt = car.chargeStart,
                chargeEndAt = car.chargeEnd,
                source = "fake",
                server = "fake",
            )
        }

        fun park(readings: Int, everyMin: Long = 30) = repeat(readings) { snap(); car.t += everyMin * MIN }

        fun drive(km: Double, minutes: Long) {
            val steps = (minutes / 30).coerceAtLeast(1)
            repeat(steps.toInt()) {
                val part = km / steps
                car.odo += part
                car.kmSince += part
                car.kwhSince += part / KM_PER_KWH
                car.soc -= part / KM_PER_KWH / capacityKwh * 100.0
                car.t += 30 * MIN
                snap()
            }
            car.t += 30 * MIN
        }

        fun charge(kw: Double, toSoc: Double, everyMin: Long, taper: Boolean = false) {
            car.pluggedIn = true
            car.charging = true
            car.chargeStart = car.t - 3 * MIN
            car.powerKw = kw
            while (car.soc < toSoc - 0.01) {
                car.t += everyMin * MIN
                val p = if (taper && car.soc > toSoc - 10) kw * 0.6 else kw
                car.powerKw = p
                car.soc = minOf(toSoc, car.soc + p * everyMin / 60.0 / capacityKwh * 100.0)
                snap()
            }
            // The car finishes between two polls.
            car.charging = false
            car.powerKw = 0.0
            car.chargeEnd = car.t + 4 * MIN
            car.kmSince = 0.0
            car.kwhSince = 0.0
            car.t += 10 * MIN
            snap() // plugged in, done
        }

        park(3)                       // 08:00 parked at 62 %
        drive(48.0, 90)               // to about 42 %
        park(20)                      // through the evening
        car.t = alignTo(car.t, 21, 30)
        snap()                        // 21:30 parked, about to plug in
        car.t += 2 * MIN
        charge(3.2, 100.0, 10)        // overnight slow charge
        park(2)
        car.pluggedIn = false
        park(4, 60)                   // night: hourly
        car.aux = 11.9
        park(1)                       // the 12 V dip
        car.aux = 12.5
        park(2)
        drive(195.0, 240)             // down to about 20 %
        park(1)
        charge(45.0, 80.0, 10, taper = true) // fast charge
        park(2)                       // plugged in, finished
        car.pluggedIn = false
        park(1)
        drive(20.0, 30)
        park(3)
        return out
    }

    private fun round1(v: Double) = (v * 10).roundToInt() / 10.0

    /** The next time at or after [t] that is [hour]:[minute] of the same scripted day (day = 24 h after startAt). */
    private fun alignTo(t: Long, hour: Int, minute: Int): Long {
        val dayStart = startAt - 8 * 60 * MIN // startAt is 08:00 local
        var target = dayStart + (hour * 60L + minute) * MIN
        while (target < t) target += 24 * 60 * MIN
        return target
    }
}
