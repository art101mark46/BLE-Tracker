package uk.co.fullcircle.trackerinspector
import org.junit.Assert.*
import org.junit.Test

class TrackerIdentityTest {
    private val address="5B:D6:65:1A:B7:6E"
    @Test fun stableCandidateSurvivesNewAddress() {
        val data=byteArrayOf(0x6E,0xB7.toByte(),0x1A,0x65,0xD6.toByte(),0x5B,0,0,0,0,0)
        assertEquals("gif:0105:6EB71A65D65B",TrackerIdentity.candidate("GIF8612/OB",true,true,data,address))
        assertEquals(TrackerIdentity.candidate("GIF8612/OB",true,true,data,address),
            TrackerIdentity.candidate("GIF8612/OB",true,true,data,"12:34:56:78:9A:BC"))
    }
    @Test fun fallbackAndFilters() {
        assertEquals("address:"+address,TrackerIdentity.candidate("GIF8612/OB",true,true,byteArrayOf(1),address))
        assertNull(TrackerIdentity.candidate("other",true,true,null,address))
        assertNull(TrackerIdentity.candidate("GIF8612/OB",false,true,null,address))
        assertNull(TrackerIdentity.candidate("GIF8612/OB",true,false,null,address))
        assertFalse(TrackerIdentity.idValid("address:12:34:56:78:9A:BC",address))
    }
    @Test fun freshMatching() {
        assertTrue(TrackerIdentity.fresh(25000,"GIF8612/OB","GIF8612/OB"))
        assertFalse(TrackerIdentity.fresh(25001,"GIF8612/OB","GIF8612/OB"))
        assertFalse(TrackerIdentity.fresh(1,"GIF8612/OB","GIFOther"))
        assertFalse(TrackerIdentity.fresh(-1,"GIF8612/OB","GIF8612/OB"))
    }
    @Test fun soundPulsesDoNotOverlap() {
        for(rssi in -127..-1) assertTrue(ProximityPolicy.pulseDuration(rssi.toDouble())<ProximityPolicy.beepInterval(rssi.toDouble()))
    }
}
