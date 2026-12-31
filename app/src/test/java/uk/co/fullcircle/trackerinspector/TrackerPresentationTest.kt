package uk.co.fullcircle.trackerinspector

import org.junit.Assert.*
import org.junit.Test

class TrackerPresentationTest {
    @Test fun reorderPreservesEveryIdentity() {
        val ids=listOf("a","b","c")
        assertEquals(listOf("b","a","c"),TrackerPresentation.move(ids,"a",1))
        assertEquals(listOf("a","c","b"),TrackerPresentation.move(ids,"c",-1))
        assertEquals(ids,TrackerPresentation.move(ids,"a",-1))
        assertEquals(ids,TrackerPresentation.move(ids,"missing",1))
    }
    @Test fun iconFallbackAndThemeMigration() {
        assertEquals("keys",TrackerPresentation.icon("keys").id)
        assertEquals("tag",TrackerPresentation.icon("unknown").id)
        assertEquals("system",TrackerPresentation.appearance(null,null))
        assertEquals("dark",TrackerPresentation.appearance(null,true))
        assertEquals("light",TrackerPresentation.appearance(null,false))
        assertEquals("system",TrackerPresentation.appearance("system",true))
    }
}
