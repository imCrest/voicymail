package com.sujal.voicymail.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class PickupClocksTest {
    private fun repaired(state: Int, wall: Long, elapsed: Long): Pair<Long, Long> {
        var time = wall
        var uptime = elapsed
        repairPickupClocks(state, wall, elapsed, { time = 100L }, { uptime = 50L })
        return time to uptime
    }

    @Test fun fillsMissingClocks() {
        assertEquals(100L to 50L, repaired(15, 0, 0))
        assertEquals(100L to 50L, repaired(15, -1, -1))
    }

    @Test fun preservesEachValidClock() {
        assertEquals(90L to 50L, repaired(15, 90, 0))
        assertEquals(100L to 40L, repaired(15, 0, 40))
        assertEquals(90L to 40L, repaired(15, 90, 40))
    }

    @Test fun ignoresRingingAndActiveCalls() {
        for (state in listOf(4, 5)) assertEquals(0L to 0L, repaired(state, 0, 0))
    }
}
