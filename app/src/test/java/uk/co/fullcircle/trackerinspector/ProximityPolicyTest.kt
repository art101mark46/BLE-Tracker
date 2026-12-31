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
    @Test fun customSoundsHaveFullPlaybackAndFasterCadence() {
        for(ms in ProximityPolicy.soundDurations) {
            assertEquals(ms.toLong(),ProximityPolicy.pulseDuration(-40.0,ms))
            assertTrue(ProximityPolicy.pulseInterval(-40.0,ms)<ProximityPolicy.pulseInterval(-85.0,ms))
            for(rssi in -127..-1) assertTrue(ProximityPolicy.pulseInterval(rssi.toDouble(),ms)>ms)
        }
        assertEquals(1000,ProximityPolicy.soundDuration(-1))
        assertEquals(300,ProximityPolicy.alarmDuration(300))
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
