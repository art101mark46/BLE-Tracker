package uk.co.fullcircle.trackerinspector

internal object ReconnectPolicy {
    // A first failure gets a quick retry; repeated failures never exceed a minute.
    fun connectionDelayMs(failures: Int): Long = when(failures.coerceAtLeast(1)) {
        1 -> 5_000L; 2 -> 10_000L; 3 -> 20_000L; 4 -> 40_000L; else -> 60_000L
    }
    // Foreground search stays responsive. Background searches for an absent device
    // retain long scan windows but progressively spend less time scanning.
    fun scanGapMs(background: Boolean, idleWindows: Int): Long =
        if(!background || idleWindows <= 0) 8_000L else when(idleWindows) {
            1 -> 15_000L; 2 -> 30_000L; else -> 60_000L
        }
}
