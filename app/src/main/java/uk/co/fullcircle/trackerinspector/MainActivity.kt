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

import android.media.RingtoneManager
import android.net.Uri
import android.content.res.Configuration

class MainActivity : Activity() {
    private var engine: TrackerService? = null
    private var bound = false
    private var permissionPending = false
    private var pendingSoundTag: String? = null
    private var pendingExport: String? = null
    private var pendingImport: TrackerBackup.Data? = null
    private val main = Handler(Looper.getMainLooper())
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.UK)
    private lateinit var cards: LinearLayout
    private lateinit var status: TextView
    private lateinit var add: Button
    private lateinit var pause: Button
    private var dark = false
    private var appearance = "system"
    private var compact = true
    private var page = "dashboard"
    private lateinit var headerTitle: TextView
    private lateinit var headerAction: Button
    private lateinit var footer: LinearLayout
    private lateinit var scroller: ScrollView
    private var nearbyDialog: AlertDialog? = null
    private var nearbyId: String? = null
    private var nearbyValue: TextView? = null
    private var nearbyTrend: TextView? = null
    private var nearbyMeter: ProgressBar? = null
    private var nearbyAlert: Button? = null
    private var nearbyStopPhone: Button? = null
    private val uiPrefs by lazy { getSharedPreferences("ui_preferences", MODE_PRIVATE) }
    private val bg get() = if(dark) Color.rgb(19,24,32) else Color.rgb(242,245,249)
    private val ink get() = if(dark) Color.rgb(230,237,247) else Color.rgb(20,32,48)
    private val secondary get() = if(dark) Color.rgb(164,181,201) else Color.rgb(80,96,116)
    private val blue get() = if(dark) Color.rgb(113,167,252) else Color.rgb(32,88,176)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            engine=(binder as TrackerService.LocalBinder).service()
            engine?.observer={ render() }
            applySelection()
            renderPage()
            offerImport()
        }
        override fun onServiceDisconnected(name: ComponentName) { engine=null; if(page=="dashboard") render() }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun now() = SystemClock.elapsedRealtime()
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
    override fun onCreate(state: Bundle?) {
        appearance=TrackerPresentation.appearance(uiPrefs.getString("appearance",null),
            if(uiPrefs.contains("dark")) uiPrefs.getBoolean("dark",false) else null)
        compact=uiPrefs.getBoolean("compact",true)
        page=state?.getString("page")?.takeIf { it in listOf("dashboard","settings","diagnostics","order") } ?: "dashboard"
        dark=appearance=="dark" || (appearance=="system" && (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES)
        setTheme(if(dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        window.statusBarColor=bg; window.navigationBarColor=bg
        pendingSoundTag=state?.getString("soundTag")
        pendingExport=state?.getString("backupExport")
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
        headerTitle=label("My trackers", 25, ink, true)
        header.addView(headerTitle, LinearLayout.LayoutParams(0,-2,1f))
        headerAction=button("Settings",false) { if(page=="dashboard") showPage("settings") else goBack() }
        header.addView(headerAction)
        root.addView(header)
        status = label("", 14, secondary)
        root.addView(status)
        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroller=ScrollView(this).apply { addView(cards); isFillViewport = true }
        root.addView(scroller,LinearLayout.LayoutParams(-1,0,1f))
        add = button("+ Add tracker") {
            val e=engine
            if(e==null) { requestAccess(); if(missing().isEmpty()) startMonitor() }
            else if(e.enrolling) { e.enrolling=false; e.message("Discovery closed") }
            else { if(e.paused) e.setMonitoringPaused(false); e.enrolling=true; e.message("Searching for compatible tags") }
            render()
        }
        pause = button("Pause reconnect", false) {
            engine?.let { it.setMonitoringPaused(!it.paused) }
            render()
        }
        footer=LinearLayout(this).apply { gravity=android.view.Gravity.CENTER_VERTICAL }
        footer.addView(add,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(8) })
        footer.addView(pause,LinearLayout.LayoutParams(0,-2,1f))
        root.addView(footer)
        setContentView(root)
        renderPage()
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
        val fg=if(primary) { if(dark) Color.rgb(12,25,44) else Color.WHITE } else blue
        val normal=if(primary) blue else if(dark) Color.rgb(35,49,68) else Color.rgb(228,236,248)
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(secondary,fg)))
        background=android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled),shape(if(dark) Color.rgb(42,48,59) else Color.rgb(225,229,234),10))
            addState(intArrayOf(android.R.attr.state_pressed),shape(if(dark) Color.rgb(76,91,118) else Color.rgb(185,209,244),10))
            addState(intArrayOf(),shape(normal,10))
        }
        minHeight = dp(44); minimumHeight = dp(44); setPadding(dp(12),dp(7),dp(12),dp(7))
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(-2,-2).apply { setMargins(0,dp(4),dp(6),dp(4)) }
    }
    private fun card(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = shape(if(dark) Color.rgb(30,38,50) else Color.WHITE)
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
        if(nearbyDialog?.isShowing==true) { updateNearby(); return }
        if(page!="dashboard") return
        val e=engine
        if(e==null) {
            status.text=if(missing().isNotEmpty()) "Allow Bluetooth permissions to connect." else "Starting monitoring service…"
            cards.removeAllViews(); pause.visibility=View.GONE
            return
        }
        val tags=e.tags; val sessions=e.sessions; val seen=e.seen; val enrolling=e.enrolling; val paused=e.paused
        val incompatible=e.incompatible; val statusMessage=e.statusMessage
        status.text = when {
            missing().isNotEmpty() -> "Allow Nearby devices and Location to connect."
            !e.bluetoothOn() -> "Bluetooth off · reconnects when enabled"
            !e.locationOn() -> "Turn on Location to scan (no GPS data read)."
            paused -> "Automatic reconnect paused"
            e.scan != null -> if (enrolling) "Looking for trackers…" else "Looking for missing trackers…"
            else -> "${sessions.values.count { it.ready }} of ${tags.size} trackers connected"
        } + if (statusMessage.isBlank()) "" else "\n$statusMessage"
        add.text = if (enrolling) "Finish adding" else "+ Add tracker"
        pause.text = if (paused) "Resume reconnect" else "Pause reconnect"
        pause.visibility = if (tags.isEmpty()) View.GONE else View.VISIBLE
        cards.removeAllViews()
        if(e.phoneIsRinging()) card().apply {
            addView(label("Phone finder is ringing",18,ink,true))
            addView(button("Stop phone sound") { e.stopPhoneSound(); render() })
        }
        if (tags.isEmpty() && !enrolling) card().apply {
            addView(label("No trackers saved", 18, ink, true))
            addView(label("Add your first tag, name it, then use Alert to identify it.", 15, secondary))
        }
        tags.values.forEach { t ->
            val s = sessions[t.id]
            val connected = s?.ready == true
            val b = card()
            val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            row.addView(iconView(t.icon),LinearLayout.LayoutParams(dp(48),dp(48)).apply { marginEnd=dp(10) })
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(label(t.name, 19, ink, true))
            val connection = when {
                connected -> "Connected"
                s != null -> "Connecting…"
                paused -> "Paused"
                !e.bluetoothOn() -> "Bluetooth off"
                t.id in incompatible -> "Unsupported services"
                else -> "Not connected · auto reconnect"
            }
            names.addView(label(connection, 13, if (connected) { if(dark) Color.rgb(110,215,161) else Color.rgb(15,117,76) } else secondary, true))
            row.addView(names, LinearLayout.LayoutParams(0,-2,1f))
            row.addView(button("Edit", false) { edit(t) })
            b.addView(row)
            val rssi=if(connected) s?.rssi else seen[t.id]?.takeIf { now()-it.time<60_000L }?.rssi
            val battery="Battery: ${t.battery?.let { "$it%" } ?: "Unknown"}${if(!connected && t.battery!=null) " (last read)" else ""}"
            if(compact) {
                b.addView(label("$battery  ·  ${signal(rssi)}",14,secondary))
                if(!connected) b.addView(label(age(t.lastSeen),13,secondary))
            } else {
                b.addView(label(if(t.phoneFinder) "Phone finder enabled" else "Phone finder off",13,secondary))
                b.addView(label(battery,15,secondary))
                b.addView(label("${signal(rssi)} · ${if(connected) "Connected now" else age(t.lastSeen)}",13,secondary))
                if(connected && s!=null) b.addView(label(if(s.presses>0) "Tag button: ${s.presses} presses · ${clock.format(Date(s.lastPress))}"
                    else if(s.listener) "Tag button listening" else "Tag button not listening",13,secondary))
            }
            if(rssi!=null && connected) b.addView(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
                max=100; progress=ProximityPolicy.strength(rssi.toDouble())
                progressTintList=android.content.res.ColorStateList.valueOf(if(dark) Color.rgb(110,215,161) else Color.rgb(15,117,76))
                contentDescription="Relative signal strength"
            },LinearLayout.LayoutParams(-1,dp(8)).apply { topMargin=dp(4) })
            if(t.lowBatteryWarnings && (t.battery ?: 100)<=20) b.addView(label("Low battery · replace soon",14,if(dark) Color.rgb(255,191,112) else Color.rgb(166,85,0),true))
            if(t.separationAlert && !compact) b.addView(label("Separation alert · ${t.separationSeconds}s delay",13,secondary))
            val actions=LinearLayout(this).apply { gravity=android.view.Gravity.CENTER_VERTICAL }
            val nearby=button("Find nearby",false) { showNearby(t) }
            nearby.isEnabled=!paused && e.bluetoothOn() && t.id !in incompatible
            actions.addView(nearby,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(8) })
            if(connected && s!=null) {
                val pending=s.busy=="alert" || s.queuedAlert!=null
                val alert=button(if(pending) "Sending…" else if(s.ringing) "Stop alert" else "Alert") { e.writeAlert(s); render() }
                alert.isEnabled=!pending
                actions.addView(alert,LinearLayout.LayoutParams(0,-2,1f))
            } else if(t.id in incompatible) actions.addView(button("Retry",false) {
                incompatible.remove(t.id); e.retry.remove(t.id); e.screenDirty=true; render()
            },LinearLayout.LayoutParams(0,-2,1f))
            b.addView(actions)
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
    private fun iconView(id:String) = TextView(this).apply {
        text=TrackerPresentation.icon(id).glyph
        textSize=25f; gravity=android.view.Gravity.CENTER
        background=shape(if(dark) Color.rgb(40,52,70) else Color.rgb(233,239,249),12)
        contentDescription=TrackerPresentation.icon(id).label
    }
    private fun iconPicker(selected:String)=Spinner(this).apply {
        adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,TrackerPresentation.icons.map { "${it.glyph}  ${it.label}" })
        setSelection(TrackerPresentation.icons.indexOfFirst { it.id==selected }.coerceAtLeast(0))
    }
    private fun pickedIcon(picker:Spinner)=TrackerPresentation.icons.getOrElse(picker.selectedItemPosition){TrackerPresentation.icons.first()}.id

    private fun showPage(target:String) {
        if(page=="settings") engine?.stopFinding()
        page=target; renderPage(); scroller.scrollTo(0,0)
    }
    private fun goBack() { showPage(if(page in listOf("order","diagnostics")) "settings" else "dashboard") }
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if(page!="dashboard") goBack() else super.onBackPressed() }
    private fun renderPage() {
        if(!::cards.isInitialized) return
        headerTitle.text=when(page) { "settings"->"Settings"; "order"->"Tracker order"; "diagnostics"->"Diagnostics"; else->"My trackers" }
        headerAction.text=if(page=="dashboard") "Settings" else "Back"
        footer.visibility=if(page=="dashboard") View.VISIBLE else View.GONE
        status.visibility=if(page=="dashboard") View.VISIBLE else View.GONE
        when(page) {
            "settings" -> renderSettings()
            "order" -> renderOrder()
            "diagnostics" -> renderDiagnostics()
            else -> render()
        }
    }
    private fun renderSettings() {
        cards.removeAllViews()
        card().apply {
            addView(label("Appearance",19,ink,true))
            val modes=listOf("system","light","dark")
            val group=RadioGroup(this@MainActivity).apply { orientation=RadioGroup.VERTICAL }
            modes.forEach { mode ->
                val radio=RadioButton(this@MainActivity).apply {
                    id=View.generateViewId(); text=mode.replaceFirstChar { it.uppercase() }; setTextColor(ink)
                    isChecked=appearance==mode
                }
                group.addView(radio)
                if(appearance==mode) group.check(radio.id)
            }
            group.setOnCheckedChangeListener { g,id ->
                val index=(0 until g.childCount).firstOrNull { g.getChildAt(it).id==id } ?: return@setOnCheckedChangeListener
                if(modes[index]!=appearance) {
                    uiPrefs.edit().putString("appearance",modes[index]).apply()
                    recreate()
                }
            }
            addView(group)
            addView(CheckBox(this@MainActivity).apply {
                text="Compact tracker cards"; setTextColor(ink); isChecked=compact
                setOnCheckedChangeListener { _,checked -> compact=checked; uiPrefs.edit().putBoolean("compact",checked).apply() }
            })
        }
        card().apply {
            addView(label("Monitoring",19,ink,true))
            addView(CheckBox(this@MainActivity).apply {
                text="Resume after phone restart"; setTextColor(ink)
                val p=getSharedPreferences("saved_trackers_v1",MODE_PRIVATE)
                isChecked=p.getBoolean("resumeAfterBoot",false)
                setOnCheckedChangeListener { _,checked -> p.edit().putBoolean("resumeAfterBoot",checked).apply() }
            })
            addView(button("Arrange trackers",false) { showPage("order") })
        }
        card().apply {
            addView(label("Range finder sound",19,ink,true))
            val uri=uiPrefs.getString("rangeSound",null)
            val title=if(uri==null) "Built-in beep" else try {
                RingtoneManager.getRingtone(this@MainActivity,Uri.parse(uri))?.getTitle(this@MainActivity) ?: "Selected sound"
            } catch(_:Exception) { "Selected sound" }
            addView(label(title,15,secondary))
            addView(button("Choose sound",false) { chooseRangeSound() })
            addView(button("Preview",false) { engine?.previewRangeSound() }.apply { isEnabled=engine!=null })
            addView(button("Use built-in beep",false) {
                engine?.setRangeSound(null); uiPrefs.edit().remove("rangeSound").apply(); renderSettings()
            }.apply { isEnabled=uri!=null })
            addView(label("Custom sound playback length",14,secondary))
            val lengths=ProximityPolicy.soundDurations
            val current=ProximityPolicy.soundDuration(uiPrefs.getInt("rangeSoundMs",ProximityPolicy.DEFAULT_SOUND_MS))
            addView(Spinner(this@MainActivity).apply {
                adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,
                    lengths.map { if(it<1000) "$it ms" else "${it/1000.0} seconds" })
                setSelection(lengths.indexOf(current))
                isEnabled=uri!=null
                onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent:AdapterView<*>?) {}
                    override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                        val ms=lengths[position]
                        if(ms!=uiPrefs.getInt("rangeSoundMs",ProximityPolicy.DEFAULT_SOUND_MS)) {
                            engine?.setRangeDuration(ms); uiPrefs.edit().putInt("rangeSoundMs",ms).apply()
                        }
                    }
                }
            })
            addView(button("Stop preview",false) { engine?.stopRangePreview() })
            addView(label("Custom sounds play for up to the selected length, then pause. The pause gets shorter as you approach the tracker. Preview plays for up to 5 seconds.",13,secondary))
        }
        card().apply {
            addView(label("Backup & restore",19,ink,true))
            addView(label("Save your tracker names, order, icons and preferences to a JSON file. No connection history or logs.",13,secondary))
            addView(button("Export backup",false) { exportBackup() }.apply { isEnabled=engine!=null })
            addView(button("Restore backup",false) { openBackup() }.apply { isEnabled=engine!=null })
        }
        card().apply {
            addView(label("Help & diagnostics",19,ink,true))
            addView(button("View diagnostics",false) { showPage("diagnostics") })
            addView(label("BLE-Tracker 1.0.0",14,secondary))
            addView(label("Local Bluetooth only · no network permission",13,secondary))
        }
    }
    private fun renderOrder() {
        cards.removeAllViews()
        val e=engine
        val list=e?.tags?.values?.toList().orEmpty()
        if(list.isEmpty()) card().addView(label("No saved trackers to arrange.",16,secondary))
        list.forEachIndexed { index,t ->
            val b=card()
            val row=LinearLayout(this).apply { gravity=android.view.Gravity.CENTER_VERTICAL }
            row.addView(iconView(t.icon),LinearLayout.LayoutParams(dp(44),dp(44)).apply { marginEnd=dp(10) })
            row.addView(label(t.name,17,ink,true),LinearLayout.LayoutParams(0,-2,1f))
            val up=button("↑",false) { e?.moveTracker(t.id,-1); renderOrder() }.apply {
                isEnabled=index>0; contentDescription="Move ${t.name} up"
            }
            val down=button("↓",false) { e?.moveTracker(t.id,1); renderOrder() }.apply {
                isEnabled=index<list.lastIndex; contentDescription="Move ${t.name} down"
            }
            row.addView(up); row.addView(down); b.addView(row)
        }
    }
    private fun renderDiagnostics() {
        cards.removeAllViews()
        val e=engine
        val snapshot=e?.logs?.joinToString("\n") ?: "Monitoring service not connected."
        card().apply {
            addView(label("Bluetooth & permissions",18,ink,true))
            addView(label("${if(e?.bluetoothOn()==true) "Bluetooth on" else "Bluetooth unavailable"} · ${if(missing().isEmpty()) "Permissions granted" else "Permissions missing"}",14,secondary))
            addView(label("${e?.sessions?.values?.count { it.ready } ?: 0} connected / ${e?.tags?.size ?: 0} saved",14,secondary))
            addView(button("Refresh diagnostics",false) { renderDiagnostics() })
        }
        card().apply {
            addView(label("Session log",18,ink,true))
            addView(label("Review before sharing. Names and tracker identifiers may appear.",13,secondary))
            val actions=LinearLayout(this@MainActivity)
            actions.addView(button("Copy",false) {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("BLE-Tracker",snapshot))
                Toast.makeText(this@MainActivity,"Log copied",Toast.LENGTH_SHORT).show()
            },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(8) })
            actions.addView(button("Share",false) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type="text/plain"; putExtra(Intent.EXTRA_TEXT,snapshot) },"Share log"))
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(actions)
            addView(label(snapshot,12,secondary).apply { setTextIsSelectable(true); typeface=Typeface.MONOSPACE })
        }
    }

    private fun showNearby(t:TrackerService.Tag) {
        val e=engine ?: return
        if(nearbyDialog?.isShowing==true) return
        nearbyId=t.id
        val panel=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(22),dp(12),dp(22),dp(12))
        }
        nearbyValue=label("Waiting for signal…",30,ink,true).apply { gravity=android.view.Gravity.CENTER }
        nearbyTrend=label("",15,secondary).apply { gravity=android.view.Gravity.CENTER }
        nearbyMeter=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=100; progress=0
            progressTintList=android.content.res.ColorStateList.valueOf(if(dark) Color.rgb(110,215,161) else Color.rgb(15,117,76))
        }
        panel.addView(nearbyValue)
        panel.addView(nearbyMeter,LinearLayout.LayoutParams(-1,dp(22)))
        panel.addView(nearbyTrend)
        panel.addView(label("Signal strength is relative, not an exact distance. Move slowly and compare the readings.",13,secondary))
        panel.addView(CheckBox(this).apply {
            text="Proximity sound"
            setOnCheckedChangeListener { _,checked -> e.setProximityBeeps(checked) }
        })
        panel.addView(label("Change the proximity sound in Settings.",13,secondary))
        nearbyAlert=button("Alert · ring tracker") { e.sessions[t.id]?.let { e.writeAlert(it) }; updateNearby() }
        panel.addView(nearbyAlert)
        nearbyStopPhone=button("Stop phone sound",false) { e.stopPhoneSound(); updateNearby() }
        panel.addView(nearbyStopPhone)
        val dialog=AlertDialog.Builder(this).setTitle(t.name).setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Done",null).create()
        nearbyDialog=dialog
        dialog.setOnDismissListener {
            e.stopFinding()
            nearbyDialog=null; nearbyId=null; nearbyValue=null; nearbyTrend=null; nearbyMeter=null; nearbyAlert=null; nearbyStopPhone=null
            render()
        }
        dialog.show()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        e.startFinding(t.id)
        updateNearby()
    }
    private fun updateNearby() {
        val e=engine
        val id=nearbyId
        val s=if(id!=null) e?.sessions?.get(id) else null
        val fresh=s?.ready==true && s.lastRssiAt>0 && now()-s.lastRssiAt<=4000
        val value=if(fresh) s?.smoothedRssi else null
        nearbyValue?.text=if(value==null) {
            if(s?.ready==true) "Waiting for signal…" else "Reconnecting…"
        } else "${ProximityPolicy.label(value)}\n${kotlin.math.round(value).toInt()} dBm"
        nearbyMeter?.progress=value?.let { ProximityPolicy.strength(it) } ?: 0
        nearbyTrend?.text=if(value==null) "No recent signal reading"
            else ProximityPolicy.trend(s?.previousSmoothed,value)
        val pending=s?.busy=="alert" || s?.queuedAlert!=null
        nearbyAlert?.text=if(pending) "Sending…" else if(s?.ringing==true) "Stop alert" else "Alert · ring tracker"
        nearbyAlert?.isEnabled=s?.ready==true && !pending
        nearbyStopPhone?.visibility=if(e?.phoneIsRinging()==true) View.VISIBLE else View.GONE
    }

    private fun enroll(d: TrackerService.Seen) {
        val e=engine ?: return
        val tags=e.tags
        val input = EditText(this).apply { setSingleLine(true); setText("Tracker ${tags.size+1}"); selectAll() }
        val picker=iconPicker("tag")
        val form=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(18),dp(8),dp(18),dp(8)); addView(input); addView(label("Item icon",14,secondary)); addView(picker) }
        AlertDialog.Builder(this).setTitle("Name your tracker").setView(form)
            .setPositiveButton("Save") { _, _ ->
                if (d.id in tags) return@setPositiveButton
                val t = TrackerService.Tag(d.id, d.name, d.device.address, input.text.toString().trim().take(60).ifBlank { d.name },
                    lastSeen = System.currentTimeMillis(), icon=pickedIcon(picker))
                tags[t.id] = t; e.saveTags(); e.retry.remove(t.id)
                e.message("Saved ${t.name}. Use Alert to identify it."); render()
            }.setNegativeButton("Cancel", null).show()
    }
    private fun edit(t: TrackerService.Tag) {
        val e=engine ?: return
        val form=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(18),dp(8),dp(18),dp(8)) }
        val input=EditText(this).apply { setSingleLine(true); setText(t.name); selectAll() }
        val picker=iconPicker(t.icon)
        val enabled=CheckBox(this).apply { text="Find my phone when tag button is pressed"; isChecked=t.phoneFinder }
        val vibration=CheckBox(this).apply { text="Vibrate phone"; isChecked=t.vibrate }
        val durationOptions=ProximityPolicy.alarmDurations
        val separationOptions=listOf(15,30,60,120,300)
        fun timeSpinner(options:List<Int>, current:Int)=Spinner(this).apply {
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,options.map { "$it seconds" })
            setSelection(options.indexOf(current).takeIf { it>=0 } ?: options.indexOf(60))
        }
        val duration=timeSpinner(durationOptions,t.alarmSeconds)
        val separation=CheckBox(this).apply { text="Notify if tracker disconnects"; isChecked=t.separationAlert }
        val separationDelay=timeSpinner(separationOptions,t.separationSeconds)
        val batteryWarning=CheckBox(this).apply { text="Low battery warning (20%)"; isChecked=t.lowBatteryWarnings }
        fun storeSettings() {
            t.name=input.text.toString().trim().take(60).ifBlank { t.name }; t.icon=pickedIcon(picker)
            t.phoneFinder=enabled.isChecked; t.vibrate=vibration.isChecked
            t.alarmSeconds=durationOptions[duration.selectedItemPosition.coerceIn(durationOptions.indices)]
            t.separationAlert=separation.isChecked
            t.separationSeconds=separationOptions[separationDelay.selectedItemPosition.coerceIn(separationOptions.indices)]
            t.lowBatteryWarnings=batteryWarning.isChecked
            e.updateAlertSettings(t)
        }
        form.addView(input); form.addView(label("Item icon",14,secondary)); form.addView(picker); form.addView(enabled); form.addView(vibration)
        form.addView(label("Phone alarm duration",14,secondary)); form.addView(duration)
        form.addView(separation); form.addView(label("Disconnection delay",14,secondary)); form.addView(separationDelay)
        form.addView(batteryWarning)
        form.addView(label("Choose a system alarm sound, or use the default.",13,secondary))
        form.addView(button("Choose phone alert sound",false) {
            storeSettings()
            pendingSoundTag=t.id
            try {
                startActivityForResult(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_ALARM)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,false)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,t.soundUri?.let { Uri.parse(it) } ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                },31)
            } catch(ex:Exception) { Toast.makeText(this,"Sound picker unavailable",Toast.LENGTH_SHORT).show() }
        })
        form.addView(button("Preview phone sound",false) {
            e.preview(t.copy(vibrate=vibration.isChecked))
        })
        form.addView(button("Stop preview",false) { e.stopPhonePreview() })
        AlertDialog.Builder(this).setTitle("Tracker settings")
            .setMessage("${t.advertisedName} · ID …${t.id.takeLast(8)}").setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Save") { _, _ ->
                storeSettings(); render()
            }.setNeutralButton("Forget") { _, _ ->
                AlertDialog.Builder(this).setTitle("Forget ${t.name}?")
                    .setMessage("This removes the saved name and stops automatic reconnection.")
                    .setPositiveButton("Forget") { _, _ ->
                        e.sessions[t.id]?.let { e.close(it,"forgotten") }
                        e.clearTagNotices(t.id); e.tags.remove(t.id); e.incompatible.remove(t.id); e.retry.remove(t.id); e.saveTags(); render()
                    }.setNegativeButton("Cancel",null).show()
            }.setNegativeButton("Close",null).show()
    }

    private fun chooseRangeSound() {
        engine?.stopFinding()
        try {
            startActivityForResult(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI,RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,false)
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,uiPrefs.getString("rangeSound",null)?.let { Uri.parse(it) })
            },32)
        } catch(_:Exception) { toast("Sound picker unavailable") }
    }
    private fun toast(message:String) = Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    private fun exportBackup() {
        val e=engine ?: return
        try {
            val snapshot=TrackerBackup.Data(e.tags.values.map { it.copy() },appearance,compact,
                getSharedPreferences("saved_trackers_v1",MODE_PRIVATE).getBoolean("resumeAfterBoot",false),uiPrefs.getString("rangeSound",null),uiPrefs.getInt("rangeSoundMs",ProximityPolicy.DEFAULT_SOUND_MS))
            pendingExport=TrackerBackup.encode(snapshot)
            require(pendingExport!!.toByteArray(Charsets.UTF_8).size<=TrackerBackup.MAX_BYTES)
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type="application/json"
                putExtra(Intent.EXTRA_TITLE,"BLE-Tracker-backup.json")
            },33)
        } catch(_:Exception) { pendingExport=null; toast("Could not create backup") }
    }
    private fun openBackup() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type="*/*"
            },34)
        } catch(_:Exception) { toast("File picker unavailable") }
    }
    private fun writeBackup(uri:Uri, snapshot:String) {
        Thread {
            val result=try {
                contentResolver.openOutputStream(uri,"wt")?.use { it.write(snapshot.toByteArray(Charsets.UTF_8)) }
                    ?: error("File unavailable")
                "Backup saved"
            } catch(_:Exception) { "Could not save backup" }
            runOnUiThread { if(!isDestroyed) toast(result) }
        }.start()
    }
    private fun readBackup(uri:Uri) {
        Thread {
            try {
                val raw=contentResolver.openInputStream(uri)?.use { input ->
                    val buffer=ByteArray(4096); val output=java.io.ByteArrayOutputStream()
                    while(true) {
                        val count=input.read(buffer)
                        if(count<0) break
                        require(output.size()+count<=TrackerBackup.MAX_BYTES) { "Backup is too large" }
                        output.write(buffer,0,count)
                    }
                    output.toString("UTF-8")
                } ?: error("File unavailable")
                val data=TrackerBackup.decode(raw)
                runOnUiThread { if(!isDestroyed) { pendingImport=data; offerImport() } }
            } catch(_:Exception) { runOnUiThread { if(!isDestroyed) toast("Invalid or unreadable backup. Nothing changed.") } }
        }.start()
    }
    private fun offerImport() {
        if(engine==null || isDestroyed || isFinishing) return
        val data=pendingImport ?: return
        pendingImport=null
        AlertDialog.Builder(this).setTitle("Restore backup?")
            .setMessage("Replace your saved trackers and preferences with "+data.tags.size+" trackers from this backup? Existing connections will restart. Sound choices may need selecting again on a different phone.")
            .setPositiveButton("Restore") { _,_ ->
                val e=engine
                if(e==null) { toast("Monitoring unavailable. Try restoring again."); return@setPositiveButton }
                e.restoreBackup(data)
                e.setRangeSound(data.rangeSound); e.setRangeDuration(data.rangeSoundMs)
                uiPrefs.edit().putString("appearance",data.appearance).putBoolean("compact",data.compact).apply()
                toast("Backup restored"); recreate()
            }.setNegativeButton("Cancel",null).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("backupExport",pendingExport); outState.putString("soundTag",pendingSoundTag); outState.putString("page",page); super.onSaveInstanceState(outState)
    }
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==33) {
            val snapshot=pendingExport; pendingExport=null
            if(resultCode==RESULT_OK && snapshot!=null) data?.data?.let { writeBackup(it,snapshot) }
            return
        }
        if(requestCode==34) {
            if(resultCode==RESULT_OK) data?.data?.let { readBackup(it) }
            return
        }
        if(requestCode==32) {
            if(resultCode==RESULT_OK) {
                val uri=if(Build.VERSION.SDK_INT>=33) data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI,Uri::class.java)
                    else data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                engine?.setRangeSound(uri?.toString())
                uiPrefs.edit().putString("rangeSound",uri?.toString()).apply()
                renderPage()
            }
            return
        }
        if(requestCode!=31) return
        val id=pendingSoundTag ?: return
        pendingSoundTag=null
        if(resultCode!=RESULT_OK) return
        val uri=if(Build.VERSION.SDK_INT>=33) data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI,Uri::class.java)
            else data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        // The activity may have unbound while the system picker was open.
        pendingSelection=Pair(id,uri?.toString())
        applySelection()
    }
    private var pendingSelection: Pair<String,String?>? = null
    private fun applySelection() {
        val e=engine ?: return
        val change=pendingSelection ?: return
        pendingSelection=null
        e.tags[change.first]?.let { it.soundUri=change.second; e.saveTags(); render() }
    }
    private fun requestAccess() {
        val required = missing()
        if (required.isEmpty() || permissionPending) return
        permissionPending = true
        AlertDialog.Builder(this).setTitle("Bluetooth permissions")
            .setMessage("Android needs Nearby devices and precise Location for full BLE discovery. No GPS fixes are read and the app has no internet permission.")
            .setPositiveButton("Continue") { _, _ -> requestPermissions(required.toTypedArray(),10) }
             .setNegativeButton("Cancel") { _, _ -> permissionPending=false; render() }
            .setOnCancelListener { permissionPending=false; render() }.show()
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if (code == 10) { permissionPending=false; if(missing().isEmpty()) startMonitor(); render() }
    }

    override fun onStart() {
        super.onStart()
        if (missing().isEmpty()) startMonitor() else requestAccess()
    }
    override fun onStop() {
        nearbyDialog?.dismiss(); engine?.stopFinding(); engine?.stopPhonePreview()
        engine?.observer=null
        if(bound) { unbindService(connection); bound=false }
        engine=null
        super.onStop()
    }
    private fun startMonitor() {
        if(missing().isNotEmpty()) return
        try {
            val intent=Intent(this,TrackerService::class.java)
            startForegroundService(intent)
            if(!bound) bound=bindService(intent,connection,BIND_AUTO_CREATE)
        } catch(e:Exception) { status.text="Monitoring service could not start: "+e.message }
        if(Build.VERSION.SDK_INT>=33 && !allowed(Manifest.permission.POST_NOTIFICATIONS) &&
            !uiPrefs.getBoolean("notificationAsked",false)) {
            uiPrefs.edit().putBoolean("notificationAsked",true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),11)
        }
    }
}
