package dev.windsorcharge.sync

import dev.windsorcharge.core.CarReading
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncMessagesTest {
    private val base = CarReading(polledAt = 0, soc = 64.4, source = "mg", server = "new")

    @Test
    fun `a test read says which server answered and whether a charging status came`() {
        assertEquals("Read OK from MG's newer server: 64%, charging status received", SyncMessages.ok(base.copy(isCharging = false)))
        assertEquals(
            "Read OK from MG's older server: 64%, charging status received (charging, 3.2 kW)",
            SyncMessages.ok(base.copy(server = "old", isCharging = true, powerKw = 3.2)),
        )
        assertEquals(
            "Read OK from MG's newer server: 64%, no charging status from MG (charges will be worked out from the battery %)",
            SyncMessages.ok(base),
        )
        assertEquals("Demo step: 64%", SyncMessages.ok(base.copy(source = "fake", server = "fake")))
    }

    @Test
    fun `skipped and failed outcomes pass their message through`() {
        assertEquals("Sync is paused", SyncMessages.describe(SyncOutcome.Skipped("Sync is paused")))
        assertEquals("boom", SyncMessages.describe(SyncOutcome.Failed("boom")))
    }
}
