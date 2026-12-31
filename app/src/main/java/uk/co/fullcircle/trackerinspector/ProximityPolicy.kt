package uk.co.fullcircle.trackerinspector

internal object ProximityPolicy {
    fun valid(rssi:Int)=rssi in -127..-1
    fun smooth(previous:Double?, rssi:Int):Double = previous?.let { it*0.65+rssi*0.35 } ?: rssi.toDouble()
    fun strength(value:Double):Int = ((value+100.0)*100.0/60.0).toInt().coerceIn(0,100)
    fun label(value:Double):String = when {
        value>=-45 -> "Very strong"
        value>=-60 -> "Strong"
        value>=-75 -> "Fair"
        value>=-90 -> "Weak"
        else -> "Very weak"
    }
    fun trend(previous:Double?, current:Double):String = when {
        previous==null -> "Move slowly to compare signal strength"
        current-previous>=1.5 -> "Warmer · signal increasing"
        previous-current>=1.5 -> "Colder · signal decreasing"
        else -> "Signal steady"
    }
    val soundDurations=listOf(350,500,1000,1500,2000)
    val alarmDurations=listOf(15,30,60,120,180,300)
    const val DEFAULT_SOUND_MS=1000
    const val RANGE_PREVIEW_MS=5000L
    const val PHONE_PREVIEW_MS=20000L
    fun soundDuration(value:Int):Int = value.takeIf { it in soundDurations } ?: DEFAULT_SOUND_MS
    fun alarmDuration(value:Int):Int = value.takeIf { it in alarmDurations } ?: 60
    // Keep the built-in tone fast; custom sounds get their full configured playback
    // window plus a signal-dependent silent gap, never overlapping or restarting early.
    fun pulseDuration(value:Double?,customMs:Int?=null):Long =
        customMs?.let { soundDuration(it).toLong() } ?: (beepInterval(value)-80L).coerceIn(120L,350L)
    fun pulseInterval(value:Double?,customMs:Int?=null):Long =
        if(customMs==null) beepInterval(value) else pulseDuration(value,customMs)+beepInterval(value)-100L
    fun beepInterval(value:Double?):Long = if(value==null) 1500L else (1500L-strength(value)*12L).coerceIn(300L,1500L)
}
