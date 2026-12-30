package dev.windsorcharge.widget

import dev.windsorcharge.core.CarReading
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetStatusTest {
    private val r = CarReading(polledAt = 0, soc = 60.0)

    @Test
    fun `status line says what the car is doing`() {
        assertEquals("Open the app to set up", WidgetUpdater.statusLine(null, demo = false, hasAccount = false))
        assertEquals("No reading yet", WidgetUpdater.statusLine(null, demo = false, hasAccount = true))
        assertEquals(
            "Charging · 3.2 kW · full in 1 h 35 m",
            WidgetUpdater.statusLine(r.copy(isCharging = true, isPluggedIn = true, powerKw = 3.2, chargeRemainingMin = 95), demo = false, hasAccount = true),
        )
        assertEquals("Plugged in", WidgetUpdater.statusLine(r.copy(isCharging = false, isPluggedIn = true), demo = false, hasAccount = true))
        assertEquals("Not plugged in", WidgetUpdater.statusLine(r.copy(isPluggedIn = false), demo = true, hasAccount = false))
        assertEquals("", WidgetUpdater.statusLine(r, demo = false, hasAccount = true))
    }
}
