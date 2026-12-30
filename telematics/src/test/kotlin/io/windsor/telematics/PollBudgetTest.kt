package io.windsor.telematics

import io.windsor.telematics.internal.CHARGE_ATTEMPTS
import io.windsor.telematics.internal.STATUS_ATTEMPTS
import io.windsor.telematics.internal.encodeStatusRequest
import io.windsor.telematics.internal.pollTappedRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** How long the older server is asked for a sleeping car's status, and that a spent budget is final. */
class PollBudgetTest {
    /** A well-formed frame with result 0 and no status yet: "the car hasn't answered". */
    private val pending = encodeStatusRequest("0".repeat(50), "0".repeat(40), "MZ7TEST0000000001", 7, 1_798_202_300)

    @Test
    fun `a sleeping car is asked on one request for the whole budget, never restarted`() = runBlocking {
        val eventIds = mutableListOf<Int>()
        var logins = 0
        val result = pollTappedRequest(
            post = { ev -> eventIds += ev; pending },
            want = { s, _ -> s },
            delayMs = { },
            onInvalidSession = { logins++ },
        )
        assertNull(result)
        assertEquals(STATUS_ATTEMPTS, eventIds.size) // not 2 × the budget
        assertEquals(40, STATUS_ATTEMPTS) // about 60 s at 1.5 s per poll
        assertEquals(1, eventIds.count { it == 0 }) // event 0 only once: the request was not restarted
        assertEquals(0, logins)
    }

    @Test
    fun `the charging read keeps its shorter budget`() = runBlocking {
        var posts = 0
        val result = pollTappedRequest(
            post = { posts++; pending },
            want = { _, c -> c },
            maxAttempts = CHARGE_ATTEMPTS,
            delayMs = { },
            onInvalidSession = { },
        )
        assertNull(result)
        assertEquals(10, posts)
    }
}
