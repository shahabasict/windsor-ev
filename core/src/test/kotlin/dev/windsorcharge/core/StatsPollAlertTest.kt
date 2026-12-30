package dev.windsorcharge.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
private const val H = 3_600_000L

private fun ist(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Long =
    LocalDateTime.of(y, mo, d, h, mi).atZone(IST).toInstant().toEpochMilli()

private fun session(
    id: Long,
    start: Long,
    hours: Double = 6.0,
    from: Double = 30.0,
    to: Double = 90.0,
    km: Double? = 150.0,
    kwh: Double? = 25.0,
    socUsed: Double? = 60.0,
    kind: ChargeKind = ChargeKind.SLOW,
) = ChargeSession(
    id = id,
    startAt = start,
    endAt = start + (hours * H).toLong(),
    startSoc = from,
    endSoc = to,
    capacityKwh = 38.0,
    kwhAdded = ChargeLedger.energyKwh(from, to, 38.0),
    kind = kind,
    kmSincePrevCharge = km,
    kwhSincePrevCharge = kwh,
    socUsedSincePrevCharge = socUsed,
    lastReadingAt = start,
    open = false,
)

class StatsCalculatorTest {

    @Test
    fun `km per kWh is weighted by energy, not a mean of ratios`() {
        val sessions = listOf(
            session(1, ist(2026, 12, 1, 21), km = 200.0, kwh = 40.0), // 5.0
            session(2, ist(2026, 12, 3, 21), km = 10.0, kwh = 1.0),   // 10.0, but tiny
        )
        val stats = StatsCalculator.compute(sessions, null, ist(2026, 12, 4, 12), IST)
        assertEquals(210.0 / 41.0, stats.overallKmPerKwh!!, 1e-9)
        assertEquals(1000.0 / (210.0 / 41.0), stats.overallWhPerKm!!, 1e-9)
    }

    @Test
    fun `recent km per kWh uses only the last 10 cycles`() {
        val old = (1..5).map { session(it.toLong(), ist(2026, 10, it, 21), km = 100.0, kwh = 25.0) } // 4.0
        val recent = (1..10).map { session(10L + it, ist(2026, 11, it, 21), km = 140.0, kwh = 20.0) } // 7.0
        val stats = StatsCalculator.compute(old + recent, null, ist(2026, 12, 1, 12), IST)
        assertEquals(7.0, stats.recentKmPerKwh!!, 1e-9)
        assertEquals((500.0 + 1400.0) / (125.0 + 200.0), stats.overallKmPerKwh!!, 1e-9)
        assertEquals(15, stats.cycles.size)
    }

    @Test
    fun `plug-in hours are counted in the local time zone`() {
        val sessions = listOf(
            session(1, ist(2026, 12, 1, 21, 30)),
            session(2, ist(2026, 12, 2, 21, 5)),
            session(3, ist(2026, 12, 3, 7, 45)),
        )
        val stats = StatsCalculator.compute(sessions, null, ist(2026, 12, 4, 12), IST)
        assertEquals(2, stats.plugInHours[21])
        assertEquals(1, stats.plugInHours[7])
        assertEquals(21, stats.mostCommonPlugInHour)
        // 21:30 IST is 16:00 UTC: the same data read in UTC lands elsewhere.
        assertEquals(1, StatsCalculator.compute(sessions, null, ist(2026, 12, 4, 12), ZoneId.of("UTC")).plugInHours[16])
    }

    @Test
    fun `charges per week covers the last 8 weeks, current week last`() {
        val now = ist(2026, 12, 23, 12) // a Wednesday
        val sessions = listOf(
            session(1, ist(2026, 12, 21, 21)), // this week (Mon 21 Dec)
            session(2, ist(2026, 12, 22, 21)),
            session(3, ist(2026, 12, 15, 21)), // last week
            session(4, ist(2026, 9, 1, 21)),   // too old
        )
        val stats = StatsCalculator.compute(sessions, null, now, IST)
        assertEquals(8, stats.chargesPerWeek.size)
        assertEquals(LocalDate.of(2026, 12, 21), stats.chargesPerWeek.last().weekStart)
        assertEquals(2, stats.chargesPerWeek.last().charges)
        assertEquals(1, stats.chargesPerWeek[6].charges)
        assertEquals(3, stats.chargesPerWeek.sumOf { it.charges })
        assertEquals(3.0 / 8, stats.avgChargesPerWeek!!, 1e-9)
    }

    @Test
    fun `averages over closed sessions`() {
        val sessions = listOf(
            session(1, ist(2026, 12, 1, 21), hours = 6.0, from = 20.0, to = 100.0),
            session(2, ist(2026, 12, 3, 12), hours = 1.0, from = 20.0, to = 80.0, kind = ChargeKind.FAST),
            session(3, ist(2026, 12, 4, 12), hours = 1.0).copy(open = true, endAt = null),
        )
        val stats = StatsCalculator.compute(sessions, null, ist(2026, 12, 5, 12), IST)
        assertEquals(2, stats.sessions)
        assertEquals(1, stats.fastSessions)
        assertEquals(210.0, stats.avgChargeDurationMin!!, 1e-9)
        assertEquals((30.4 + 22.8) / 2, stats.avgKwhPerCharge!!, 1e-9)
        assertEquals(70.0, stats.avgPercentAdded!!, 1e-9)
    }

    @Test
    fun `division by zero and missing data give null`() {
        val empty = StatsCalculator.compute(emptyList(), null, ist(2026, 12, 5, 12), IST)
        assertNull(empty.overallKmPerKwh)
        assertNull(empty.recentKmPerKwh)
        assertNull(empty.avgChargeDurationMin)
        assertNull(empty.avgKwhPerCharge)
        assertNull(empty.mostCommonPlugInHour)
        assertNull(empty.avgChargesPerWeek)
        assertNull(empty.sinceLastCharge)
        assertNull(StatsCalculator.ratio(5.0, 0.0))
        assertNull(StatsCalculator.cycleMileage(session(1, 0, km = 0.0, kwh = 0.0)))
        val noSoc = StatsCalculator.cycleMileage(session(1, 0, socUsed = 0.0))!!
        assertNull(noSoc.kmPerPercent)
    }

    @Test
    fun `per cycle mileage and since last charge`() {
        val c = StatsCalculator.cycleMileage(session(1, 0, km = 150.0, kwh = 25.0, socUsed = 60.0))!!
        assertEquals(6.0, c.kmPerKwh!!, 1e-9)
        assertEquals(1000.0 * 25 / 150, c.whPerKm!!, 1e-9)
        assertEquals(2.5, c.kmPerPercent!!, 1e-9)

        val last = session(1, ist(2026, 12, 1, 21), to = 100.0)
        val latest = CarReading(polledAt = ist(2026, 12, 2, 18), soc = 80.0, kmSinceLastCharge = 52.0, kwhSinceLastCharge = 8.0)
        val since = StatsCalculator.sinceLastCharge(latest, last)!!
        assertEquals(6.5, since.kmPerKwh!!, 1e-9)
        assertEquals(20.0, since.socUsed!!, 1e-9)
        assertEquals(2.6, since.kmPerPercent!!, 1e-9)
    }
}

class PollPolicyTest {
    private val day = ist(2026, 12, 23, 14)
    private val night = ist(2026, 12, 23, 2)

    private fun after(input: PollPolicy.Input): Long {
        val d = PollPolicy.next(input)
        assertIs<PollPolicy.Decision.After>(d)
        return d.delayMs / 60_000
    }

    private fun r(at: Long, charging: Boolean = false, plugged: Boolean = charging, aux: Double = 12.6, remaining: Int? = null) =
        CarReading(polledAt = at, isCharging = charging, isPluggedIn = plugged, auxVoltage = aux, chargeRemainingMin = remaining)

    @Test
    fun `every row of the table`() {
        assertEquals(10, after(PollPolicy.Input(day, IST, r(day, charging = true))))
        assertEquals(10, after(PollPolicy.Input(night, IST, r(night, charging = true)))) // charging beats night
        assertEquals(30, after(PollPolicy.Input(day, IST, r(day, plugged = true))))
        assertEquals(30, after(PollPolicy.Input(day, IST, r(day))))
        assertEquals(30, after(PollPolicy.Input(day, IST, null)))
        assertEquals(60, after(PollPolicy.Input(night, IST, r(night))))
        assertEquals(60, after(PollPolicy.Input(night, IST, r(night, plugged = true))))
        assertEquals(120, after(PollPolicy.Input(day, IST, r(day, aux = 12.1))))
        assertEquals(120, after(PollPolicy.Input(night, IST, r(night, aux = 12.1))))
        assertEquals(10, after(PollPolicy.Input(day, IST, r(day, charging = true, aux = 11.9))))
    }

    @Test
    fun `night is local midnight to six`() {
        assertTrue(PollPolicy.isNight(ist(2026, 12, 23, 0), IST))
        assertTrue(PollPolicy.isNight(ist(2026, 12, 23, 5, 59), IST))
        assertTrue(!PollPolicy.isNight(ist(2026, 12, 23, 6), IST))
        assertTrue(!PollPolicy.isNight(ist(2026, 12, 23, 23, 59), IST))
    }

    @Test
    fun `login blocked waits until the block ends, paused never polls`() {
        val until = day + 6 * H
        assertEquals(6 * 60 + 1, after(PollPolicy.Input(day, IST, r(day, charging = true), loginBlockedUntil = until)))
        assertEquals(10, after(PollPolicy.Input(day, IST, r(day, charging = true), loginBlockedUntil = day - 1)))
        assertIs<PollPolicy.Decision.Paused>(PollPolicy.next(PollPolicy.Input(day, IST, r(day), paused = true)))
    }

    @Test
    fun `nearly full polls at the end of the countdown, failures back off, stale readings mean parked`() {
        assertEquals(6, after(PollPolicy.Input(day, IST, r(day, charging = true, remaining = 4))))
        assertEquals(5, after(PollPolicy.Input(day, IST, r(day, charging = true, remaining = 1))))
        assertEquals(60, after(PollPolicy.Input(day, IST, r(day), consecutiveFailures = 3)))
        assertEquals(30, after(PollPolicy.Input(day, IST, r(day), consecutiveFailures = 2)))
        assertEquals(30, after(PollPolicy.Input(day, IST, r(day - 4 * H, charging = true))))
    }
}

class AlertRulesTest {
    private val now = ist(2026, 12, 23, 14)
    private val all = AlertSettings()
    private val open = ChargeSession(id = 1, startAt = now, startSoc = 34.0, endSoc = 34.0, capacityKwh = 38.0, lastReadingAt = now, peakPowerKw = 3.2)
    private val closed = open.copy(endAt = now + 6 * H + 10 * 60_000, endSoc = 80.0, kwhAdded = 17.48, open = false)

    @Test
    fun `charging started and stopped fire once per transition`() {
        val started = AlertRules.evaluate(listOf(ChargeLedger.Event.Opened(open)), null, null, AlertMemory(), all, now)
        assertEquals(listOf(AlertType.CHARGING_STARTED), started.alerts.map { it.type })
        assertEquals("Charging started at 34% (3.2 kW)", started.alerts.single().text)

        val updates = AlertRules.evaluate(listOf(ChargeLedger.Event.Updated(open)), null, null, started.memory, all, now)
        assertTrue(updates.alerts.isEmpty())
        val resumed = AlertRules.evaluate(listOf(ChargeLedger.Event.Resumed(open)), null, null, started.memory, all, now)
        assertTrue(resumed.alerts.isEmpty())

        val stopped = AlertRules.evaluate(listOf(ChargeLedger.Event.Closed(closed)), null, null, started.memory, all, now)
        assertEquals("Charging finished", stopped.alerts.single().title)
        assertEquals("Charged 34% → 80% (+17.5 kWh) in 6 h 10 m", stopped.alerts.single().text)
    }

    @Test
    fun `a charge that stops short while still plugged in says so`() {
        val plugged = CarReading(polledAt = now, isPluggedIn = true, isCharging = false, soc = 80.0)
        val early = AlertRules.evaluate(listOf(ChargeLedger.Event.Closed(closed)), plugged, null, AlertMemory(), all, now).alerts.single()
        assertEquals("Charging stopped", early.title)
        assertEquals("Stopped at 80% while still plugged in. Charged 34% → 80% (+17.5 kWh) in 6 h 10 m.", early.text)
        // Full, unplugged, or a reading that shows a new charge running: the ordinary message.
        val full = closed.copy(endSoc = 100.0)
        assertEquals("Charging finished", AlertRules.evaluate(listOf(ChargeLedger.Event.Closed(full)), plugged.copy(soc = 100.0), null, AlertMemory(), all, now).alerts.single().title)
        assertEquals("Charging finished", AlertRules.evaluate(listOf(ChargeLedger.Event.Closed(closed)), plugged.copy(isPluggedIn = false), null, AlertMemory(), all, now).alerts.single().title)
        assertEquals(
            "Charging finished",
            AlertRules.evaluate(listOf(ChargeLedger.Event.Closed(closed)), plugged.copy(isCharging = true), null, AlertMemory(), all, now)
                .alerts.first { it.type == AlertType.CHARGING_STOPPED }.title,
        )
    }

    @Test
    fun `12 V low alert is rate limited to once a day and skipped while charging`() {
        val low = CarReading(polledAt = now, auxVoltage = 11.8, isCharging = false)
        val first = AlertRules.evaluate(emptyList(), low, null, AlertMemory(), all, now)
        assertEquals(listOf(AlertType.LOW_12V), first.alerts.map { it.type })
        val again = AlertRules.evaluate(emptyList(), low, null, first.memory, all, now + 23 * H)
        assertTrue(again.alerts.isEmpty())
        val nextDay = AlertRules.evaluate(emptyList(), low, null, first.memory, all, now + 24 * H)
        assertEquals(1, nextDay.alerts.size)
        val charging = AlertRules.evaluate(emptyList(), low.copy(isCharging = true), null, AlertMemory(), all, now)
        assertTrue(charging.alerts.isEmpty())
        val fine = AlertRules.evaluate(emptyList(), low.copy(auxVoltage = 12.1), null, AlertMemory(), all, now)
        assertTrue(fine.alerts.isEmpty())
    }

    @Test
    fun `a login problem is shown once until it clears`() {
        val first = AlertRules.evaluate(emptyList(), null, "Login rejected", AlertMemory(), all, now)
        assertEquals(1, first.alerts.size)
        val same = AlertRules.evaluate(emptyList(), null, "Login rejected", first.memory, all, now + H)
        assertTrue(same.alerts.isEmpty())
        val cleared = AlertRules.evaluate(emptyList(), CarReading(polledAt = now), null, same.memory, all, now + 7 * H)
        assertNull(cleared.memory.loginProblemShown)
        val back = AlertRules.evaluate(emptyList(), null, "Login rejected", cleared.memory, all, now + 8 * H)
        assertEquals(1, back.alerts.size)
    }

    @Test
    fun `switched-off alerts are not shown`() {
        val off = AlertSettings(chargingStarted = false)
        val r = AlertRules.evaluate(listOf(ChargeLedger.Event.Opened(open)), null, null, AlertMemory(), off, now)
        assertTrue(r.alerts.isEmpty())
    }
}
