package uk.co.fullcircle.trackerinspector

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.os.*
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri

class TrackerService : Service() {
    private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
    private val service = uuid("ffe0")
    private val notify = uuid("ffe1")
    private val alertService = uuid("1802")
    private val alertLevel = uuid("2a06")
    private val batteryService = uuid("180f")
    private val batteryLevel = uuid("2a19")
    private val cccd = uuid("2902")
    private val main = Handler(Looper.getMainLooper())
    val clock = SimpleDateFormat("HH:mm:ss", Locale.UK)
    val logs = ArrayDeque<String>()

    data class Tag(val id: String, val advertisedName: String, var address: String,
        var name: String, var battery: Int? = null, var lastSeen: Long = 0L,
        var phoneFinder: Boolean = false, var soundUri: String? = null, var vibrate: Boolean = true,
        var alarmSeconds: Int = 60, var separationAlert: Boolean = false, var separationSeconds: Int = 60,
        var lowBatteryWarnings: Boolean = true, var lowBatteryNotified: Boolean = false,
        var icon: String = "tag")
    data class Seen(val id: String, val name: String, val device: BluetoothDevice,
        val rssi: Int, val time: Long)
    class Session(val tag: Tag) {
        var gatt: BluetoothGatt? = null
        var ready = false
        var ringing = false
        var busy = ""
        var requestedAlert = 0
        var timeout: Runnable? = null
        var rssi: Int? = null
        var listener = false
        var presses = 0
        var lastPress = 0L
        var lastButtonEventAt = -10_000L
        var nextRssi = 0L
        var queuedAlert: Int? = null
        var smoothedRssi: Double? = null
        var previousSmoothed: Double? = null
        var lastRssiAt: Long = 0L
        var nextBattery: Long = 0L
    }

    val tags = linkedMapOf<String, Tag>()
    val seen = linkedMapOf<String, Seen>()
    val sessions = linkedMapOf<String, Session>()
    val retry = mutableMapOf<String, Long>()
    private val connectionFailures = mutableMapOf<String, Int>()
    val incompatible = mutableSetOf<String>()
    private var active = false
    var enrolling = false
    var scan: ScanCallback? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanStart = 0L
    private var lastScanStart = -100_000L
    private var nextScan = 0L
    private var bluetoothWasOn = false
    private var callbacks = 0
    private var recoveryProbe = false
    private var idleWindows = 0
    private var idleGap = false
    private var matchedSaved = false
    private var scanProgressAt = 0L
    private var receiverRegistered = false
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED || !active) return
            // Trust the actual adapter state, not the broadcast extras.
            main.removeCallbacks(tick); main.post(tick)
        }
    }
    private var lastRender = 0L
    var statusMessage = ""
    var screenDirty = true
    var paused = false
    private val prefs by lazy { getSharedPreferences("saved_trackers_v1", MODE_PRIVATE) }
    fun now() = SystemClock.elapsedRealtime()
    private fun log(msg: String) {
        if (logs.size >= 600) logs.removeFirst()
        logs.addLast("${clock.format(Date())}  $msg")
    }
    fun message(msg: String) { statusMessage = msg; log(msg); screenDirty = true }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it.toInt() and 255) }
    private fun adapter() = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private fun allowed(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun missing(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            if (!allowed(Manifest.permission.BLUETOOTH_SCAN)) add(Manifest.permission.BLUETOOTH_SCAN)
            if (!allowed(Manifest.permission.BLUETOOTH_CONNECT)) add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (!allowed(Manifest.permission.ACCESS_FINE_LOCATION)) {
            add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    fun bluetoothOn() = try { adapter()?.isEnabled == true } catch (_: Exception) { false }
    fun locationOn(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun loadTags() {
        try {
            val arr = JSONArray(prefs.getString("tags", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val t = Tag(o.getString("id"), o.getString("advertisedName"), o.getString("address"),
                    o.getString("name"), if (o.isNull("battery")) null else o.optInt("battery").takeIf { it in 0..100 },
                    o.optLong("lastSeen"), o.optBoolean("phoneFinder", false),
                    o.optString("soundUri").takeIf { it.isNotBlank() && it != "null" }, o.optBoolean("vibrate", true),
                    ProximityPolicy.alarmDuration(o.optInt("alarmSeconds",60)), o.optBoolean("separationAlert",false),
                    o.optInt("separationSeconds",60).coerceIn(15,300), o.optBoolean("lowBatteryWarnings",true), o.optBoolean("lowBatteryNotified",false),
                    TrackerPresentation.icon(o.optString("icon","tag")).id)
                tags[t.id] = t
            }
        } catch (e: Exception) { log("Saved tracker load error: ${e.message}") }
    }
    fun saveTags() {
        val arr = JSONArray()
        tags.values.forEach { t -> arr.put(JSONObject().apply {
            put("id", t.id); put("advertisedName", t.advertisedName); put("address", t.address)
            put("name", t.name); put("battery", t.battery ?: JSONObject.NULL); put("lastSeen", t.lastSeen)
            put("phoneFinder",t.phoneFinder); put("soundUri",t.soundUri ?: JSONObject.NULL); put("vibrate",t.vibrate)
            put("alarmSeconds",t.alarmSeconds); put("separationAlert",t.separationAlert); put("separationSeconds",t.separationSeconds)
            put("lowBatteryWarnings",t.lowBatteryWarnings); put("lowBatteryNotified",t.lowBatteryNotified); put("icon",t.icon)
        }) }
        prefs.edit().putString("tags", arr.toString()).apply()
    }

    internal fun restoreBackup(data:TrackerBackup.Data) {
        enrolling=false; stopFinding(); stopPhoneSound(); stopScan("backup restore")
        closeAll("backup restore")
        tags.keys.toList().forEach { clearTagNotices(it) }
        tags.clear(); seen.clear(); retry.clear(); connectionFailures.clear(); incompatible.clear()
        data.tags.forEach { tags[it.id]=it }
        prefs.edit().putBoolean("resumeAfterBoot",data.resumeAfterBoot).apply()
        saveTags(); idleWindows=0; idleGap=false; nextScan=now()
        message("Restored "+tags.size+" trackers; waiting for fresh advertisements")
        syncNotification(); observer?.invoke()
    }

    fun moveTracker(id:String,direction:Int) {
        val order=TrackerPresentation.move(tags.keys.toList(),id,direction)
        if(order==tags.keys.toList()) return
        val reordered=order.mapNotNull { key -> tags[key]?.let { key to it } }
        tags.clear(); reordered.forEach { (key,tag) -> tags[key]=tag }
        saveTags(); screenDirty=true
    }

    var observer: (() -> Unit)? = null
        set(value) {
            field=value
            if(value!=null && active) {
                if(idleGap) { nextScan=minOf(nextScan,now()); idleGap=false }
                main.removeCallbacks(tick); main.post(tick)
            }
        }
    private var ringingPhoneId: String? = null
    private var ringtone: Ringtone? = null
    private var soundTimeout: Runnable? = null
    private var lastNotification = ""
    private val binder = LocalBinder()
    inner class LocalBinder : Binder() { fun service() = this@TrackerService }
    override fun onBind(intent: Intent?) = binder
    override fun onCreate() {
        super.onCreate()
        loadTags()
        paused=prefs.getBoolean("paused",false)
        log("BLE-Tracker v1.0.0; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}; local only; saved=${tags.size}")
        try {
            val filter=IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            if(Build.VERSION.SDK_INT>=33) registerReceiver(bluetoothReceiver,filter,Context.RECEIVER_EXPORTED)
            else registerReceiver(bluetoothReceiver,filter)
            receiverRegistered=true
        } catch(e:Exception) { log("Bluetooth state receiver unavailable: ${e.message}; polling fallback") }
        val manager = (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        manager.createNotificationChannel(NotificationChannel("monitor","Tracker connections",NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("warnings","Tracker warnings",NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(NotificationChannel("finder","Find my phone",NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null,null); enableVibration(false)
        })
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (missing().isNotEmpty()) { stopSelf(); return START_NOT_STICKY }

        val notification = monitorNotification()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(41,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(41,notification)
        } catch (e: Exception) { log("Foreground service start failed: ${e.message}"); stopSelf(); return START_NOT_STICKY }
        if (!active) {
            active=true; bluetoothWasOn=bluetoothOn()
            val fromBoot=intent?.action==Intent.ACTION_BOOT_COMPLETED
            nextScan=now()+(if(fromBoot) 4000L else 0L)
            recoveryProbe=fromBoot && bluetoothWasOn
            if(fromBoot) log("Monitoring resumed after phone restart")
            main.removeCallbacks(tick); main.post(tick)
        }
        when(intent?.action) {
            "STOP_SOUND" -> stopPhoneSound()
            "PAUSE" -> setMonitoringPaused(true)
            "RESUME" -> setMonitoringPaused(false)
        }
        return START_STICKY
    }
    override fun onDestroy() {
        active=false; main.removeCallbacks(tick)
        if(receiverRegistered) { try { unregisterReceiver(bluetoothReceiver) } catch (_:Exception) {}; receiverRegistered=false }
        stopFinding(); clearAllSeparations(); stopPhoneSound(); stopScan("service stopped")
        closeAll("service stopped"); saveTags(); observer=null; main.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    private fun serviceAction(action: String, code: Int) = PendingIntent.getService(this,code,
        Intent(this,TrackerService::class.java).setAction(action),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun openApp() = PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun monitorText() = if (paused) "Monitoring paused" else if (!bluetoothOn()) "Bluetooth off · waiting"
        else "${sessions.values.count { it.ready }} of ${tags.size} trackers connected"
    private fun monitorNotification() = Notification.Builder(this,"monitor")
        .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("BLE-Tracker")
        .setContentText(monitorText()).setContentIntent(openApp()).setOngoing(true)
        .setOnlyAlertOnce(true).addAction(Notification.Action.Builder(null, if (paused) "Resume" else "Pause",
            serviceAction(if (paused) "RESUME" else "PAUSE",2)).build()).build()
    private fun syncNotification() {
        val text=monitorText()
        if (text==lastNotification) return
        lastNotification=text
        try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(41,monitorNotification()) }
        catch (e: Exception) { log("Monitor notification: ${e.message}") }
    }
    fun setMonitoringPaused(value: Boolean) {
        paused=value
        prefs.edit().putBoolean("paused",value).apply()
        if (paused) { enrolling=false; stopFinding(); clearAllSeparations(); stopScan("paused"); closeAll("paused"); stopPhoneSound() }
        else { retry.clear(); connectionFailures.clear(); incompatible.clear(); idleWindows=0; idleGap=false; nextScan=now() }
        screenDirty=true; syncNotification(); observer?.invoke()
    }
    fun phoneIsRinging() = ringingPhoneId != null
    fun preview(t: Tag) { if(!phoneIsRinging()) playPhoneSound(t,true) }
    fun stopPhonePreview() { if(!phoneIsRinging() && ringtone!=null) stopPhoneSound() }
    private fun playPhoneSound(t: Tag, preview: Boolean) {
        stopRangeAudio(); stopPhoneSound()
        if (!preview) ringingPhoneId=t.id
        try {
            val uri=t.soundUri?.let { Uri.parse(it) } ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val sound=RingtoneManager.getRingtone(this,uri) ?: RingtoneManager.getRingtone(this,RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            ringtone=sound
            sound?.audioAttributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if(Build.VERSION.SDK_INT>=28) sound?.isLooping=true
            sound?.play()
        } catch(e: Exception) { log("Phone alert sound failed: ${e.message}") }
        if(t.vibrate && !preview) try {
            (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).vibrate(VibrationEffect.createWaveform(longArrayOf(0,400,600),0))
        } catch(e: Exception) { log("Vibration error: ${e.message}") }
        if(!preview) {
            try {
                val n=Notification.Builder(this,"finder").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("Find my phone").setContentText("${t.name} pressed · tap to open")
                    .setContentIntent(openApp()).setOngoing(true).setOnlyAlertOnce(true)
                    .addAction(Notification.Action.Builder(null,"Stop sound",serviceAction("STOP_SOUND",3)).build()).build()
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(42,n)
            } catch(e: Exception) { log("Finder notification failed: ${e.message}") }
        }
        val timeout=Runnable { stopPhoneSound() }; soundTimeout=timeout
        main.postDelayed(timeout,if(preview) ProximityPolicy.PHONE_PREVIEW_MS else t.alarmSeconds*1000L)
        log("${t.name}: ${if(preview) "sound preview" else "phone finder started"}")
        observer?.invoke()
    }
    fun stopPhoneSound() {
        if(ringingPhoneId!=null || ringtone!=null) log("Phone alert/preview stopped")
        soundTimeout?.let { main.removeCallbacks(it) }; soundTimeout=null
        try { ringtone?.stop() } catch (_:Exception) {}
        ringtone=null; ringingPhoneId=null
        try { (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel() } catch (_:Exception) {}
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(42)
        screenDirty=true; observer?.invoke()
    }

    private var findingId: String? = null
    private var proximityBeeps=false
    private var proximityTone: ToneGenerator? = null
    private var rangeRingtone: Ringtone? = null
    private var rangeUri: String? = null
    private val stopRangePulse=Runnable { try { rangeRingtone?.stop() } catch (_:Exception) {} }
    private fun stopRangeAudio() {
        main.removeCallbacks(stopRangePulse)
        try { rangeRingtone?.stop() } catch (_:Exception) {}
        rangeRingtone=null; rangeUri=null
        try { proximityTone?.release() } catch (_:Exception) {}
        proximityTone=null
    }
    fun rangeSound():String? = getSharedPreferences("ui_preferences",MODE_PRIVATE).getString("rangeSound",null)
    fun setRangeSound(uri:String?) {
        stopRangeAudio()
        getSharedPreferences("ui_preferences",MODE_PRIVATE).edit().putString("rangeSound",uri).apply()
    }
    fun rangeDuration():Int = ProximityPolicy.soundDuration(getSharedPreferences("ui_preferences",MODE_PRIVATE).getInt("rangeSoundMs",ProximityPolicy.DEFAULT_SOUND_MS))
    fun setRangeDuration(ms:Int) {
        stopRangeAudio()
        getSharedPreferences("ui_preferences",MODE_PRIVATE).edit().putInt("rangeSoundMs",ProximityPolicy.soundDuration(ms)).apply()
    }
    fun stopRangePreview() { if(findingId==null) stopRangeAudio() }
    fun previewRangeSound() {
        if(!phoneIsRinging() && ringtone==null) try { playRangePulse(ProximityPolicy.RANGE_PREVIEW_MS) } catch(e:Exception) { log("Range sound preview failed: "+e.message) }
    }
    private fun playRangePulse(duration:Long) {
        val uri=rangeSound()
        if(uri!=null) {
            try {
                if(rangeUri!=uri || rangeRingtone==null) {
                    stopRangeAudio()
                    rangeRingtone=RingtoneManager.getRingtone(this,Uri.parse(uri))
                    rangeRingtone?.audioAttributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    if(Build.VERSION.SDK_INT>=28) rangeRingtone?.isLooping=false
                    rangeUri=uri
                }
                val sound=rangeRingtone
                if(sound!=null) {
                    main.removeCallbacks(stopRangePulse); sound.stop(); sound.play()
                    main.postDelayed(stopRangePulse,duration)
                    return
                }
            } catch(e:Exception) { log("Range sound unavailable; using built-in beep") }
        }
        if(proximityTone==null) proximityTone=ToneGenerator(AudioManager.STREAM_MUSIC,55)
        proximityTone?.startTone(ToneGenerator.TONE_PROP_BEEP,80)
    }
    private val separationSince=mutableMapOf<String,Long>()
    private val separationNotified=mutableSetOf<String>()
    private val beepTick=object:Runnable {
        override fun run() {
            val id=findingId ?: return
            if(!proximityBeeps || observer==null) return
            val s=sessions[id]
            val reading=s?.smoothedRssi
            val customMs=if(rangeSound()!=null) rangeDuration() else null
            if(s?.ready==true && reading!=null && now()-s.lastRssiAt<=4000 && !phoneIsRinging() && ringtone==null) {
                try {
                    playRangePulse(ProximityPolicy.pulseDuration(reading,customMs))
                } catch(e:Exception) { log("Proximity tone error: ${e.message}"); setProximityBeeps(false); return }
            }
            main.postDelayed(this,ProximityPolicy.pulseInterval(reading,customMs))
        }
    }
    fun startFinding(id:String) {
        if(id !in tags) return
        stopFinding()
        findingId=id
        sessions[id]?.let { it.smoothedRssi=null; it.previousSmoothed=null; it.lastRssiAt=0; it.nextRssi=now() }
        if(active) { main.removeCallbacks(tick); main.post(tick) }
        log("${tags[id]?.name}: Find Nearby opened")
    }
    fun setProximityBeeps(value:Boolean) {
        proximityBeeps=value && findingId!=null && observer!=null
        main.removeCallbacks(beepTick)
        if(proximityBeeps) main.post(beepTick)
        else stopRangeAudio()
    }
    fun stopFinding() {
        findingId?.let { sessions[it]?.nextRssi=now()+12_000 }
        findingId=null; setProximityBeeps(false)
    }
    private fun warning(t:Tag, kind:String, id:Int, detail:String):Boolean {
        val manager=getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if(!manager.areNotificationsEnabled() || manager.getNotificationChannel("warnings")?.importance==NotificationManager.IMPORTANCE_NONE) return false
        if(Build.VERSION.SDK_INT>=33 && !allowed(Manifest.permission.POST_NOTIFICATIONS)) return false
        try {
            manager.notify(t.id+kind,id,Notification.Builder(this,"warnings")
                .setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle(t.name)
                .setContentText(detail).setStyle(Notification.BigTextStyle().bigText(detail))
                .setContentIntent(openApp()).setAutoCancel(true).build())
            log("${t.name}: $detail")
            return true
        } catch(e:Exception) { log("Warning notification failed: ${e.message}"); return false }
    }
    private fun clearSeparation(id:String) {
        separationSince.remove(id); separationNotified.remove(id)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id+"separation",43)
    }
    private fun clearAllSeparations() {
        (separationSince.keys+separationNotified).toSet().forEach { clearSeparation(it) }
    }
    fun clearTagNotices(id:String) {
        clearSeparation(id)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id+"battery",44)
    }
    private fun checkSeparations() {
        if(paused || !bluetoothOn() || !locationOn() || missing().isNotEmpty()) { clearAllSeparations(); return }
        separationSince.toMap().forEach { (id,start) ->
            val t=tags[id]
            if(t==null || !t.separationAlert || sessions[id]?.ready==true) clearSeparation(id)
            else if(id !in separationNotified && now()-start>=t.separationSeconds*1000L) {
                // Do not repeatedly alert for one loss episode, even if notification permission was denied.
                separationNotified.add(id)
                warning(t,"separation",43,"Tracker disconnected for ${t.separationSeconds} seconds. It may be out of range.")
            }
        }
    }
    private fun checkBattery(t:Tag) {
        val value=t.battery ?: return
        if(value>25 || !t.lowBatteryWarnings) {
            t.lowBatteryNotified=false
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(t.id+"battery",44)
        } else if(value<=20 && !t.lowBatteryNotified) {
            t.lowBatteryNotified=warning(t,"battery",44,"Low tracker battery: $value%.")
        }
    }
    fun updateAlertSettings(t:Tag) {
        if(!t.separationAlert) clearSeparation(t.id)
        if(sessions[t.id]?.ready==true || !t.lowBatteryWarnings) checkBattery(t)
        saveTags()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val on = bluetoothOn()
            if (on != bluetoothWasOn) {
                log("Bluetooth state changed: ${if (on) "ON" else "OFF"}")
                stopScan("Bluetooth state changed"); closeAll("Bluetooth state changed"); clearAllSeparations(); seen.clear()
                retry.clear(); connectionFailures.clear(); idleWindows=0; idleGap=false; recoveryProbe=on; nextScan = now()+4000; bluetoothWasOn=on; screenDirty=true
                if(on) message("Bluetooth restored; restarting discovery after adapter settles")
            }
            if (paused || missing().isNotEmpty() || !on || !locationOn()) {
                if (scan != null) stopScan("Bluetooth or scan unavailable")
                if (!on || missing().isNotEmpty()) closeAll("Bluetooth unavailable")
            } else {
                val wantsScan = enrolling || tags.keys.any { it !in sessions && it !in incompatible }
                if (!wantsScan && scan != null) {
                    stopScan("no missing trackers awaiting discovery"); recoveryProbe=false; idleWindows=0; idleGap=false
                }
                if (scan != null && now()-scanProgressAt >= 10_000) {
                    scanProgressAt=now()
                    log("Scan +${(now()-scanStart)/1000}s: $callbacks advertisements, ${seen.size} recent identities; recovery=$recoveryProbe")
                }
                if (scan != null && recoveryProbe && now()-scanStart >= 20_000) {
                    // A single short probe after Bluetooth ON. Don't continually cut short
                    // ordinary scans: this tracker can be silent for longer than 30s.
                    recoveryProbe=false
                    if(callbacks==0) {
                        stopScan("Bluetooth recovery watchdog: no advertisements")
                        nextScan=now()+2000
                        message("No advertisements after Bluetooth restart; restarting scan automatically")
                    }
                }
                if (scan != null && now()-scanStart >= 90_000) {
                    idleWindows=if(matchedSaved) 0 else (idleWindows+1).coerceAtMost(4)
                    stopScan("scan window complete; will retry if needed")
                    val gap=ReconnectPolicy.scanGapMs(observer==null && !enrolling,idleWindows)
                    nextScan=now()+gap; idleGap=true
                    log("Next discovery window in ${gap/1000}s (empty windows=$idleWindows)")
                }
                if (wantsScan && scan == null && now()>=nextScan && now()-lastScanStart>=8000) startScan()
                if (sessions.values.none { !it.ready }) {
                    val candidate = tags.values.firstOrNull { t ->
                        t.id !in sessions && t.id !in incompatible && now() >= (retry[t.id] ?: 0L) &&
                            seen[t.id]?.let { TrackerIdentity.fresh(now()-it.time,it.name,t.advertisedName) } == true
                    }
                    if (candidate != null) seen[candidate.id]?.let { connect(candidate,it) }
                }
                sessions.values.toList().forEach { s ->
                    if(s.ready && s.busy.isEmpty() && s.queuedAlert==null) {
                        val finding=observer!=null && findingId==s.tag.id
                        if(now()>=s.nextBattery && !finding) readBattery(s)
                        else if(observer!=null && now()>=s.nextRssi) {
                            s.nextRssi=now()+(if(finding) 750L else 12_000L)
                            try { if(s.gatt?.readRemoteRssi()==true) begin(s,"rssi") }
                            catch(e:Exception) { log("RSSI read failed: ${e.message}") }
                        }
                    }
                }
            }
            if ((screenDirty && now()-lastRender >= 1500) || now()-lastRender > 15_000) {
                screenDirty=false; lastRender=now(); observer?.invoke()
            }
            checkSeparations()
            syncNotification()
            val stable=scan==null && (paused || tags.isEmpty() || tags.keys.all { sessions[it]?.ready==true || it in incompatible })
            main.postDelayed(this,if(observer!=null && findingId!=null) 500L else if(observer==null && stable) 5000L else if(observer==null) 2000L else 1000L)
        }
    }
    private fun startScan() {
        lastScanStart=now()
        try {
            val le = adapter()?.bluetoothLeScanner ?: run { nextScan=now()+8000; return }
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) { main.post { if (scan === this) receive(result) } }
                override fun onBatchScanResults(results: MutableList<ScanResult>) { main.post { if (scan === this) results.forEach { receive(it) } } }
                override fun onScanFailed(code: Int) { main.post { if (scan === this) { stopScan("scan failed $code"); nextScan=now()+20_000; message("Scan failed ($code), retrying") } } }
            }
            scan=callback; scanner=le; scanStart=now(); scanProgressAt=scanStart; lastScanStart=scanStart; callbacks=0
            matchedSaved=false; idleGap=false
            val mode=if(observer!=null || enrolling) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED
            le.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(service)).build()),
                ScanSettings.Builder().setScanMode(mode).setLegacy(true).setReportDelay(0).build(),callback)
            log("FFE0 scan started (90s window; mode=${if(mode==ScanSettings.SCAN_MODE_LOW_LATENCY) "fast" else "balanced"}; recovery probe=$recoveryProbe)"); screenDirty=true
        } catch (e: Exception) { stopScan("startScan error: ${e.message}"); nextScan=now()+20_000 }
    }
    fun stopScan(reason: String) {
        val cb = scan ?: return
        scan=null
        try { scanner?.stopScan(cb) } catch (_: Exception) {}
        scanner=null; nextScan=now()+8000; screenDirty=true
        log("Scan stopped: $reason; $callbacks advertisements")
    }
    private fun receive(r: ScanResult) {
        callbacks++
        val rec = r.scanRecord ?: return
        val name = rec.deviceName ?: return
        // Only enroll the tested tracker family. The manufacturer prefix is a candidate
        // stable identifier, not authenticated; do not match by display name alone.
        val id = TrackerIdentity.candidate(name,rec.serviceUuids?.any { it.uuid==service }==true,
            r.isConnectable,rec.getManufacturerSpecificData(0x0105),r.device.address) ?: return
        val old = seen[id]
        if (old != null && old.name != name) {
            log("Identity conflict for $id; ignoring different advertised name")
            return
        }
        val t = tags[id]
        if (t != null && t.advertisedName != name) return
        val current = Seen(id,name,r.device,r.rssi,now())
        seen[id]=current
        if (old==null || old.device.address != r.device.address) {
            log("Detected $name ID=$id address=${r.device.address} RSSI=${r.rssi}")
        }
        if (t != null) {
            matchedSaved=true; idleWindows=0
            val update = t.address != r.device.address || System.currentTimeMillis()-t.lastSeen>30_000
            t.address=r.device.address; t.lastSeen=System.currentTimeMillis()
            if (update) saveTags()
        }
        if (old==null || old.rssi != r.rssi) screenDirty=true
    }

    fun closeAll(reason: String) { sessions.values.toList().forEach { close(it,reason) } }
    fun close(s: Session, reason: String) {
        if (sessions[s.tag.id] !== s) return
        sessions.remove(s.tag.id)
        if(findingId==s.tag.id) stopRangeAudio()
        s.timeout?.let { main.removeCallbacks(it) }; s.timeout=null
        val g=s.gatt; s.gatt=null
        try { g?.disconnect() } catch (_:Exception) {}
        try { g?.close() } catch (_:Exception) {}
        seen.remove(s.tag.id) // require a fresh advertisement before reconnecting
        val intentional=reason in setOf("paused","forgotten","service stopped","Bluetooth state changed","Bluetooth unavailable","not compatible","backup restore")
        if(intentional) {
            retry.remove(s.tag.id); connectionFailures.remove(s.tag.id)
        } else {
            val count=if(s.ready) 1 else ((connectionFailures[s.tag.id] ?: 0)+1).coerceAtMost(5)
            connectionFailures[s.tag.id]=count
            val delay=ReconnectPolicy.connectionDelayMs(count)
            retry[s.tag.id]=now()+delay
            log("${s.tag.name}: retry after ${delay/1000}s (failures=$count)")
        }
        if(intentional) clearSeparation(s.tag.id)
        else if(s.ready && s.tag.separationAlert && bluetoothOn() && !paused && missing().isEmpty()) separationSince.putIfAbsent(s.tag.id,now())
        if (s.ready) { s.tag.lastSeen=System.currentTimeMillis(); saveTags() }
        log("${s.tag.name}: GATT closed ($reason)"); screenDirty=true
    }
    private fun valid(s: Session, g: BluetoothGatt) = active && sessions[s.tag.id] === s && s.gatt === g
    private fun finish(s: Session) {
        s.timeout?.let { main.removeCallbacks(it) }; s.timeout=null; s.busy=""; screenDirty=true
        main.post { if (sessions[s.tag.id]===s && s.busy.isEmpty() && s.queuedAlert!=null) sendQueued(s) }
    }
    private fun begin(s: Session, op: String, duration: Long = 10_000) {
        s.busy=op
        s.timeout?.let { main.removeCallbacks(it) }
        val timeout=Runnable { if (sessions[s.tag.id]===s && s.busy==op) close(s,"$op timeout") }
        s.timeout=timeout; main.postDelayed(timeout,duration); screenDirty=true
    }
    private fun connect(t: Tag,d: Seen) {
        if (t.id in sessions || !active) return
        val s=Session(t); s.rssi=d.rssi; sessions[t.id]=s
        log("${t.name}: connecting to ${d.device.address} from fresh advertisement")
        try {
            s.gatt=d.device.connectGatt(this,false,object: BluetoothGattCallback() {
                override fun onConnectionStateChange(g:BluetoothGatt,st:Int,newState:Int) { main.post {
                    if (!valid(s,g)) return@post
                    log("${t.name}: GATT state=$newState status=$st")
                    if (st==0 && newState==BluetoothProfile.STATE_CONNECTED) {
                        try { if (!g.discoverServices()) close(s,"discovery rejected") }
                        catch(e:Exception) { close(s,"discovery error: ${e.message}") }
                    } else if (newState==BluetoothProfile.STATE_DISCONNECTED || st!=0) close(s,"status $st")
                } }
                override fun onServicesDiscovered(g:BluetoothGatt,st:Int) { main.post {
                    if (!valid(s,g)) return@post
                    if (st!=0) { close(s,"service discovery status $st"); return@post }
                    val al=g.getService(alertService)?.getCharacteristic(alertLevel)
                    val nt=g.getService(service)?.getCharacteristic(notify)
                    g.services.forEach { svc ->
                        log("${t.name}: service ${svc.uuid}")
                        svc.characteristics.forEach { ch -> log("  ${ch.uuid} properties=${ch.properties} descriptors=${ch.descriptors.joinToString { it.uuid.toString() }}") }
                    }
                    if (al==null || al.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE==0 ||
                        nt==null || nt.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY==0) {
                        incompatible.add(t.id); close(s,"not compatible"); message("${t.name}: unsupported services"); return@post
                    }
                    finish(s); s.ready=true; clearSeparation(t.id); connectionFailures.remove(t.id); retry.remove(t.id); s.nextRssi=now()+5000; t.lastSeen=System.currentTimeMillis(); saveTags()
                    message("${t.name} connected"); enableListener(s,g,nt)
                } }
                override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,st:Int) { main.post {
                    if (!valid(s,g) || s.busy!="subscribe" || d.uuid!=cccd || d.characteristic.uuid!=notify) return@post
                    finish(s); s.listener=st==0
                    log("${t.name}: standard CCCD status=$st"); readBattery(s)
                } }
                override fun onCharacteristicWrite(g:BluetoothGatt,ch:BluetoothGattCharacteristic,st:Int) { main.post {
                    if (!valid(s,g) || ch.uuid!=alertLevel || s.busy!="alert") return@post
                    finish(s)
                    if (st==0) { s.ringing=s.requestedAlert!=0; message("${t.name}: ${if(s.ringing) "alert" else "stop alert"} sent (not remotely acknowledged)") }
                    else message("${t.name}: alert write failed ($st)")
                    observer?.invoke()
                } }
                override fun onReadRemoteRssi(g:BluetoothGatt,rssi:Int,st:Int) { main.post {
                    if (!valid(s,g) || s.busy!="rssi") return@post
                    finish(s); if(st==0 && ProximityPolicy.valid(rssi)) {
                        s.rssi=rssi; t.lastSeen=System.currentTimeMillis()
                        s.previousSmoothed=s.smoothedRssi; s.smoothedRssi=ProximityPolicy.smooth(s.smoothedRssi,rssi); s.lastRssiAt=now()
                    }
                    if(findingId==t.id) observer?.invoke()
                } }
                @Suppress("DEPRECATION")
                override fun onCharacteristicRead(g:BluetoothGatt,ch:BluetoothGattCharacteristic,st:Int) {
                    batteryResult(s,g,ch,ch.value?.copyOf() ?: byteArrayOf(),st)
                }
                override fun onCharacteristicRead(g:BluetoothGatt,ch:BluetoothGattCharacteristic,value:ByteArray,st:Int) { batteryResult(s,g,ch,value.copyOf(),st) }
                @Suppress("DEPRECATION")
                override fun onCharacteristicChanged(g:BluetoothGatt,ch:BluetoothGattCharacteristic) { notification(s,g,ch,ch.value?.copyOf() ?: byteArrayOf()) }
                override fun onCharacteristicChanged(g:BluetoothGatt,ch:BluetoothGattCharacteristic,value:ByteArray) { notification(s,g,ch,value.copyOf()) }
            },BluetoothDevice.TRANSPORT_LE)
            if(s.gatt==null) close(s,"no GATT") else begin(s,"connect",25_000)
        } catch(e:Exception) { close(s,"connect error: ${e.message}") }
    }
    @Suppress("DEPRECATION")
    private fun enableListener(s:Session,g:BluetoothGatt,ch:BluetoothGattCharacteristic) {
        try {
            val local=g.setCharacteristicNotification(ch,true)
            val d=ch.getDescriptor(cccd)
            log("${s.tag.name}: local listener=$local; standard CCCD=${d!=null}")
            if(local && d!=null) {
                val value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                val ok=if(Build.VERSION.SDK_INT>=33) g.writeDescriptor(d,value)==BluetoothStatusCodes.SUCCESS
                    else { d.value=value; g.writeDescriptor(d) }
                if(ok) { begin(s,"subscribe"); return }
            } else s.listener=local
        } catch(e:Exception) { log("Listener error: ${e.message}") }
        readBattery(s)
    }
    @Suppress("DEPRECATION")
    private fun readBattery(s:Session) {
        s.nextBattery=now()+30*60_000L
        val g=s.gatt ?: return
        val ch=g.getService(batteryService)?.getCharacteristic(batteryLevel) ?: return
        try { if(g.readCharacteristic(ch)) begin(s,"battery") }
        catch(e:Exception) { log("Battery read error: ${e.message}") }
    }
    private fun batteryResult(s:Session,g:BluetoothGatt,ch:BluetoothGattCharacteristic,value:ByteArray,st:Int) { main.post {
        if(!valid(s,g) || ch.uuid!=batteryLevel || s.busy!="battery") return@post
        finish(s)
        if(st==0 && value.isNotEmpty()) { s.tag.battery=(value[0].toInt() and 255).takeIf { it in 0..100 }; checkBattery(s.tag); saveTags() }
        log("${s.tag.name}: battery ${s.tag.battery}, status=$st")
    } }
    private fun notification(s:Session,g:BluetoothGatt,ch:BluetoothGattCharacteristic,value:ByteArray) { main.post {
        if(!valid(s,g) || ch.uuid!=notify || !s.ready) return@post
        log("${s.tag.name}: FFE1 notification ${hex(value)}")
        if(value.contentEquals(byteArrayOf(1))) {
            val timestamp=now()
            if(timestamp-s.lastButtonEventAt<450L) {
                log("${s.tag.name}: duplicate button notification suppressed")
                return@post
            }
            s.lastButtonEventAt=timestamp
            s.presses++; s.lastPress=System.currentTimeMillis(); message("${s.tag.name} button pressed")
            if(s.tag.phoneFinder) {
                if(ringingPhoneId==s.tag.id) stopPhoneSound() else playPhoneSound(s.tag,false)
            }
            observer?.invoke()
        }
    } }
    fun writeAlert(s:Session) {
        val g=s.gatt ?: return
        if(!valid(s,g) || !s.ready || s.busy=="alert" || s.queuedAlert!=null) return
        s.queuedAlert=if(s.ringing) 0 else 2
        if(s.busy.isEmpty()) sendQueued(s)
        observer?.invoke()
    }
    @Suppress("DEPRECATION")
    private fun sendQueued(s:Session) {
        val g=s.gatt ?: return
        if(!valid(s,g) || !s.ready || s.busy.isNotEmpty()) return
        val level=s.queuedAlert ?: return
        s.queuedAlert=null
        val ch=g.getService(alertService)?.getCharacteristic(alertLevel) ?: return
        val value=byteArrayOf(level.toByte())
        try {
            val ok=if(Build.VERSION.SDK_INT>=33) g.writeCharacteristic(ch,value,BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)==BluetoothStatusCodes.SUCCESS
            else { ch.writeType=BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; ch.value=value; g.writeCharacteristic(ch) }
            log("${s.tag.name}: alert level $level submitted=$ok")
            if(ok) { s.requestedAlert=level; begin(s,"alert") } else message("Alert not sent; retry")
        } catch(e:Exception) { message("Alert error: ${e.message}") }
        observer?.invoke()
    }
}
