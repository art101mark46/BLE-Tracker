package uk.co.fullcircle.trackerinspector

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : Activity() {
    private val batteryService = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val batteryCharacteristic = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    private val customService = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    private val alertService = UUID.fromString("00001802-0000-1000-8000-00805f9b34fb")
    private val alertCharacteristic = UUID.fromString("00002a06-0000-1000-8000-00805f9b34fb")
    private val customCharacteristic = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val targetName = "GIF8612/OB"
    private val handler = Handler(Looper.getMainLooper())
    private val logLines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.UK)
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var targetButton: Button
    private lateinit var stopButton: Button
    private val rows = linkedMapOf<String, Button>()
    private var scanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var pendingFiltered: Boolean? = null
    private var callbacks = 0
    private var targetSeen = false
    private var startedAt = 0L
    private var readBusy = false
    private var readTimeout: Runnable? = null
    private var connectionTimeout: Runnable? = null
    private var connecting = false
    private var pendingAlert: Int? = null
    private var pendingSubscription: Pair<BluetoothGattCharacteristic, Boolean>? = null
    private var subscribed = false
    private var subscriptionButton: Button? = null
    private var showingServices = false
    private var pollTask: Runnable? = null
    private var pollButton: Button? = null
    private var pollInFlight = false
    private var pollCount = 0
    private var pollChanges = 0
    private var pollLast: String? = null

    private fun log(message: String) {
        if (logLines.size >= 500) logLines.removeFirst()
        logLines.addLast("${clock.format(Date())}  $message")
    }

    private fun report(message: String) {
        status.text = message
        log(message)
    }

    private fun granted(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothManager() = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private fun locationEnabled(): Boolean {
        val manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun logEnvironment() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val btState = try { bluetoothManager().adapter?.state?.toString() ?: "no adapter" }
            catch (e: SecurityException) { "permission denied" }
        log("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}); ${Build.MANUFACTURER} ${Build.MODEL}")
        log("Bluetooth state=$btState (12=ON), BLE feature=${packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)}")
        if (Build.VERSION.SDK_INT >= 31) {
            log("Permissions: SCAN=${granted(Manifest.permission.BLUETOOTH_SCAN)}, CONNECT=${granted(Manifest.permission.BLUETOOTH_CONNECT)}")
        }
        log("Permissions: fine=${granted(Manifest.permission.ACCESS_FINE_LOCATION)}, coarse=${granted(Manifest.permission.ACCESS_COARSE_LOCATION)}; location enabled=${locationEnabled()}")
        log("Screen interactive=${power.isInteractive}; battery saver=${power.isPowerSaveMode}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        // Keep the controls inside system bars on Android 15 as well.
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                val pad = (16 * resources.displayMetrics.density).toInt()
                view.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            }
            insets
        }
        status = TextView(this).apply { text = "Ready. BLE-Tracker diagnostics v0.3.3"; textSize = 16f }
        scanButton = Button(this).apply { text = "Scan all BLE devices (30s)"; setOnClickListener { requestScan(false) } }
        targetButton = Button(this).apply { text = "Scan for FFE0 tracker (60s)"; setOnClickListener { requestScan(true) } }
        stopButton = Button(this).apply {
            text = "Stop / disconnect"
            setOnClickListener {
                stopScan("Stopped by user")
                closeGatt()
                report("Stopped. Ready to scan.")
            }
        }
        val logButton = Button(this).apply { text = "View / copy / share diagnostic log"; setOnClickListener { showLog() } }
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(results) }
        root.addView(status)
        root.addView(scanButton)
        root.addView(targetButton)
        root.addView(stopButton)
        root.addView(logButton)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        log("BLE-Tracker diagnostics v0.3.3; local session log, no GPS or internet")
        logEnvironment()
    }

    private fun showLog() {
        val snapshot = logLines.joinToString("\n")
        val view = TextView(this).apply {
            text = snapshot
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(16, 12, 16, 12)
        }
        AlertDialog.Builder(this)
            .setTitle("Diagnostic log")
            .setMessage("Review before sharing. Selected tracker names and technical details may be included.")
            .setView(ScrollView(this).apply { addView(view) })
            .setNeutralButton("Share") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, snapshot)
                }, "Share BLE diagnostic log"))
            }
            .setPositiveButton("Copy") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("BLE-Tracker log", snapshot))
                Toast.makeText(this, "Diagnostic log copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun requestScan(filtered: Boolean) {
        if (activeCallback != null || pendingFiltered != null || connecting) return
        log("Scan requested: ${if (filtered) "FFE0 service filter" else "all BLE devices"}")
        logEnvironment()
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (!granted(Manifest.permission.BLUETOOTH_SCAN)) required.add(Manifest.permission.BLUETOOTH_SCAN)
            if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) required.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        // Full BLE diagnostic coverage (including possible location-capable beacons).
        // No location fixes are requested or stored.
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            required.add(Manifest.permission.ACCESS_FINE_LOCATION)
            required.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (required.isNotEmpty()) {
            pendingFiltered = filtered
            AlertDialog.Builder(this)
                .setTitle("Bluetooth diagnostic permissions")
                .setMessage("For full BLE scanning, Android may require Nearby devices and precise Location while using the app. No GPS location is read or saved, and the app has no internet permission.")
                .setPositiveButton("Continue") { _, _ -> requestPermissions(required.toTypedArray(), 10) }
                .setNegativeButton("Cancel") { _, _ ->
                    pendingFiltered = null
                    report("Permission request cancelled.")
                }
                .setOnCancelListener { pendingFiltered = null }
                .show()
            return
        }
        startScan(filtered)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 10) return
        val filtered = pendingFiltered ?: return
        pendingFiltered = null
        log("Permission response: " + permissions.mapIndexed { index, p ->
            "$p=${grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED}"
        }.joinToString())
        val nearby = Build.VERSION.SDK_INT < 31 ||
            (granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT))
        if (!nearby || !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            report("Scan permission missing. Allow Nearby devices and Precise Location while using the app in Settings.")
            logEnvironment()
            return
        }
        startScan(filtered)
    }

    private fun setScanning(value: Boolean) {
        scanButton.isEnabled = !value && !connecting
        targetButton.isEnabled = !value && !connecting
    }

    private fun startScan(filtered: Boolean) {
        val scanDuration = if (filtered) 60_000L else 30_000L
        logEnvironment()
        if (!locationEnabled()) {
            report("Location services are off. Turn Location on for this full BLE diagnostic scan; no GPS data is read.")
            return
        }
        closeGatt()
        try {
            val adapter = bluetoothManager().adapter
            if (adapter == null || !adapter.isEnabled) {
                report("Bluetooth is off or unavailable.")
                return
            }
            val le = adapter.bluetoothLeScanner
            if (le == null) {
                report("Android returned a null BLE scanner.")
                return
            }
            scanner = le
            rows.clear()
            results.removeAllViews()
            callbacks = 0
            targetSeen = false
            startedAt = SystemClock.elapsedRealtime()
            val filters: List<ScanFilter>? = if (filtered)
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(customService)).build())
            else null
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .setReportDelay(0)
                .setLegacy(true)
                .build()
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val owner = this
                    handler.post {
                        if (activeCallback === owner) handleResult(result)
                    }
                }
                override fun onBatchScanResults(results: MutableList<ScanResult>) {
                    val owner = this
                    handler.post {
                        if (activeCallback !== owner) return@post
                        log("Batch callback: ${results.size} results")
                        results.forEach { handleResult(it) }
                    }
                }
                override fun onScanFailed(errorCode: Int) {
                    val owner = this
                    handler.post {
                        if (activeCallback !== owner) return@post
                        val reason = when (errorCode) {
                            1 -> "already started"
                            2 -> "application registration failed"
                            3 -> "internal error"
                            4 -> "feature unsupported"
                            5 -> "out of hardware resources"
                            6 -> "scanning too frequently"
                            else -> "unknown"
                        }
                        stopScan("Scan failed: $errorCode ($reason)")
                    }
                }
            }
            activeCallback = callback
            setScanning(true)
            report("Scanning for ${scanDuration / 1000} seconds. Keep screen on.")
            log("startScan: LOW_LATENCY, ALL_MATCHES, legacy=true, delay=0, filter=${if (filtered) customService else "none"}")
            le.startScan(filters, settings, callback)
            log("startScan returned; awaiting callbacks")
            val tick = object : Runnable {
                override fun run() {
                    if (activeCallback !== callback) return
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    log("Scan +${elapsed / 1000}s: $callbacks callbacks, ${rows.size} unique devices; target seen=$targetSeen")
                    if (elapsed >= scanDuration) stopScan("Scan complete")
                    else {
                        status.text = "Scanning: ${rows.size} devices, $callbacks advertisements. ${(scanDuration - elapsed + 999) / 1000}s left."
                        handler.postDelayed(this, minOf(5000L, scanDuration - elapsed))
                    }
                }
            }
            handler.postDelayed(tick, 5000L)
        } catch (e: Exception) {
            stopScan("Could not start scan: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun handleResult(result: ScanResult) {
        callbacks++
        val device = result.device
        val record = result.scanRecord
        val name = record?.deviceName ?: try { device.name } catch (_: SecurityException) { null }
        val address = device.address
        val services = record?.serviceUuids.orEmpty()
        val ffe0 = services.any { it.uuid == customService }
        val isTarget = name == targetName
        val existing = rows[address]
        if (callbacks == 1) log("First BLE advertisement received")
        if (isTarget && !targetSeen) {
            targetSeen = true
            log("Target $targetName detected; RSSI=${result.rssi}; FFE0=$ffe0; connectable=${result.isConnectable}; raw=${hex(record?.bytes ?: byteArrayOf())}")
        } else if (ffe0 && existing == null) {
            log("FFE0 advertiser detected (address/name omitted); RSSI=${result.rssi}; connectable=${result.isConnectable}")
        }
        if (existing == null || isTarget || (name != null && existing.text.startsWith("(unnamed"))) {
            val label = name ?: "(unnamed device)"
            val button = existing ?: Button(this).apply { textSize = 12f }
            button.text = "$label\n$address  RSSI ${result.rssi} dBm\n${services.joinToString().ifBlank { "No advertised UUIDs" }}"
            button.setOnClickListener { connect(device, label, result.rssi) }
            if (existing == null) {
                rows[address] = button
                if (isTarget || ffe0) results.addView(button, 0) else results.addView(button)
            }
        }
    }

    private fun stopScan(reason: String) {
        val callback = activeCallback
        activeCallback = null
        if (callback != null) {
            try { scanner?.stopScan(callback) } catch (e: Exception) { log("stopScan: ${e.javaClass.simpleName}: ${e.message}") }
            report("$reason: ${rows.size} devices / $callbacks advertisements. Target seen: $targetSeen.")
        } else if (reason.startsWith("Could not")) report(reason)
        scanner = null
        setScanning(false)
    }

    private fun closeGatt() {
        stopPoll("GATT closed")
        pollInFlight = false
        pollButton = null
        if (showingServices) { results.removeAllViews(); showingServices = false }
        connectionTimeout?.let { handler.removeCallbacks(it) }
        connectionTimeout = null
        readTimeout?.let { handler.removeCallbacks(it) }
        readTimeout = null
        readBusy = false
        pendingAlert = null
        pendingSubscription = null
        subscribed = false
        subscriptionButton = null
        connecting = false
        rows.values.forEach { it.isEnabled = true }
        setScanning(activeCallback != null)
        val previous = gatt
        gatt = null
        if (previous != null) {
            try { previous.disconnect() } catch (e: Exception) { log("disconnect: ${e.message}") }
            try { previous.close() } catch (e: Exception) { log("close: ${e.message}") }
            log("GATT closed")
        }
    }

    private fun connect(device: BluetoothDevice, name: String, rssi: Int) {
        if (connecting || gatt != null) {
            log("Ignored device selection while GATT is active")
            return
        }
        stopScan("Scan stopped for connection")
        closeGatt()
        connecting = true
        rows.values.forEach { it.isEnabled = false }
        setScanning(false)
        report("Connecting to $name (RSSI $rssi dBm)…")
        try {
            val session = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
                    handler.post {
                        if (gatt !== g) return@post
                        log("GATT state: status=$statusCode, state=$newState")
                        if (statusCode == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                            report("Connected to $name. Discovering services…")
                            try {
                                val started = g.discoverServices()
                                log("discoverServices returned $started")
                                if (!started) { closeGatt(); report("Service discovery did not start.") }
                            } catch (e: Exception) { closeGatt(); report("Discovery error: ${e.message}") }
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED || statusCode != BluetoothGatt.GATT_SUCCESS) {
                            closeGatt()
                            report("Disconnected (GATT status $statusCode). Scan again to reconnect.")
                        }
                    }
                }
                override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
                    handler.post {
                        if (gatt !== g) return@post
                        connectionTimeout?.let { handler.removeCallbacks(it) }
                        connectionTimeout = null
                        log("Services discovered: status=$statusCode, count=${g.services.size}")
                        if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                            closeGatt()
                            report("Service discovery failed (status $statusCode).")
                            return@post
                        }
                        connecting = false
                        setScanning(false)
                        results.removeAllViews()
                        rows.clear()
                        showingServices = true
                        report("Connected: $name. ${g.services.size} services.")
                        if (name == targetName) {
                            val alert = g.getService(alertService)?.getCharacteristic(alertCharacteristic)
                            if (alert != null && alert.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                                results.addView(Button(this@MainActivity).apply {
                                    text = "Ring tracker"
                                    setOnClickListener { writeAlert(g, alert, 2) }
                                })
                                results.addView(Button(this@MainActivity).apply {
                                    text = "Stop tracker alert"
                                    setOnClickListener { writeAlert(g, alert, 0) }
                                })
                            }
                            val custom = g.getService(customService)?.getCharacteristic(customCharacteristic)
                            if (custom != null && custom.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                                val standard = custom.getDescriptor(cccdUuid) != null
                                val button = Button(this@MainActivity).apply {
                                    text = if (standard) "Listen for tracker button (FFE1)" else "Test local FFE1 notifications"
                                    setOnClickListener {
                                        if (standard) subscribe(g, custom, !subscribed)
                                        else toggleLocalListener(g, custom)
                                    }
                                }
                                subscriptionButton = button
                                results.addView(button)
                                if (!standard) log("FFE1 has no standard CCCD; local listener test only; no descriptor write")
                            }
                            if (custom != null && custom.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                                val button = Button(this@MainActivity).apply {
                                    text = "Test tracker button (30s reads)"
                                    setOnClickListener {
                                        if (pollTask != null) stopPoll("user stopped") else startPoll(g, custom)
                                    }
                                }
                                pollButton = button
                                results.addView(button)
                            }
                        }
                        g.services.forEach { service ->
                            log("Service ${service.uuid}")
                            results.addView(TextView(this@MainActivity).apply {
                                text = "\nSERVICE ${service.uuid}"
                            })
                            service.characteristics.forEach { ch ->
                                val props = properties(ch)
                                log("  ${ch.uuid}: $props")
                                ch.descriptors.forEach { descriptor -> log("    Descriptor ${descriptor.uuid}") }
                                results.addView(TextView(this@MainActivity).apply {
                                    text = "${ch.uuid}\n$props"
                                    textSize = 12f
                                })
                                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                                    results.addView(Button(this@MainActivity).apply {
                                        text = if (service.uuid == batteryService && ch.uuid == batteryCharacteristic)
                                            "Read battery level" else "Read ${ch.uuid.toString().take(8)}"
                                        setOnClickListener { read(g, ch) }
                                    })
                                }
                            }
                        }
                    }
                }

                override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, statusCode: Int) {
                    handler.post {
                        if (gatt !== g || ch.uuid != alertCharacteristic) return@post
                        val level = pendingAlert ?: return@post
                        pendingAlert = null
                        finishOperation()
                        log("Alert write callback: level=$level, status=$statusCode (no remote acknowledgement)")
                        if (statusCode == BluetoothGatt.GATT_SUCCESS) {
                            report("Alert level $level sent. Check the physical tracker.")
                        } else report("Alert write failed (status $statusCode).")
                    }
                }

                override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, statusCode: Int) {
                    handler.post {
                        if (gatt !== g || descriptor.uuid != cccdUuid) return@post
                        val request = pendingSubscription ?: return@post
                        if (descriptor.characteristic !== request.first) return@post
                        pendingSubscription = null
                        finishOperation()
                        log("FFE1 CCCD write: enable=${request.second}, status=$statusCode")
                        if (statusCode == BluetoothGatt.GATT_SUCCESS) {
                            subscribed = request.second
                            // Keep local notifications enabled until the remote unsubscribe succeeds.
                            if (!subscribed) {
                                try { g.setCharacteristicNotification(request.first, false) }
                                catch (e: Exception) { log("Local unsubscribe error: ${e.message}") }
                            }
                            subscriptionButton?.text = if (subscribed) "Stop listening (FFE1)" else "Listen for tracker button (FFE1)"
                            report(if (subscribed) "Listening for FFE1 notifications. Press your tracker button." else "FFE1 listener stopped.")
                        } else {
                            try { g.setCharacteristicNotification(request.first, subscribed) }
                            catch (e: Exception) { log("Local notification rollback error: ${e.message}") }
                            report("Subscription failed (status $statusCode).")
                        }
                    }
                }

                @Suppress("DEPRECATION")
                override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
                    handleNotification(g, ch, ch.value?.copyOf() ?: byteArrayOf())
                }

                override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
                    handleNotification(g, ch, value.copyOf())
                }

                @Suppress("DEPRECATION")
                override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, statusCode: Int) {
                    handleRead(g, ch, ch.value?.copyOf() ?: byteArrayOf(), statusCode)
                }

                override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, statusCode: Int) {
                    handleRead(g, ch, value.copyOf(), statusCode)
                }
            }, BluetoothDevice.TRANSPORT_LE)
            gatt = session
            log("connectGatt returned ${session != null}")
            if (session == null) { closeGatt(); report("Android returned no GATT connection."); return }
            val timeout = Runnable {
                if (gatt === session) { closeGatt(); report("Connection/service discovery timed out after 25 seconds.") }
            }
            connectionTimeout = timeout
            handler.postDelayed(timeout, 25_000L)
        } catch (e: Exception) {
            closeGatt()
            report("Connection error: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun properties(ch: BluetoothGattCharacteristic): String {
        val names = mutableListOf<String>()
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) names.add("READ")
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) names.add("WRITE")
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) names.add("WRITE_NO_RESPONSE")
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) names.add("NOTIFY")
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) names.add("INDICATE")
        return "${names.joinToString().ifBlank { "No common properties" }} (0x${ch.properties.toString(16)})"
    }

    private fun hex(value: ByteArray) = value.joinToString(" ") { "%02X".format(it.toInt() and 0xff) }

    private fun finishOperation() {
        readTimeout?.let { handler.removeCallbacks(it) }
        readTimeout = null
        readBusy = false
    }

    private fun operationTimeout(g: BluetoothGatt, label: String) {
        val timeout = Runnable {
            if (gatt === g && readBusy) {
                closeGatt()
                report("$label timed out; reconnect before retrying.")
            }
        }
        readTimeout = timeout
        handler.postDelayed(timeout, 10_000L)
    }

    @Suppress("DEPRECATION")
    private fun writeAlert(g: BluetoothGatt, ch: BluetoothGattCharacteristic, level: Int) {
        if (gatt !== g) { report("Not connected. Scan and reconnect."); return }
        if (readBusy) { report("Another GATT operation is in progress."); return }
        if (level !in 0..2 || ch.uuid != alertCharacteristic || ch.service.uuid != alertService ||
            ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE == 0) return
        try {
            val payload = byteArrayOf(level.toByte())
            val writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            pendingAlert = level
            readBusy = true
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                val code = g.writeCharacteristic(ch, payload, writeType)
                log("Alert level $level write submitted: Android result=$code, value=${hex(payload)}")
                code == BluetoothStatusCodes.SUCCESS
            } else {
                ch.writeType = writeType
                ch.value = payload
                val ok = g.writeCharacteristic(ch)
                log("Alert level $level write submitted: accepted=$ok, value=${hex(payload)}")
                ok
            }
            if (!accepted) {
                pendingAlert = null
                finishOperation()
                report("Android rejected the alert write.")
                return
            }
            report("Alert level $level submitted. Check the tracker.")
            operationTimeout(g, "Alert write")
        } catch (e: Exception) {
            pendingAlert = null
            finishOperation()
            report("Alert write error: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun subscribe(g: BluetoothGatt, ch: BluetoothGattCharacteristic, enable: Boolean) {
        if (gatt !== g) { report("Not connected. Scan and reconnect."); return }
        if (readBusy) { report("Another GATT operation is in progress."); return }
        val descriptor = ch.getDescriptor(cccdUuid)
        if (descriptor == null) { report("FFE1 has no notification descriptor."); return }
        try {
            if (enable && !g.setCharacteristicNotification(ch, true)) {
                report("Android could not enable local notifications.")
                return
            }
            val payload = if (enable) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            pendingSubscription = Pair(ch, enable)
            readBusy = true
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                val code = g.writeDescriptor(descriptor, payload)
                log("FFE1 subscribe=$enable: descriptor write result=$code")
                code == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = payload
                val ok = g.writeDescriptor(descriptor)
                log("FFE1 subscribe=$enable: descriptor write accepted=$ok")
                ok
            }
            if (!accepted) {
                pendingSubscription = null
                finishOperation()
                g.setCharacteristicNotification(ch, subscribed)
                report("Android rejected the notification subscription.")
                return
            }
            operationTimeout(g, "Notification subscription")
        } catch (e: Exception) {
            pendingSubscription = null
            finishOperation()
            try { g.setCharacteristicNotification(ch, subscribed) } catch (_: Exception) {}
            report("Notification subscription error: ${e.message}")
        }
    }

    private fun toggleLocalListener(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (gatt !== g) { report("Not connected. Scan and reconnect."); return }
        if (readBusy) { report("Another GATT operation is in progress."); return }
        try {
            val enable = !subscribed
            val accepted = g.setCharacteristicNotification(ch, enable)
            log("FFE1 local listener enable=$enable accepted=$accepted; no descriptor write")
            if (!accepted) { report("Android rejected local notification registration."); return }
            subscribed = enable
            subscriptionButton?.text = if (enable) "Stop local FFE1 listener" else "Test local FFE1 notifications"
            report(if (enable) "Local FFE1 listener enabled. Press tracker button; remote notifications not guaranteed." else "Local listener stopped.")
        } catch (e: Exception) { report("Local listener error: ${e.message}") }
    }

    @Suppress("DEPRECATION")
    private fun startPoll(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (gatt !== g) { report("Not connected. Scan and reconnect."); return }
        if (readBusy || pollInFlight) { report("Another GATT operation is in progress."); return }
        pollCount = 0
        pollChanges = 0
        pollLast = null
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        val task = object : Runnable {
            override fun run() {
                if (pollTask !== this) return
                if (gatt !== g || SystemClock.elapsedRealtime() >= deadline) {
                    stopPoll("test finished")
                    return
                }
                if (!readBusy) {
                    try {
                        readBusy = g.readCharacteristic(ch)
                        if (readBusy) {
                            pollInFlight = true
                            operationTimeout(g, "FFE1 poll read")
                        } else log("FFE1 poll read rejected by Android")
                    } catch (e: Exception) {
                        finishOperation()
                        stopPoll("read error: ${e.message}")
                        return
                    }
                }
                handler.postDelayed(this, 500L)
            }
        }
        pollTask = task
        pollButton?.text = "Stop button read test"
        report("FFE1 polling for 30s (500ms attempts). Press, then hold tracker button. Read-only test.")
        handler.post(task)
    }

    private fun stopPoll(reason: String) {
        val task = pollTask ?: return
        handler.removeCallbacks(task)
        pollTask = null
        pollButton?.text = "Test tracker button (30s reads)"
        report("FFE1 polling stopped: $reason; $pollCount successful reads, $pollChanges changes; last=${pollLast ?: "none"}.")
    }

    private fun handleNotification(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
        handler.post {
            if (gatt !== g || ch.uuid != customCharacteristic) return@post
            report("FFE1 notification: ${hex(value)}")
        }
    }

    @Suppress("DEPRECATION")
    private fun read(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (gatt !== g) { report("Not connected. Scan and reconnect."); return }
        if (readBusy) { report("Another GATT operation is in progress."); return }
        try {
            readBusy = g.readCharacteristic(ch)
            log("Read ${ch.uuid}: started=$readBusy")
            if (!readBusy) { report("Android did not start the read."); return }
            val timeout = Runnable {
                if (gatt === g && readBusy) {
                    closeGatt()
                    report("Read timed out; reconnect before trying again.")
                }
            }
            readTimeout = timeout
            handler.postDelayed(timeout, 10_000L)
        } catch (e: Exception) {
            readBusy = false
            report("Read error: ${e.message}")
        }
    }

    private fun handleRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, statusCode: Int) {
        handler.post {
            if (gatt !== g) return@post
            if (pendingAlert != null || pendingSubscription != null) return@post
            finishOperation()
            if (pollInFlight && ch.uuid == customCharacteristic) {
                pollInFlight = false
                if (pollTask == null) return@post
                if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                    log("FFE1 poll read failed: status=$statusCode")
                    return@post
                }
                val current = hex(value)
                pollCount++
                val previous = pollLast
                pollLast = current
                if (previous == null) report("FFE1 poll baseline: $current")
                else if (previous != current) {
                    pollChanges++
                    report("FFE1 poll change: $previous -> $current")
                } else if (pollCount % 10 == 0) log("FFE1 poll: $pollCount reads, unchanged=$current")
                return@post
            }
            log("Read result ${ch.uuid}: status=$statusCode, value=${hex(value)}")
            if (statusCode != BluetoothGatt.GATT_SUCCESS) report("Read failed (status $statusCode).")
            else if (ch.uuid == batteryCharacteristic && value.isNotEmpty()) {
                report("Battery: ${value[0].toInt() and 0xff}%")
            } else report("Read ${ch.uuid}: ${hex(value)}")
        }
    }

    override fun onStop() {
        stopPoll("activity left foreground")
        stopScan("Activity left foreground")
        super.onStop()
    }

    override fun onDestroy() {
        stopScan("Activity destroyed")
        closeGatt()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
