package uk.co.fullcircle.trackerinspector

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.*
import java.util.UUID

class MainActivity : Activity() {
    private val batteryService = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val batteryCharacteristic = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    private val alertService = UUID.fromString("00001802-0000-1000-8000-00805f9b34fb")
    private val customService = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private lateinit var scanButton: Button
    private val seen = mutableSetOf<String>()
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var scanning = false

    private fun hasPermissions(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 10)
        return missing.isEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 20, 20, 20) }
        status = TextView(this).apply { text = "Ready. Scan for your tracker."; textSize = 16f }
        scanButton = Button(this).apply { text = "Scan for Bluetooth devices"; setOnClickListener { startScan() } }
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(results) }
        root.addView(status)
        root.addView(scanButton)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (Build.VERSION.SDK_INT < 31 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 10)
    }

    private fun startScan() {
        if (!hasPermissions()) return
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) { status.text = "Bluetooth is switched off."; return }
        scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            status.text = "BLE scanner unavailable. Check that Bluetooth is enabled, then restart the phone."
            return
        }
        seen.clear()
        results.removeAllViews()
        status.text = "Scanning for 15 seconds…"
        scanButton.isEnabled = false
        scanning = true
        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0)
                .build()
            scanner?.startScan(null, settings, scanCallback)
        }
        catch (_: SecurityException) {
            status.text = "Bluetooth permission denied."
            scanButton.isEnabled = true
            scanning = false
            return
        }
        results.postDelayed({
            if (scanning) {
                try { scanner?.stopScan(scanCallback) } catch (_: SecurityException) {}
                scanning = false
                scanButton.isEnabled = true
                status.text = if (seen.isEmpty())
                    "Scan complete: Android delivered 0 BLE devices. Check Nearby devices permission and Bluetooth, then try again."
                else
                    "Scan complete: ${seen.size} device(s) found. Select one to inspect its GATT services."
            }
        }, 15_000)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            if (!seen.add(device.address)) return
            runOnUiThread {
                val name = result.scanRecord?.deviceName ?: try { device.name } catch (_: SecurityException) { null } ?: "(unnamed device)"
                val advertised = result.scanRecord?.serviceUuids?.joinToString { it.uuid.toString() } ?: "No advertised service UUIDs"
                results.addView(Button(this@MainActivity).apply {
                    text = "$name\n${device.address}   RSSI ${result.rssi} dBm\n$advertised"
                    textSize = 12f
                    setOnClickListener { connect(device, name, result.rssi) }
                })
            }
        }
        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnUiThread {
                status.text = "Scan failed (code $errorCode)."
                scanButton.isEnabled = true
                scanning = false
            }
        }
    }

    private fun connect(device: BluetoothDevice, name: String, rssi: Int) {
        if (!hasPermissions()) return
        try {
            gatt?.disconnect()
            gatt?.close()
            status.text = "Connecting to $name…"
            gatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
                    runOnUiThread {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            status.text = "Connected to $name. Discovering services…"
                            g.discoverServices()
                        } else status.text = "Disconnected (GATT status $statusCode)."
                    }
                }

                override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
                    runOnUiThread {
                        results.removeAllViews()
                        if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                            status.text = "Service discovery failed (status $statusCode)."
                            return@runOnUiThread
                        }
                        status.text = "Connected: $name\nRSSI at scan: $rssi dBm\nServices: ${g.services.size}\nNo commands or writes have been sent."
                        g.services.forEach { service ->
                            results.addView(TextView(this@MainActivity).apply {
                                text = "\nSERVICE  ${service.uuid}\n${if (service.type == BluetoothGattService.SERVICE_TYPE_PRIMARY) "Primary" else "Secondary"}"
                                textSize = 14f
                            })
                            service.characteristics.forEach { ch ->
                                val props = mutableListOf<String>()
                                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) props.add("READ")
                                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) props.add("WRITE")
                                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) props.add("WRITE_NO_RESPONSE")
                                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) props.add("NOTIFY")
                                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) props.add("INDICATE")
                                results.addView(TextView(this@MainActivity).apply {
                                    text = "  ${ch.uuid}\n  ${props.joinToString().ifBlank { "No common properties" }}"
                                    textSize = 12f
                                })
                                if (service.uuid == batteryService && ch.uuid == batteryCharacteristic &&
                                    ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                                    results.addView(Button(this@MainActivity).apply {
                                        text = "Read battery level (standard read)"
                                        setOnClickListener {
                                            try { @Suppress("DEPRECATION") g.readCharacteristic(ch) }
                                            catch (_: SecurityException) { status.text = "Bluetooth permission denied." }
                                        }
                                    })
                                }
                                if (service.uuid == alertService || service.uuid == customService || ch.uuid.toString().startsWith("0000ffe")) {
                                    results.addView(TextView(this@MainActivity).apply {
                                        text = "Tracker-related UUID. No writes or alarm commands are enabled."
                                        textSize = 11f
                                    })
                                }
                            }
                        }
                    }
                }

                @Suppress("DEPRECATION")
                override fun onCharacteristicRead(
                    g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, statusCode: Int
                ) {
                    val value = characteristic.value ?: byteArrayOf()
                    runOnUiThread {
                        val message = if (characteristic.uuid == batteryCharacteristic && value.isNotEmpty())
                            "Battery: ${value[0].toInt() and 0xff}%"
                        else "Read ${characteristic.uuid}: ${value.joinToString(" ") { "%02X".format(it) }}"
                        status.text = if (statusCode == BluetoothGatt.GATT_SUCCESS) message else "Read failed (status $statusCode)."
                        Toast.makeText(this@MainActivity, status.text, Toast.LENGTH_LONG).show()
                    }
                }

                override fun onCharacteristicRead(
                    g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, statusCode: Int
                ) {
                    runOnUiThread {
                        val message = if (characteristic.uuid == batteryCharacteristic && value.isNotEmpty())
                            "Battery: ${value[0].toInt() and 0xff}%"
                        else "Read ${characteristic.uuid}: ${value.joinToString(" ") { "%02X".format(it) }}"
                        status.text = if (statusCode == BluetoothGatt.GATT_SUCCESS) message else "Read failed (status $statusCode)."
                        Toast.makeText(this@MainActivity, status.text, Toast.LENGTH_LONG).show()
                    }
                }
            }, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) { status.text = "Bluetooth permission denied." }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { if (scanning) scanner?.stopScan(scanCallback) } catch (_: SecurityException) {}
        try { gatt?.close() } catch (_: SecurityException) {}
    }
}
