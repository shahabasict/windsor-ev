package dev.windsorcharge.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MIN = 60_000L
private const val CAP = 38.0
private const val T0 = 1_798_200_000_000L

/** Runs readings through the ledger like the app does, keeping every session it produced. */
private class Harness(private val capacity: Double = CAP) {
    var state = ChargeLedger.State()
    val sessions = linkedMapOf<Long, ChargeSession>()
    val events = mutableListOf<ChargeLedger.Event>()
    private var nextId = 1L

    fun feed(r: CarReading): List<ChargeLedger.Event> {
        val result = ChargeLedger.observe(state, r, capacity)
        for (e in result.events) {
            val s = if (e.session.id == 0L) e.session.copy(id = nextId++) else e.session
            sessions[s.id] = s
        }
        // Like the app: the next state is reloaded from what was stored.
        state = ChargeLedger.State(
            open = sessions.values.lastOrNull { it.open },
            lastClosed = sessions.values.lastOrNull { !it.open },
            previous = result.state.previous,
        )
        events += result.events
        return result.events
    }

    fun closed() = sessions.values.filter { !it.open }
}

private fun reading(
    min: Long,
    soc: Double?,
    charging: Boolean? = false,
    plugged: Boolean? = charging,
    kw: Double? = if (charging == true) 3.2 else 0.0,
    odo: Double? = 10_000.0,
    kmSince: Double? = null,
    kwhSince: Double? = null,
    aux: Double? = 12.6,
    startAt: Long? = null,
    endAt: Long? = null,
) = CarReading(
    polledAt = T0 + min * MIN,
    soc = soc,
    odometerKm = odo,
    auxVoltage = aux,
    isPluggedIn = plugged,
    isCharging = charging,
    powerKw = kw,
    kmSinceLastCharge = kmSince,
    kwhSinceLastCharge = kwhSince,
    chargeStartAt = startAt,
    chargeEndAt = endAt,
)

/** A home charge from [from] to [to] % at [kw], read every 10 minutes from minute [startMin]. */
private fun Harness.homeCharge(startMin: Long, from: Double, to: Double, kw: Double = 3.2): Long {
    var m = startMin
    var soc = from
    val perStep = kw * 10 / 60.0 / CAP * 100
    while (soc < to) {
        feed(reading(m, soc, charging = true, kw = kw))
        soc = minOf(to, soc + perStep)
        m += 10
    }
    feed(reading(m, to, charging = true, kw = kw))
    return m + 10
}

class ChargeLedgerTest {

    @Test
    fun `normal home charge is one slow session with kWh from the SoC swing`() {
        val h = Harness()
        h.feed(reading(0, 21.0))
        val end = h.homeCharge(10, 21.0, 100.0)
        h.feed(reading(end, 100.0, charging = false, plugged = true))
        val s = h.closed().single()
        assertEquals(21.0, s.startSoc)
        assertEquals(100.0, s.endSoc)
        assertEquals(ChargeLedger.round2(0.79 * CAP), s.kwhAdded)
        assertEquals(ChargeKind.SLOW, s.kind)
        assertFalse(s.gapFlag)
        assertEquals(3.2, s.peakPowerKw)
        assertTrue(s.avgPowerKw!! in 2.5..3.5, "avg ${s.avgPowerKw}")
        assertEquals(listOf("Opened", "Closed"), h.events.map { it::class.simpleName }.filter { it != "Updated" })
    }

    @Test
    fun `missed readings while charging keep one session and set the gap flag`() {
        val h = Harness()
        h.feed(reading(0, 21.0))
        h.feed(reading(10, 21.0, charging = true))
        h.feed(reading(20, 22.4, charging = true))
        h.feed(reading(200, 60.0, charging = true)) // a 3 h gap, still charging
        h.feed(reading(210, 61.4, charging = true))
        h.feed(reading(500, 100.0, charging = true))
        h.feed(reading(510, 100.0, charging = false, plugged = true))
        val s = h.closed().single()
        assertTrue(s.gapFlag)
        assertEquals(ChargeLedger.round2(0.79 * CAP), s.kwhAdded)
    }

    @Test
    fun `a charge that ended while the phone slept closes with that reading's SoC`() {
        val h = Harness()
        h.feed(reading(0, 40.0))
        h.feed(reading(10, 40.0, charging = true))
        h.feed(reading(20, 41.4, charging = true))
        h.feed(reading(320, 92.0, charging = false, plugged = false)) // 5 h later
        val s = h.closed().single()
        assertEquals(92.0, s.endSoc)
        assertEquals(ChargeLedger.round2(0.52 * CAP), s.kwhAdded)
        assertEquals(T0 + 320 * MIN, s.endAt)
        assertTrue(s.gapFlag)
    }

    @Test
    fun `the car's own end time is used when it is plausible`() {
        val h = Harness()
        h.feed(reading(0, 40.0))
        h.feed(reading(10, 40.0, charging = true))
        h.feed(reading(20, 41.4, charging = true))
        val carEnd = T0 + 200 * MIN
        h.feed(reading(320, 80.0, charging = false, plugged = true, endAt = carEnd))
        assertEquals(carEnd, h.closed().single().endAt)
    }

    @Test
    fun `a stop and restart within 20 minutes at the same SoC is resumed, not two sessions`() {
        val h = Harness()
        h.feed(reading(0, 30.0))
        h.feed(reading(10, 30.0, charging = true))
        h.feed(reading(20, 31.4, charging = true))
        h.feed(reading(30, 31.4, charging = false, plugged = true))
        val events = h.feed(reading(45, 31.4, charging = true))
        assertTrue(events.single() is ChargeLedger.Event.Resumed)
        h.feed(reading(55, 32.8, charging = true))
        h.feed(reading(65, 32.8, charging = false, plugged = true))
        val s = h.closed().single()
        assertEquals(30.0, s.startSoc)
        assertEquals(32.8, s.endSoc)
        assertEquals(1, h.sessions.size)
    }

    @Test
    fun `a restart after driving or after 20 minutes is a new session`() {
        val h = Harness()
        h.feed(reading(0, 30.0))
        h.feed(reading(10, 30.0, charging = true))
        h.feed(reading(20, 31.4, charging = true))
        h.feed(reading(30, 31.4, charging = false))
        h.feed(reading(70, 31.4, charging = true)) // 40 min later
        h.feed(reading(80, 32.8, charging = false))
        assertEquals(2, h.closed().size)

        val g = Harness()
        g.feed(reading(0, 30.0))
        g.feed(reading(10, 30.0, charging = true))
        g.feed(reading(20, 31.4, charging = true))
        g.feed(reading(30, 31.4, charging = false))
        g.feed(reading(40, 30.0, charging = true, odo = 10_005.0)) // moved 5 km
        g.feed(reading(50, 31.4, charging = false, odo = 10_005.0))
        assertEquals(2, g.closed().size)
    }

    @Test
    fun `one 11 kW spike in a 3 kW session is slow, a 45 kW session is fast, no power at all is unknown`() {
        val h = Harness()
        h.feed(reading(0, 50.0))
        for ((i, kw) in listOf(3.2, 3.2, 11.0, 3.2, 3.2, 3.2).withIndex()) {
            h.feed(reading(10L + i * 10, 50.0 + i * 1.4, charging = true, kw = kw))
        }
        h.feed(reading(80, 58.4, charging = false))
        assertEquals(ChargeKind.SLOW, h.closed().single().kind)
        assertEquals(11.0, h.closed().single().peakPowerKw)

        val f = Harness()
        f.feed(reading(0, 20.0))
        f.feed(reading(10, 20.0, charging = true, kw = 45.0))
        f.feed(reading(20, 40.0, charging = true, kw = 45.0))
        f.feed(reading(30, 60.0, charging = true, kw = 44.0))
        f.feed(reading(40, 78.0, charging = true, kw = 28.0))
        f.feed(reading(50, 80.0, charging = false, plugged = true))
        assertEquals(ChargeKind.FAST, f.closed().single().kind)

        // A short fast charge with only two readings: the average power decides.
        val g = Harness()
        g.feed(reading(0, 20.0))
        g.feed(reading(10, 20.0, charging = true, kw = 45.0))
        g.feed(reading(30, 60.0, charging = true, kw = 45.0))
        g.feed(reading(40, 70.0, charging = false))
        assertEquals(ChargeKind.FAST, g.closed().single().kind)

        val u = Harness()
        u.feed(reading(0, null))
        u.feed(reading(10, null, charging = true, kw = null))
        u.feed(reading(20, null, charging = false, kw = null))
        assertEquals(ChargeKind.UNKNOWN, u.closed().single().kind)
    }

    @Test
    fun `implausible SoC values are ignored`() {
        val h = Harness()
        h.feed(reading(0, 50.0))
        assertNull(h.feed(reading(30, -1.0)).firstOrNull())
        assertNull(h.state.previous!!.soc)
        h.feed(reading(60, 255.0))
        assertNull(h.state.previous!!.soc)
        h.feed(reading(90, 50.0))
        h.feed(reading(120, 95.0)) // +45 % in 30 min while parked and not charging
        assertNull(h.state.previous!!.soc)
        assertTrue(h.sessions.isEmpty())
    }

    @Test
    fun `plugged in but never charging makes no session`() {
        val h = Harness()
        for (m in 0L..120L step 30) h.feed(reading(m, 100.0, charging = false, plugged = true))
        assertTrue(h.sessions.isEmpty())
    }

    @Test
    fun `the start is anchored to the last level seen before charging`() {
        val h = Harness()
        h.feed(reading(0, 51.0))
        h.feed(reading(30, 58.0, charging = true)) // the charge started between polls
        h.feed(reading(40, 59.4, charging = true))
        h.feed(reading(50, 60.0, charging = false))
        val s = h.closed().single()
        assertEquals(51.0, s.startSoc)
        assertEquals(T0, s.startAt)
    }

    @Test
    fun `the cycle's mileage is snapshotted from the car's counters when charging starts`() {
        val h = Harness()
        h.feed(reading(0, 60.0, kmSince = 140.0, kwhSince = 22.0))
        // The counters already reset on the first charging reading: the one before holds the cycle.
        h.feed(reading(30, 60.0, charging = true, kmSince = 0.0, kwhSince = 0.0))
        h.feed(reading(40, 61.4, charging = false, kmSince = 0.0, kwhSince = 0.0))
        val first = h.closed().single()
        assertEquals(140.0, first.kmSincePrevCharge)
        assertEquals(22.0, first.kwhSincePrevCharge)

        // Not reset yet: this reading is the newest total.
        h.feed(reading(100, 50.0, kmSince = 60.0, kwhSince = 9.0, odo = 10_060.0))
        h.feed(reading(130, 50.0, charging = true, kmSince = 64.0, kwhSince = 9.6, odo = 10_064.0))
        h.feed(reading(140, 51.4, charging = false, kmSince = 0.0, kwhSince = 0.0, odo = 10_064.0))
        val second = h.closed().last()
        assertEquals(64.0, second.kmSincePrevCharge)
        assertEquals(9.6, second.kwhSincePrevCharge)
        assertEquals(61.4 - 50.0, second.socUsedSincePrevCharge!!, 1e-9)
    }

    @Test
    fun `without a charging status a parked SoC rise opens an inferred session, driving closes it`() {
        val h = Harness()
        h.feed(reading(0, 40.0, charging = null, plugged = null, kw = null))
        h.feed(reading(30, 44.0, charging = null, plugged = null, kw = null))
        val open = h.state.open
        assertNotNull(open)
        assertTrue(open.inferred)
        assertEquals(40.0, open.startSoc)
        h.feed(reading(60, 48.0, charging = null, plugged = null, kw = null))
        h.feed(reading(90, 48.0, charging = null, plugged = null, kw = null)) // unknown: stays open
        assertNotNull(h.state.open)
        h.feed(reading(120, 46.0, charging = null, plugged = null, kw = null, odo = 10_010.0))
        val s = h.closed().single()
        assertEquals(48.0, s.endSoc) // the last charging level, not the post-drive one
        assertEquals(ChargeLedger.round2(0.08 * CAP), s.kwhAdded)
        assertEquals(T0 + 60 * MIN, s.endAt)
    }

    @Test
    fun `a missed unplug followed by a drive and a new charge makes two sessions`() {
        val h = Harness()
        h.feed(reading(0, 40.0))
        h.feed(reading(10, 40.0, charging = true))
        h.feed(reading(20, 41.4, charging = true))
        h.feed(reading(30, 42.8, charging = true)) // last seen charging; the unplug and the drive are never seen
        val events = h.feed(reading(600, 30.0, charging = true, odo = 10_050.0))
        assertEquals(listOf("Closed", "Opened"), events.map { it::class.simpleName })
        h.feed(reading(610, 31.4, charging = true, odo = 10_050.0))
        h.feed(reading(620, 32.8, charging = false, odo = 10_050.0))
        val (first, second) = h.closed()
        assertEquals(42.8, first.endSoc)
        assertEquals(T0 + 30 * MIN, first.endAt)
        assertEquals(ChargeLedger.round2(0.028 * CAP), first.kwhAdded)
        assertEquals(30.0, second.startSoc)
        assertEquals(32.8, second.endSoc)
        assertEquals(10_050.0, second.startOdometerKm)
    }

    @Test
    fun `a lower battery or a later car start time also ends the unseen charge`() {
        val low = Harness()
        low.feed(reading(0, 40.0, odo = null))
        low.feed(reading(10, 40.0, charging = true, odo = null))
        low.feed(reading(20, 60.0, charging = true, odo = null))
        low.feed(reading(500, 45.0, charging = true, odo = null)) // no odometer, but 15 % lower
        low.feed(reading(510, 46.4, charging = false, odo = null))
        assertEquals(listOf(60.0, 46.4), low.closed().map { it.endSoc })

        val later = Harness()
        later.feed(reading(0, 40.0))
        later.feed(reading(10, 40.0, charging = true, startAt = T0 + 5 * MIN))
        later.feed(reading(20, 41.4, charging = true, startAt = T0 + 5 * MIN))
        // Same SoC, same odometer, but the car says this charge began long after: a new charge.
        val events = later.feed(reading(300, 41.4, charging = true, startAt = T0 + 290 * MIN, endAt = T0 + 25 * MIN))
        assertEquals(listOf("Closed", "Opened"), events.map { it::class.simpleName })
        val first = later.closed().single()
        assertEquals(T0 + 25 * MIN, first.endAt) // the car's own end time for the earlier charge
        assertEquals(T0 + 290 * MIN, later.state.open!!.startAt)
    }

    @Test
    fun `one long charge with the car's start time is never split`() {
        val h = Harness()
        h.feed(reading(0, 30.0))
        val start = T0 + 5 * MIN
        var soc = 30.0
        for (m in 10L..400L step 10) {
            h.feed(reading(m, soc, charging = true, startAt = start, endAt = T0 - 1000 * MIN))
            soc += 1.4
        }
        h.feed(reading(410, soc, charging = false))
        assertEquals(1, h.closed().size)
        assertEquals(1, h.sessions.size)
    }

    @Test
    fun `capacity prefers the override, then the car, then the default`() {
        assertEquals(52.9, ChargeLedger.effectiveCapacity(52.9, 37.3))
        assertEquals(37.3, ChargeLedger.effectiveCapacity(null, 37.3))
        assertEquals(38.0, ChargeLedger.effectiveCapacity(null, null))
        assertEquals(38.0, ChargeLedger.effectiveCapacity(0.0, 2.0))
    }

    @Test
    fun `the demo scenario produces a slow and a fast session per loop`() {
        val demo = DemoScenario(T0)
        val h = Harness()
        repeat(demo.stepsPerLoop * 2) { h.feed(demo.reading(it)) }
        val closed = h.closed()
        assertEquals(4, closed.size, closed.joinToString("\n"))
        assertEquals(listOf(ChargeKind.SLOW, ChargeKind.FAST, ChargeKind.SLOW, ChargeKind.FAST), closed.map { it.kind })
        val slow = closed[0]
        assertEquals(100.0, slow.endSoc)
        assertTrue(slow.durationMs!! in 6 * 3_600_000L..9 * 3_600_000L, "slow took ${slow.durationMs}")
        assertTrue(slow.startSoc!! in 40.0..45.0, "slow started at ${slow.startSoc}")
        val fast = closed[1]
        assertTrue(fast.startSoc!! in 15.0..25.0, "fast started at ${fast.startSoc}")
        assertEquals(80.0, fast.endSoc)
        assertTrue(fast.durationMs!! >= 25 * MIN, "fast took ${fast.durationMs}")
        assertTrue(fast.durationMs!! <= 70 * MIN, "fast took ${fast.durationMs}")
        assertTrue(closed[2].kmSincePrevCharge!! > 0)
        assertTrue(demo.reading(demo.stepsPerLoop).polledAt > demo.reading(demo.stepsPerLoop - 1).polledAt)
    }
}
