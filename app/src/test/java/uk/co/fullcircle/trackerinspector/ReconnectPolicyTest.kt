package uk.co.fullcircle.trackerinspector

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectPolicyTest {
    @Test fun connectionBackoffIsBounded() {
        assertEquals(listOf(5000L,10000L,20000L,40000L,60000L,60000L),
            (1..6).map { ReconnectPolicy.connectionDelayMs(it) })
        assertEquals(5000L,ReconnectPolicy.connectionDelayMs(0))
    }
    @Test fun foregroundDiscoveryNeverSlowsDown() {
        (0..8).forEach { assertEquals(8000L,ReconnectPolicy.scanGapMs(false,it)) }
    }
    @Test fun backgroundDiscoveryBackoffIsBoundedAndResets() {
        assertEquals(listOf(8000L,15000L,30000L,60000L,60000L), 
            (0..4).map { ReconnectPolicy.scanGapMs(true,it) })
        assertEquals(8000L,ReconnectPolicy.scanGapMs(true,0))
    }
}
