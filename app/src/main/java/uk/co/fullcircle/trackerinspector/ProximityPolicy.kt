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
    fun pulseDuration(value:Double?):Long = (beepInterval(value)-80L).coerceIn(120L,350L)
    fun beepInterval(value:Double?):Long = if(value==null) 1500L else (1500L-strength(value)*12L).coerceIn(300L,1500L)
}
