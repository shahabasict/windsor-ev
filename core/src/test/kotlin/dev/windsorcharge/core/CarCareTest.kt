package dev.windsorcharge.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR

private fun at(d: Int, h: Int, m: Int = 0): Long = LocalDateTime.of(2026, 12, d, h, m).atZone(ZONE).toInstant().toEpochMilli()

class CarCareTest {
    private val all = AlertSettings()

    private fun r(t: Long, soc: Double?, plugged: Boolean? = false, charging: Boolean? = false, aux: Double? = 12.6, remaining: Int? = null, range: Double? = null) =
        CarReading(polledAt = t, soc = soc, isPluggedIn = plugged, isCharging = charging, auxVoltage = aux, chargeRemainingMin = remaining, rangeKm = range)

    private fun types(res: CarCare.Result) = res.alerts.map { it.type }

    @Test
    fun `low battery fires once while parked and re-arms after recovering`() {
        var st = CareState()
        val first = CarCare.evaluate(r(at(1, 10), 14.0, range = 40.0), null, st, all, ZONE)
        assertEquals(listOf(AlertType.LOW_BATTERY), types(first))
        assertEquals("14% while parked and not plugged in (about 40 km left).", first.alerts.single().text)
        st = first.state
        assertTrue(types(CarCare.evaluate(r(at(1, 11), 12.0), null, st, all, ZONE)).isEmpty())
        // Plugged in: no alert, and it re-arms.
        st = CarCare.evaluate(r(at(1, 12), 12.0, plugged = true), null, st, all, ZONE).state
        assertEquals(false, st.lowBatteryAlerted)
        assertEquals(listOf(AlertType.LOW_BATTERY), types(CarCare.evaluate(r(at(2, 10), 13.0), null, st, all, ZONE)))
        // Never while charging or plugged in.
        assertTrue(types(CarCare.evaluate(r(at(1, 10), 10.0, plugged = true), null, CareState(), all, ZONE)).isEmpty())
        // Switched off.
        assertTrue(CarCare.evaluate(r(at(1, 10), 10.0), null, CareState(), AlertSettings(lowBattery = false), ZONE).alerts.isEmpty())
    }

    @Test
    fun `charge soon after a day under 20 percent, at most once a day`() {
        var st = CarCare.evaluate(r(at(1, 10), 18.0), null, CareState(), all, ZONE).state
        assertEquals(at(1, 10), st.lowSince)
        assertNull(CarCare.currentTip(st, null, at(1, 20)))
        val tipped = CarCare.evaluate(r(at(2, 11), 17.0), null, st, all, ZONE)
        assertEquals("Charge soon", tipped.alerts.single { it.type == AlertType.BATTERY_CARE }.title)
        st = tipped.state
        assertTrue(CarCare.evaluate(r(at(2, 15), 17.0), null, st, all, ZONE).alerts.none { it.type == AlertType.BATTERY_CARE })
        // Plugging in clears it.
        st = CarCare.evaluate(r(at(2, 16), 17.0, plugged = true, charging = true), null, st, all, ZONE).state
        assertNull(st.lowSince)
    }

    @Test
    fun `a week without a full charge suggests one`() {
        var st = CarCare.evaluate(r(at(1, 10), 60.0), null, CareState(), all, ZONE).state // starts watching
        assertNull(CarCare.currentTip(st, null, at(7, 10)))
        val tip = CarCare.currentTip(st, null, at(9, 10))
        assertEquals("Time for a full charge", tip?.title)
        // A full charge resets it.
        st = CarCare.evaluate(r(at(9, 11), 100.0, plugged = true), null, st, all, ZONE).state
        assertNull(CarCare.currentTip(st, null, at(15, 10)))
        assertTrue(CarCare.currentTip(st, null, at(17, 12))!!.text.endsWith("Last full: 8 days ago."))
        // Not while charging.
        assertNull(CarCare.currentTip(st, r(at(17, 10), 50.0, plugged = true, charging = true), at(17, 10)))
    }

    @Test
    fun `the 12 V trend needs two weeks and a clear drop to a low level`() {
        var st = CareState()
        repeat(7) { d -> st = CarCare.evaluate(r(at(1 + d, 8), 60.0, aux = 12.6), null, st, all, ZONE).state }
        // A second reading on the same day doesn't count.
        st = CarCare.evaluate(r(at(7, 20), 60.0, aux = 11.0), null, st, all, ZONE).state
        assertEquals(7, st.restingVolts.size)
        var alerts = emptyList<Alert>()
        repeat(7) { d ->
            val res = CarCare.evaluate(r(at(8 + d, 8), 60.0, aux = 12.3), null, st, all, ZONE)
            st = res.state
            alerts = alerts + res.alerts
        }
        val trend = alerts.single { it.type == AlertType.AUX_TREND }
        assertEquals("Its resting voltage fell from 12.6 V to 12.3 V in a week. Worth having it checked before it leaves the car unable to start.", trend.text)
        // Not again within a week.
        assertTrue(CarCare.evaluate(r(at(15, 8), 60.0, aux = 12.3), null, st, all, ZONE).alerts.none { it.type == AlertType.AUX_TREND })
        // A healthy battery, or a small drop, says nothing.
        assertNull(CarCare.trend(List(14) { DayVolts(it.toLong(), 12.6) }))
        assertNull(CarCare.trend(List(7) { DayVolts(it.toLong(), 12.6) } + List(7) { DayVolts(7L + it, 12.5) }))
    }

    @Test
    fun `an overnight charge that ends after the usual departure warns once`() {
        val s = AlertSettings(departureMinute = 8 * 60)
        val open = ChargeSession(id = 1, startAt = at(1, 22), capacityKwh = 38.0, lastReadingAt = at(1, 22))
        val late = CarCare.evaluate(r(at(1, 23), 40.0, plugged = true, charging = true, remaining = 600), open, CareState(), s, ZONE)
        val a = late.alerts.single()
        assertEquals("Charge won't finish by 8:00 AM", a.title)
        // 9 h left until 8:00 of a 10 h charge from 40 %: 40 + 60 × 0.9 = 94 %.
        assertEquals("It needs until 9:00 AM. At 8:00 AM it will be about 94%.", a.text)
        assertTrue(CarCare.evaluate(r(at(1, 23, 10), 41.0, plugged = true, charging = true, remaining = 590), open, late.state, s, ZONE).alerts.isEmpty())
        // In time, in the afternoon, or with no departure set: nothing.
        assertTrue(CarCare.evaluate(r(at(1, 23), 40.0, plugged = true, charging = true, remaining = 300), open, CareState(), s, ZONE).alerts.isEmpty())
        assertTrue(CarCare.evaluate(r(at(1, 14), 40.0, plugged = true, charging = true, remaining = 1200), open, CareState(), s, ZONE).alerts.isEmpty())
        assertTrue(CarCare.evaluate(r(at(1, 23), 40.0, plugged = true, charging = true, remaining = 600), open, CareState(), all, ZONE).alerts.isEmpty())
        // After midnight the departure is the same morning.
        val early = CarCare.evaluate(r(at(2, 2), 40.0, plugged = true, charging = true, remaining = 400), open, CareState(), s, ZONE)
        assertEquals("Charge won't finish by 8:00 AM", early.alerts.single().title)
    }

    @Test
    fun `state round-trips through app_meta strings`() {
        val st = CareState(
            lowBatteryAlerted = true, watchingSince = 1, lastFullAt = 2, lowSince = 3,
            toldDay = mapOf("full" to 20450L, "low" to 20451L),
            restingVolts = listOf(DayVolts(20450, 12.6), DayVolts(20451, 12.55)),
            auxTrendToldAt = 4, byMorningChecked = 5,
        )
        assertEquals(st, CareState.decode(st.encode()))
        assertEquals(CareState(), CareState.decode(emptyMap()))
        assertEquals(CareState.KEYS, st.encode().keys)
    }

    @Test
    fun `estimated range uses your own mileage`() {
        assertEquals(50.0 / 100 * 37.2 * 6.5, CarCare.estimatedRangeKm(50.0, 37.2, 6.5)!!, 1e-9)
        assertNull(CarCare.estimatedRangeKm(null, 37.2, 6.5))
        assertNull(CarCare.estimatedRangeKm(50.0, 37.2, null))
        assertNotNull(CarCare.estimatedRangeKm(0.0, 37.2, 6.5))
    }
}
