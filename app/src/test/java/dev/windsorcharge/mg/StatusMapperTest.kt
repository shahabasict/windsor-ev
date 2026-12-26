package dev.windsorcharge.mg

import dev.windsorcharge.core.ChargeKind
import dev.windsorcharge.core.ChargeSession
import dev.windsorcharge.export.CsvExport
import io.windsor.telematics.ChargeStatus
import io.windsor.telematics.MgReading
import io.windsor.telematics.MgServer
import io.windsor.telematics.Status
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusMapperTest {
    private fun charge(charging: Boolean, volts: Double, amps: Double) = ChargeStatus(
        isCharging = charging, isPluggedIn = true, chargingType = 1, soc = 54.3, rangeKm = 210.0,
        chargingVoltage = volts, chargingCurrent = amps, batteryEnergyKwh = 20.1, odometerKm = 12480.5,
        distanceSinceLastChargeKm = 88.2, powerUsageSinceLastChargeKwh = 13.1, totalBatteryCapacityKwh = 37.3,
        startTime = 1_798_200_000, endTime = 1_798_100_000, chargeTimeRemainingMin = 95, statusTime = 1_798_202_000,
    )

    @Test
    fun `maps status and charging frames`() {
        val status = Status(statusTime = 1_798_202_001, fuelLevel = 54, rangeKm = 209.0, odometerKm = 12480.5, auxBatteryVoltage = 12.4,
            charge = charge(true, 400.0, 8.0))
        val r = StatusMapper.toReading(MgReading(status, MgServer.NEW), 1_798_202_100_000)
        assertEquals(54.3, r.soc!!, 1e-9) // the charging frame's decimal SoC wins
        assertEquals(209.0, r.rangeKm!!, 1e-9)
        assertEquals(3.2, r.powerKw!!, 1e-9)
        assertEquals(true, r.isCharging)
        assertEquals(95, r.chargeRemainingMin)
        assertEquals(37.3, r.capacityKwh!!, 1e-9)
        assertEquals(88.2, r.kmSinceLastCharge!!, 1e-9)
        assertEquals(1_798_200_000_000L, r.chargeStartAt)
        assertEquals(1_798_202_001_000L, r.carTime)
        assertEquals("mg", r.source)
        assertEquals("new", r.server)
    }

    @Test
    fun `no charging frame leaves charging unknown, idle current is no power`() {
        val r = StatusMapper.toReading(MgReading(Status(fuelLevel = 80), MgServer.OLD), 0)
        assertEquals(80.0, r.soc!!, 1e-9)
        assertNull(r.isCharging)
        assertNull(r.powerKw)
        assertEquals("old", r.server)
        assertEquals(0.0, StatusMapper.powerKw(charge(false, 400.0, 2.0)), 1e-9)
        assertEquals(0.0, StatusMapper.powerKw(charge(true, 400.0, -1.0)), 1e-9)
    }

    @Test
    fun `csv has a header and one row per session`() {
        val s = ChargeSession(id = 1, startAt = 0, endAt = 3_600_000, startSoc = 20.0, endSoc = 80.0, capacityKwh = 38.0,
            kwhAdded = 22.8, kind = ChargeKind.FAST, kmSincePrevCharge = 150.0, kwhSincePrevCharge = 25.0, lastReadingAt = 0, open = false)
        val csv = CsvExport.sessions(listOf(s), ZoneId.of("Asia/Kolkata")).trim().lines()
        assertEquals(2, csv.size)
        assertTrue(csv[0].startsWith("start,end,duration_min"))
        assertTrue(csv[1], csv[1].startsWith("1970-01-01 05:30,1970-01-01 06:30,60,20.0,80.0,60.0,22.80"))
        assertTrue(csv[1].contains(",FAST,"))
        assertTrue(csv[1].contains(",6.00,"))
    }
}
