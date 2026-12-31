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

class MainActivity : Activity() {
    private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
    private val service = uuid("ffe0")
    private val notify = uuid("ffe1")
    private val alertService = uuid("1802")
    private val alertLevel = uuid("2a06")
    private val batteryService = uuid("180f")
    private val batteryLevel = uuid("2a19")
    private val cccd = uuid("2902")
    private val main = Handler(Looper.getMainLooper())
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.UK)
    private val logs = ArrayDeque<String>()

    private data class Tag(val id: String, val advertisedName: String, var address: String,
        var name: String, var battery: Int? = null, var lastSeen: Long = 0L)
    private data class Seen(val id: String, val name: String, val device: BluetoothDevice,
        val rssi: Int, val time: Long)
    private class Session(val tag: Tag) {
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
        var nextRssi = 0L
    }

    private val tags = linkedMapOf<String, Tag>()
    private val seen = linkedMapOf<String, Seen>()
    private val sessions = linkedMapOf<String, Session>()
    private val retry = mutableMapOf<String, Long>()
    private val incompatible = mutableSetOf<String>()
    private var active = false
    private var enrolling = false
    private var permissionPending = false
    private var scan: ScanCallback? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanStart = 0L
    private var lastScanStart = -100_000L
    private var nextScan = 0L
    private var bluetoothWasOn = false
    private var callbacks = 0
    private var lastRender = 0L
    private var statusMessage = ""
    private var screenDirty = true
    private lateinit var cards: LinearLayout
    private lateinit var status: TextView
    private lateinit var add: Button
    private lateinit var pause: Button
    private var paused = false
    private val prefs by lazy { getSharedPreferences("saved_trackers_v1", MODE_PRIVATE) }
    private val bg = Color.rgb(242, 245, 249)
    private val ink = Color.rgb(20, 32, 48)
    private val secondary = Color.rgb(80, 96, 116)
    private val blue = Color.rgb(32, 88, 176)

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun now() = SystemClock.elapsedRealtime()
    private fun log(msg: String) {
        if (logs.size >= 600) logs.removeFirst()
        logs.addLast("${clock.format(Date())}  $msg")
    }
    private fun message(msg: String) { statusMessage = msg; log(msg); screenDirty = true }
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
    private fun bluetoothOn() = try { adapter()?.isEnabled == true } catch (_: Exception) { false }
    private fun locationOn(): Boolean {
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
                    o.optLong("lastSeen"))
                tags[t.id] = t
            }
        } catch (e: Exception) { log("Saved tracker load error: ${e.message}") }
    }
    private fun saveTags() {
        val arr = JSONArray()
        tags.values.forEach { t -> arr.put(JSONObject().apply {
            put("id", t.id); put("advertisedName", t.advertisedName); put("address", t.address)
            put("name", t.name); put("battery", t.battery ?: JSONObject.NULL); put("lastSeen", t.lastSeen)
        }) }
        prefs.edit().putString("tags", arr.toString()).apply()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        loadTags()
        log("BLE-Tracker v0.4.0; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}; local only; saved=${tags.size}")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        root.setOnApplyWindowInsetsListener { v, inset ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = inset.getInsets(android.view.WindowInsets.Type.systemBars())
                v.setPadding(dp(16)+bars.left, dp(12)+bars.top, dp(16)+bars.right, dp(12)+bars.bottom)
            }
            inset
        }
        val header = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        header.addView(label("My trackers", 25, ink, true), LinearLayout.LayoutParams(0,-2,1f))
        header.addView(button("Diagnostics", false) { showLog() })
        root.addView(header)
        status = label("", 14, secondary)
        root.addView(status)
        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(cards); isFillViewport = true },
            LinearLayout.LayoutParams(-1,0,1f))
        add = button("+ Add tracker") {
            if (enrolling) { enrolling = false; message("Discovery closed") }
            else { enrolling = true; paused = false; message("Searching for compatible tags"); requestAccess() }
            render()
        }
        pause = button("Pause reconnect", false) {
            paused = !paused
            if (paused) { enrolling = false; stopScan("paused"); closeAll("paused") }
            else { retry.clear(); incompatible.clear(); requestAccess() }
            render()
        }
        root.addView(add); root.addView(pause)
        setContentView(root)
        render()
    }
    private fun label(s: String, size: Int, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size.toFloat(); setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0,dp(3),0,dp(3))
    }
    private fun shape(color: Int, corner: Int = 14) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(corner).toFloat()
    }
    private fun button(s: String, primary: Boolean = true, click: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 14f
        setTextColor(if (primary) Color.WHITE else blue)
        background = shape(if (primary) blue else Color.rgb(228,236,248), 10)
        minHeight = dp(44); minimumHeight = dp(44); setPadding(dp(12),dp(7),dp(12),dp(7))
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(-2,-2).apply { setMargins(0,dp(4),dp(6),dp(4)) }
    }
    private fun card(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = shape(Color.WHITE)
            setPadding(dp(14),dp(12),dp(14),dp(12))
        }
        cards.addView(box, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(10) })
        return box
    }
    private fun age(t: Long): String {
        if (t == 0L) return "Never seen"
        val seconds = ((System.currentTimeMillis()-t)/1000).coerceAtLeast(0)
        return when { seconds < 60 -> "Seen just now"; seconds < 3600 -> "Seen ${seconds/60} min ago"; seconds < 86400 -> "Seen ${seconds/3600} h ago"; else -> "Seen ${seconds/86400} d ago" }
    }
    private fun signal(r: Int?) = if (r == null) "Signal unavailable" else
        "${when { r >= -55 -> "Strong"; r >= -75 -> "Fair"; else -> "Weak" }} signal · $r dBm"
    private fun render() {
        if (!::cards.isInitialized) return
        screenDirty = false; lastRender = now()
        status.text = when {
            missing().isNotEmpty() -> "Allow Nearby devices and Location to connect."
            !bluetoothOn() -> "Bluetooth off · reconnects when enabled"
            !locationOn() -> "Turn on Location to scan (no GPS data read)."
            paused -> "Automatic reconnect paused"
            scan != null -> if (enrolling) "Looking for trackers…" else "Looking for missing trackers…"
            else -> "${sessions.values.count { it.ready }} of ${tags.size} trackers connected"
        } + if (statusMessage.isBlank()) "" else "\n$statusMessage"
        add.text = if (enrolling) "Finish adding" else "+ Add tracker"
        pause.text = if (paused) "Resume reconnect" else "Pause reconnect"
        pause.visibility = if (tags.isEmpty()) View.GONE else View.VISIBLE
        cards.removeAllViews()
        if (tags.isEmpty() && !enrolling) card().apply {
            addView(label("No trackers saved", 18, ink, true))
            addView(label("Add your first tag, name it, then use Alert to identify it.", 15, secondary))
        }
        tags.values.forEach { t ->
            val s = sessions[t.id]
            val connected = s?.ready == true
            val b = card()
            val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(label(t.name, 19, ink, true))
            val connection = when {
                connected -> "Connected"
                s != null -> "Connecting…"
                paused -> "Paused"
                !bluetoothOn() -> "Bluetooth off"
                t.id in incompatible -> "Unsupported services"
                else -> "Not connected · auto reconnect"
            }
            names.addView(label(connection, 13, if (connected) Color.rgb(15,117,76) else secondary, true))
            row.addView(names, LinearLayout.LayoutParams(0,-2,1f))
            row.addView(button("Edit", false) { edit(t) })
            b.addView(row)
            b.addView(label("Battery: ${t.battery?.let { "$it%" } ?: "Unknown"}${if (!connected && t.battery != null) " (last read)" else ""}", 15, secondary))
            val rssi = if (connected) s?.rssi else seen[t.id]?.takeIf { now()-it.time < 60_000 }?.rssi
            b.addView(label("${signal(rssi)} · ${if (connected) "Connected now" else age(t.lastSeen)}", 13, secondary))
            if (connected && s != null) {
                b.addView(label(if (s.presses > 0) "Tag button: ${s.presses} presses · ${clock.format(Date(s.lastPress))}"
                    else if (s.listener) "Tag button listening" else "Tag button not listening", 13, secondary))
                val alert = button(if (s.ringing) "Stop alert" else "Alert · identify tag") { writeAlert(s) }
                alert.isEnabled = s.busy.isEmpty()
                b.addView(alert)
            } else if (t.id in incompatible) b.addView(button("Retry", false) {
                incompatible.remove(t.id); retry.remove(t.id); screenDirty = true
            })
        }
        if (enrolling) {
            card().apply {
                addView(label("Available trackers", 18, ink, true))
                val options = seen.values.filter { it.id !in tags && now()-it.time < 75_000L }
                if (options.isEmpty()) addView(label("Searching… this tag may take over 60 seconds to advertise.", 14, secondary))
                options.forEach { d ->
                    addView(label("${d.name} · ${d.rssi} dBm\nID …${d.id.takeLast(8)}", 14, secondary))
                    addView(button("Save tracker", false) { enroll(d) })
                }
            }
        }
    }
    private fun enroll(d: Seen) {
        val input = EditText(this).apply { setSingleLine(true); setText("Tracker ${tags.size+1}"); selectAll() }
        AlertDialog.Builder(this).setTitle("Name your tracker").setView(input)
            .setPositiveButton("Save") { _, _ ->
                if (d.id in tags) return@setPositiveButton
                val t = Tag(d.id, d.name, d.device.address, input.text.toString().trim().take(60).ifBlank { d.name },
                    lastSeen = System.currentTimeMillis())
                tags[t.id] = t; saveTags(); retry.remove(t.id)
                message("Saved ${t.name}. Use Alert to identify it."); render()
            }.setNegativeButton("Cancel", null).show()
    }
    private fun edit(t: Tag) {
        val input = EditText(this).apply { setSingleLine(true); setText(t.name); selectAll() }
        AlertDialog.Builder(this).setTitle("Tracker details")
            .setMessage("${t.advertisedName}\nID: ${t.id}\nLast address: ${t.address}")
            .setView(input).setPositiveButton("Save") { _, _ ->
                t.name = input.text.toString().trim().take(60).ifBlank { t.name }; saveTags(); render()
            }.setNeutralButton("Forget") { _, _ ->
                AlertDialog.Builder(this).setTitle("Forget ${t.name}?")
                    .setMessage("This removes the saved name and stops automatic reconnection.")
                    .setPositiveButton("Forget") { _, _ ->
                        sessions[t.id]?.let { close(it, "forgotten") }
                        tags.remove(t.id); incompatible.remove(t.id); retry.remove(t.id); saveTags(); render()
                    }.setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }
    private fun showLog() {
        val snapshot = logs.joinToString("\n")
        val view = label(snapshot,12).apply { setTextIsSelectable(true); setPadding(dp(12),dp(8),dp(12),dp(8)) }
        AlertDialog.Builder(this).setTitle("Diagnostic log").setMessage("Review before sharing: tracker names and identifiers may appear.")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Copy") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("BLE-Tracker",snapshot))
                Toast.makeText(this,"Log copied",Toast.LENGTH_SHORT).show()
            }.setNeutralButton("Share") { _, _ -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type="text/plain"; putExtra(Intent.EXTRA_TEXT,snapshot)
            },"Share log")) }.setNegativeButton("Close",null).show()
    }
    private fun requestAccess() {
        val required = missing()
        if (required.isEmpty() || permissionPending) return
        permissionPending = true
        AlertDialog.Builder(this).setTitle("Bluetooth permissions")
            .setMessage("Android needs Nearby devices and precise Location for full BLE discovery. No GPS fixes are read and the app has no internet permission.")
            .setPositiveButton("Continue") { _, _ -> requestPermissions(required.toTypedArray(),10) }
            .setNegativeButton("Cancel") { _, _ -> permissionPending=false; enrolling=false; render() }
            .setOnCancelListener { permissionPending=false; enrolling=false; render() }.show()
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if (code == 10) { permissionPending=false; message(if (missing().isEmpty()) "Bluetooth permissions granted" else "Permissions missing; enable in Settings"); render() }
    }

    override fun onStart() {
        super.onStart()
        active = true; nextScan = now(); bluetoothWasOn = bluetoothOn()
        main.removeCallbacks(tick); main.post(tick)
        if (tags.isNotEmpty()) requestAccess()
    }
    override fun onStop() {
        active = false; main.removeCallbacks(tick)
        stopScan("app left foreground"); closeAll("app left foreground")
        seen.clear(); saveTags()
        super.onStop()
    }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy() }

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val on = bluetoothOn()
            if (on != bluetoothWasOn) {
                log("Bluetooth state changed: ${if (on) "ON" else "OFF"}")
                stopScan("Bluetooth state changed"); closeAll("Bluetooth state changed"); seen.clear()
                retry.clear(); nextScan = now()+1500; bluetoothWasOn=on; screenDirty=true
            }
            if (paused || missing().isNotEmpty() || !on || !locationOn()) {
                if (scan != null) stopScan("Bluetooth or scan unavailable")
                if (!on || missing().isNotEmpty()) closeAll("Bluetooth unavailable")
            } else {
                val wantsScan = enrolling || tags.keys.any { it !in sessions && it !in incompatible }
                if (!wantsScan && scan != null) stopScan("all trackers connected")
                if (scan != null && now()-scanStart >= 90_000) stopScan("scan window complete")
                if (wantsScan && scan == null && now()>=nextScan && now()-lastScanStart>=8000) startScan()
                if (sessions.values.none { !it.ready }) {
                    val candidate = tags.values.firstOrNull { t ->
                        t.id !in sessions && t.id !in incompatible && now() >= (retry[t.id] ?: 0L) &&
                            seen[t.id]?.let { now()-it.time <= 25_000 && it.name == t.advertisedName } == true
                    }
                    if (candidate != null) seen[candidate.id]?.let { connect(candidate,it) }
                }
                sessions.values.toList().forEach { s ->
                    if (s.ready && s.busy.isEmpty() && now()>=s.nextRssi) {
                        s.nextRssi = now()+12_000
                        try {
                            if (s.gatt?.readRemoteRssi() == true) begin(s,"rssi")
                        } catch (e: Exception) { log("RSSI read failed: ${e.message}") }
                    }
                }
            }
            if ((screenDirty && now()-lastRender >= 1500) || now()-lastRender > 15_000) render()
            main.postDelayed(this,1000)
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
            scan=callback; scanner=le; scanStart=now(); lastScanStart=scanStart; callbacks=0
            le.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(service)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setLegacy(true).setReportDelay(0).build(),callback)
            log("FFE0 scan started (90s window)"); screenDirty=true
        } catch (e: Exception) { stopScan("startScan error: ${e.message}"); nextScan=now()+20_000 }
    }
    private fun stopScan(reason: String) {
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
        if (!name.startsWith("GIF") || rec.serviceUuids?.any { it.uuid == service } != true || !r.isConnectable) return
        val payload = rec.getManufacturerSpecificData(0x0105)
        val id = if (payload != null && payload.size == 11) "gif:0105:${hex(payload.copyOfRange(0,6))}"
            else "address:${r.device.address}"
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
            val update = t.address != r.device.address || System.currentTimeMillis()-t.lastSeen>30_000
            t.address=r.device.address; t.lastSeen=System.currentTimeMillis()
            if (update) saveTags()
        }
        if (old==null || old.rssi != r.rssi) screenDirty=true
    }

    private fun closeAll(reason: String) { sessions.values.toList().forEach { close(it,reason) } }
    private fun close(s: Session, reason: String) {
        if (sessions[s.tag.id] !== s) return
        sessions.remove(s.tag.id)
        s.timeout?.let { main.removeCallbacks(it) }; s.timeout=null
        val g=s.gatt; s.gatt=null
        try { g?.disconnect() } catch (_:Exception) {}
        try { g?.close() } catch (_:Exception) {}
        seen.remove(s.tag.id) // require a fresh advertisement before reconnecting
        retry[s.tag.id]=now()+5000
        if (s.ready) { s.tag.lastSeen=System.currentTimeMillis(); saveTags() }
        log("${s.tag.name}: GATT closed ($reason)"); screenDirty=true
    }
    private fun valid(s: Session, g: BluetoothGatt) = active && sessions[s.tag.id] === s && s.gatt === g
    private fun finish(s: Session) {
        s.timeout?.let { main.removeCallbacks(it) }; s.timeout=null; s.busy=""; screenDirty=true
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
                    finish(s); s.ready=true; s.nextRssi=now()+5000; t.lastSeen=System.currentTimeMillis(); saveTags()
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
                } }
                override fun onReadRemoteRssi(g:BluetoothGatt,rssi:Int,st:Int) { main.post {
                    if (!valid(s,g) || s.busy!="rssi") return@post
                    finish(s); if(st==0) { s.rssi=rssi; t.lastSeen=System.currentTimeMillis() }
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
        val g=s.gatt ?: return
        val ch=g.getService(batteryService)?.getCharacteristic(batteryLevel) ?: return
        try { if(g.readCharacteristic(ch)) begin(s,"battery") }
        catch(e:Exception) { log("Battery read error: ${e.message}") }
    }
    private fun batteryResult(s:Session,g:BluetoothGatt,ch:BluetoothGattCharacteristic,value:ByteArray,st:Int) { main.post {
        if(!valid(s,g) || ch.uuid!=batteryLevel || s.busy!="battery") return@post
        finish(s)
        if(st==0 && value.isNotEmpty()) { s.tag.battery=(value[0].toInt() and 255).takeIf { it in 0..100 }; saveTags() }
        log("${s.tag.name}: battery ${s.tag.battery}, status=$st")
    } }
    private fun notification(s:Session,g:BluetoothGatt,ch:BluetoothGattCharacteristic,value:ByteArray) { main.post {
        if(!valid(s,g) || ch.uuid!=notify || !s.ready) return@post
        log("${s.tag.name}: FFE1 notification ${hex(value)}")
        if(value.contentEquals(byteArrayOf(1))) {
            s.presses++; s.lastPress=System.currentTimeMillis(); message("${s.tag.name} button pressed")
        }
    } }
    @Suppress("DEPRECATION")
    private fun writeAlert(s:Session) {
        val g=s.gatt ?: return
        if(!valid(s,g) || !s.ready || s.busy.isNotEmpty()) return
        val ch=g.getService(alertService)?.getCharacteristic(alertLevel) ?: return
        val level=if(s.ringing) 0 else 2
        val value=byteArrayOf(level.toByte())
        try {
            val ok=if(Build.VERSION.SDK_INT>=33) g.writeCharacteristic(ch,value,BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)==BluetoothStatusCodes.SUCCESS
            else { ch.writeType=BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; ch.value=value; g.writeCharacteristic(ch) }
            log("${s.tag.name}: alert level $level submitted=$ok")
            if(ok) { s.requestedAlert=level; begin(s,"alert") } else message("Alert not sent; retry")
        } catch(e:Exception) { message("Alert error: ${e.message}") }
        render()
    }
}
