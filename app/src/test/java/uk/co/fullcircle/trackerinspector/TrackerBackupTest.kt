package uk.co.fullcircle.trackerinspector
import org.junit.Assert.*
import org.junit.Test

class TrackerBackupTest {
    private val tag=TrackerService.Tag("gif:0105:6EB71A65D65B","GIF8612/OB","5B:D6:65:1A:B7:6E",
        "Keys",battery=100,lastSeen=12345,phoneFinder=true,vibrate=false,icon="keys")
    private val backup=TrackerBackup.Data(listOf(tag),"dark",false,true,"content://media/internal/audio/media/1")
    @Test fun roundTripExcludesLiveState() {
        val restored=TrackerBackup.decode(TrackerBackup.encode(backup))
        assertEquals(backup.copy(tags=listOf(tag.copy(battery=null,lastSeen=0))),restored)
    }
    @Test fun extendedSoundsAndOldBackups() {
        val longer=backup.copy(tags=listOf(tag.copy(alarmSeconds=300)),rangeSoundMs=2000)
        val restored=TrackerBackup.decode(TrackerBackup.encode(longer))
        assertEquals(300,restored.tags.single().alarmSeconds)
        assertEquals(2000,restored.rangeSoundMs)
        val old=org.json.JSONObject(TrackerBackup.encode(backup)).apply { put("version",1); remove("rangeSoundMs") }
        assertEquals(1000,TrackerBackup.decode(old.toString()).rangeSoundMs)
    }
    @Test(expected=IllegalArgumentException::class) fun duplicateRejected() {
        TrackerBackup.decode(TrackerBackup.encode(backup.copy(tags=listOf(tag,tag))))
    }
    @Test(expected=IllegalArgumentException::class) fun invalidIdentityRejected() {
        TrackerBackup.decode(TrackerBackup.encode(backup.copy(tags=listOf(tag.copy(id="fake")))))
    }
    @Test(expected=IllegalArgumentException::class) fun oversizedRejected() {
        TrackerBackup.decode(" ".repeat(TrackerBackup.MAX_BYTES+1))
    }
    @Test fun unsafeSoundIsNotImported() {
        assertNull(TrackerBackup.decode(TrackerBackup.encode(backup.copy(rangeSound="https://example.com/sound"))).rangeSound)
    }
}
