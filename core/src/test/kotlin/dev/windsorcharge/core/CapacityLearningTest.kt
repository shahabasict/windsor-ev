package dev.windsorcharge.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CapacityLearningTest {
    @Test
    fun `one reading gives energy over SoC`() {
        assertEquals(37.12, CapacityLearning.sample(59.0, 21.9)!!, 0.01) // a real Windsor 38 reading
        assertEquals(37.3, CapacityLearning.sample(100.0, 37.3)!!, 1e-9)
    }

    @Test
    fun `low SoC, missing or absurd values give no sample`() {
        assertNull(CapacityLearning.sample(15.0, 5.6))
        assertNull(CapacityLearning.sample(null, 20.0))
        assertNull(CapacityLearning.sample(60.0, null))
        assertNull(CapacityLearning.sample(60.0, 0.5))
        assertNull(CapacityLearning.sample(50.0, 100.0)) // 200 kWh: not a car pack
    }

    @Test
    fun `the median of the last samples, once there are three`() {
        var samples = emptyList<Double>()
        samples = CapacityLearning.append(samples, 37.1)
        samples = CapacityLearning.append(samples, 37.3)
        assertNull(CapacityLearning.learned(samples))
        samples = CapacityLearning.append(samples, 45.0) // one odd reading
        assertEquals(37.3, CapacityLearning.learned(samples))
        repeat(10) { samples = CapacityLearning.append(samples, 52.0) }
        assertEquals(8, samples.size)
        assertEquals(52.0, CapacityLearning.learned(samples))
    }

    @Test
    fun `samples round-trip through text`() {
        val text = CapacityLearning.format(listOf(37.123, 37.2))
        assertEquals("37.12,37.2", text)
        assertEquals(listOf(37.12, 37.2), CapacityLearning.parse(text))
        assertEquals(emptyList(), CapacityLearning.parse(null))
        assertEquals(listOf(37.0), CapacityLearning.parse("37.0,x"))
    }
}
