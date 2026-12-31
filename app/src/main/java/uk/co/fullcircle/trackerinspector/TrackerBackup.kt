package uk.co.fullcircle.trackerinspector

import org.json.JSONArray
import org.json.JSONObject

internal object TrackerBackup {
    const val MAX_BYTES = 256 * 1024
    const val MAX_TAGS = 100
    data class Data(val tags:List<TrackerService.Tag>, val appearance:String, val compact:Boolean,
        val resumeAfterBoot:Boolean, val rangeSound:String?, val rangeSoundMs:Int=ProximityPolicy.DEFAULT_SOUND_MS)

    // Only local system ringtone references are portable enough to attempt restoring.
    fun sound(value:String?):String? = value?.takeIf {
        it.length<=2048 && (it.startsWith("content://media/") || it.startsWith("content://settings/"))
    }
    fun encode(data:Data):String {
        require(data.tags.size<=MAX_TAGS)
        return JSONObject().apply {
            put("format","BLE-Tracker"); put("version",2)
            put("appearance",data.appearance); put("compact",data.compact)
            put("rangeSoundMs",ProximityPolicy.soundDuration(data.rangeSoundMs)); put("resumeAfterBoot",data.resumeAfterBoot); put("rangeSound",sound(data.rangeSound) ?: JSONObject.NULL)
            put("trackers",JSONArray().apply { data.tags.forEach { t ->
                put(JSONObject().apply {
                    put("id",t.id); put("advertisedName",t.advertisedName); put("address",t.address)
                    put("name",t.name); put("icon",t.icon); put("phoneFinder",t.phoneFinder)
                    put("soundUri",sound(t.soundUri) ?: JSONObject.NULL); put("vibrate",t.vibrate)
                    put("alarmSeconds",t.alarmSeconds); put("separationAlert",t.separationAlert)
                    put("separationSeconds",t.separationSeconds); put("lowBatteryWarnings",t.lowBatteryWarnings)
                })
            } })
        }.toString(2)
    }
    fun decode(raw:String):Data {
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_BYTES) { "Backup is too large" }
        val root=JSONObject(raw)
        require(root.getString("format")=="BLE-Tracker" && root.getInt("version") in 1..2) { "Unsupported backup format" }
        val appearance=root.getString("appearance")
        require(appearance in listOf("system","light","dark"))
        val arr=root.getJSONArray("trackers")
        require(arr.length()<=MAX_TAGS) { "Too many trackers" }
        val ids=mutableSetOf<String>()
        val tags=(0 until arr.length()).map { i ->
            val o=arr.getJSONObject(i)
            val id=o.getString("id"); val addr=o.getString("address")
            val advertised=o.getString("advertisedName"); val name=o.getString("name")
            require(TrackerIdentity.addressValid(addr) && TrackerIdentity.idValid(id,addr) && ids.add(id)) { "Invalid or duplicate tracker identity" }
            require(advertised.startsWith("GIF") && advertised.length<=128 && name.isNotBlank() && name.length<=60)
            val alarm=o.getInt("alarmSeconds"); val delay=o.getInt("separationSeconds")
            require(alarm in ProximityPolicy.alarmDurations && delay in listOf(15,30,60,120,300))
            TrackerService.Tag(id,advertised,addr,name,phoneFinder=o.getBoolean("phoneFinder"),
                soundUri=sound(o.optString("soundUri")),vibrate=o.getBoolean("vibrate"),alarmSeconds=alarm,
                separationAlert=o.getBoolean("separationAlert"),separationSeconds=delay,
                lowBatteryWarnings=o.getBoolean("lowBatteryWarnings"),icon=TrackerPresentation.icon(o.getString("icon")).id)
        }
        return Data(tags,appearance,root.getBoolean("compact"),root.getBoolean("resumeAfterBoot"),sound(root.optString("rangeSound")),ProximityPolicy.soundDuration(root.optInt("rangeSoundMs",ProximityPolicy.DEFAULT_SOUND_MS)))
    }
}
