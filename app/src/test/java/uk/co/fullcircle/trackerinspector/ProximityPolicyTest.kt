package uk.co.fullcircle.trackerinspector

import org.junit.Assert.*
import org.junit.Test

class ProximityPolicyTest {
    @Test fun smoothingInitializesAndReducesFluctuation() {
        assertEquals(-80.0,ProximityPolicy.smooth(null,-80),0.001)
        assertEquals(-73.0,ProximityPolicy.smooth(-80.0,-60),0.001)
    }
    @Test fun meterIsBoundedAndBeepRateIncreases() {
        assertEquals(0,ProximityPolicy.strength(-120.0))
        assertEquals(100,ProximityPolicy.strength(-30.0))
        assertTrue(ProximityPolicy.beepInterval(-40.0)<ProximityPolicy.beepInterval(-85.0))
        assertEquals(1500L,ProximityPolicy.beepInterval(null))
    }
    @Test fun invalidReadingsAndTrend() {
        assertFalse(ProximityPolicy.valid(0))
        assertFalse(ProximityPolicy.valid(127))
        assertTrue(ProximityPolicy.valid(-70))
        assertTrue(ProximityPolicy.trend(-75.0,-70.0).startsWith("Warmer"))
        assertTrue(ProximityPolicy.trend(-70.0,-75.0).startsWith("Colder"))
        assertEquals("Signal steady",ProximityPolicy.trend(-70.0,-69.0))
    }
}
