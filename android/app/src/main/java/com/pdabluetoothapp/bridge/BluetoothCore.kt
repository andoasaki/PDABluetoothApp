package com.pdabluetoothapp.bridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Bluetoothのスキャン・ペアリング・機器一覧・デバイス解決を担当します。
 * 実際の接続と送受信は Transport 実装へ委譲します。
 */
class BluetoothCore(context: Context) {

    companion object {
        fun normalizeAddress(address: String?): String {
            return address?.trim()?.uppercase(Locale.US) ?: ""
        }

        private fun optStringOrNull(json: JSONObject, name: String): String? {
            if (!json.has(name) || json.isNull(name)) return null
            return json.optString(name)
        }

        private fun putQuiet(json: JSONObject, name: String, value: Any?) {
            try {
                json.put(name, value)
            } catch (ignored: Exception) {
                // 無視
            }
        }

        private fun sleep(millis: Long) {
            try {
                Thread.sleep(maxOf(0L, millis))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private val appContext: Context = context.applicationContext
    private val adapter: BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun isAdapterPresent(): Boolean = adapter != null

    fun isBluetoothEnabled(): Boolean {
        val currentAdapter = adapter ?: return false
        return try {
            currentAdapter.isEnabled
        } catch (e: SecurityException) {
            false
        }
    }

    /**
     * Android側でペアリング済みの機器一覧を返します。
     */
    fun getBondedDevicesJson(): JSONArray {
        val result = JSONArray()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return result
        }
        val currentAdapter = adapter ?: return result
        val bonded = try {
            currentAdapter.bondedDevices
        } catch (e: SecurityException) {
            return result
        } ?: return result
        for (device in bonded) {
            val item = JSONObject()
            putQuiet(item, "address", normalizeAddress(device.address))
            putQuiet(item, "name", safeName(device) ?: "")
            putQuiet(item, "bonded", true)
            result.put(item)
        }
        return result
    }

    /**
     * BLEスキャンとClassic探索を実行し、結果を統合して返します。
     * 各トランスポートについて timeoutMs ずつ待機します。
     */
    @Throws(BtException::class)
    fun scanDevices(timeoutMs: Long): JSONArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED
            ) {
                throw BtException("permission", "BLUETOOTH_SCAN permission is not granted")
            }
        } else if (appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw BtException("permission", "ACCESS_FINE_LOCATION permission is not granted")
        }

        val currentAdapter = adapter ?: throw BtException("scan", "Bluetooth adapter is not available")
        val enabled = try {
            currentAdapter.isEnabled
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        }
        if (!enabled) {
            throw BtException("scan", "Bluetooth is turned off")
        }

        val found = ConcurrentHashMap<String, JSONObject>()
        mergeBonded(currentAdapter, found)
        scanBle(currentAdapter, timeoutMs, found)
        scanClassic(currentAdapter, timeoutMs, found)

        val devices = JSONArray(found.values)
        BridgeLog.add("scan finished: ${devices.length()} devices")
        return devices
    }

    private fun mergeBonded(
        currentAdapter: BluetoothAdapter,
        found: MutableMap<String, JSONObject>,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val bonded = try {
            currentAdapter.bondedDevices
        } catch (e: SecurityException) {
            return
        } ?: return
        for (device in bonded) {
            val address = normalizeAddress(try {
                device.address
            } catch (e: SecurityException) {
                continue
            })
            val item = getOrCreate(found, address)
            putQuiet(item, "bonded", true)
            val name = safeName(device)
            if (!name.isNullOrEmpty()) {
                putQuiet(item, "name", name)
            }
            addTransport(item, "spp")
            addTransport(item, "ble")
        }
    }

    @Throws(BtException::class)
    private fun scanBle(
        currentAdapter: BluetoothAdapter,
        timeoutMs: Long,
        found: MutableMap<String, JSONObject>,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val scanner = try {
            currentAdapter.bluetoothLeScanner
        } catch (e: SecurityException) {
            BridgeLog.add("BLE scanner unavailable: ${e.message}")
            return
        } ?: run {
            BridgeLog.add("BLE scanner is null, skipping BLE scan")
            return
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                if (result == null) return
                val device = result.device ?: return
                val address = normalizeAddress(try {
                    device.address
                } catch (e: SecurityException) {
                    return
                })
                val item = getOrCreate(found, address)
                var name = safeName(device)
                if (name.isNullOrEmpty()) {
                    name = try {
                        result.scanRecord?.deviceName
                    } catch (e: SecurityException) {
                        null
                    }
                }
                if (!name.isNullOrEmpty()) {
                    putQuiet(item, "name", name)
                }
                putQuiet(item, "rssi", result.rssi)
                addTransport(item, "ble")
            }

            override fun onScanFailed(errorCode: Int) {
                BridgeLog.add("BLE scan failed: $errorCode")
            }
        }

        val handler = Handler(Looper.getMainLooper())
        try {
            handler.post {
                try {
                    val settings = ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build()
                    scanner.startScan(null, settings, callback)
                } catch (e: SecurityException) {
                    BridgeLog.add("BLE startScan permission denied: ${e.message}")
                } catch (e: RuntimeException) {
                    BridgeLog.add("BLE startScan failed: ${e.message}")
                }
            }
        } catch (e: RuntimeException) {
            BridgeLog.add("BLE scan post failed: ${e.message}")
            return
        }

        sleep(timeoutMs)

        try {
            handler.post {
                try {
                    scanner.stopScan(callback)
                } catch (e: SecurityException) {
                    // 無視
                } catch (ignored: RuntimeException) {
                    // 無視
                }
            }
        } catch (ignored: RuntimeException) {
            // 無視
        }
    }

    @Throws(BtException::class)
    private fun scanClassic(
        currentAdapter: BluetoothAdapter,
        timeoutMs: Long,
        found: MutableMap<String, JSONObject>,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
        } else if (appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action
                if (BluetoothDevice.ACTION_FOUND == action) {
                    @Suppress("DEPRECATION")
                    val device: BluetoothDevice? =
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (device == null) return
                    val address = normalizeAddress(try {
                        device.address
                    } catch (e: SecurityException) {
                        return
                    })
                    val item = getOrCreate(found, address)
                    val name = safeName(device)
                    if (!name.isNullOrEmpty()) {
                        putQuiet(item, "name", name)
                    }
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                    if (rssi != Short.MIN_VALUE.toInt()) {
                        putQuiet(item, "rssi", rssi)
                    }
                    addTransport(item, "spp")
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED == action) {
                    latch.countDown()
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        try {
            appContext.registerReceiver(receiver, filter)
        } catch (e: RuntimeException) {
            BridgeLog.add("Classic discovery receiver failed: ${e.message}")
            return
        }

        try {
            try {
                currentAdapter.cancelDiscovery()
            } catch (ignored: SecurityException) {
                // 無視
            }
            val started = try {
                currentAdapter.startDiscovery()
            } catch (e: SecurityException) {
                throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
            }
            if (!started) {
                BridgeLog.add("Classic startDiscovery returned false")
                return
            }
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } finally {
            try {
                currentAdapter.cancelDiscovery()
            } catch (ignored: Exception) {
                // 無視
            }
            try {
                appContext.unregisterReceiver(receiver)
            } catch (ignored: RuntimeException) {
                // 無視
            }
        }
    }

    @Throws(BtException::class)
    fun pairDevice(address: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }
        val currentAdapter = adapter
        val enabled = try {
            currentAdapter?.isEnabled == true
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        }
        if (currentAdapter == null || !enabled) {
            throw BtException("pair", "Bluetooth is not available or turned off")
        }

        val device = try {
            currentAdapter.getRemoteDevice(normalizeAddress(address))
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        } catch (e: IllegalArgumentException) {
            throw BtException("pair", "Invalid Bluetooth address: $address", e)
        }

        val initialState = try {
            device.bondState
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        }
        if (initialState == BluetoothDevice.BOND_BONDED) {
            return true
        }

        val latch = CountDownLatch(1)
        val bonded = booleanArrayOf(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(
                    BluetoothDevice.EXTRA_BOND_STATE,
                    BluetoothDevice.BOND_NONE,
                ) ?: BluetoothDevice.BOND_NONE
                if (state == BluetoothDevice.BOND_BONDED) {
                    bonded[0] = true
                    latch.countDown()
                } else if (state == BluetoothDevice.BOND_NONE) {
                    bonded[0] = false
                    latch.countDown()
                }
            }
        }
        appContext.registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        try {
            val started = try {
                device.createBond()
            } catch (e: SecurityException) {
                throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
            }
            if (!started) {
                bonded[0] = try {
                    device.bondState == BluetoothDevice.BOND_BONDED
                } catch (e: SecurityException) {
                    false
                }
                return bonded[0]
            }
            try {
                latch.await(30, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw BtException("pair", "Pairing interrupted", e)
            }
            return bonded[0]
        } finally {
            try {
                appContext.unregisterReceiver(receiver)
            } catch (ignored: RuntimeException) {
                // 無視
            }
        }
    }

    @Throws(BtException::class)
    fun validateDescriptor(
        address: String?,
        transport: String?,
        serviceUuid: String?,
        writeUuid: String?,
        notifyUuid: String?,
    ): JSONObject {
        val normalizedAddress = normalizeAddress(address)
        if (!Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}").matches(normalizedAddress)) {
            throw BtException(
                "validation",
                "address is required and must be a Bluetooth address: $address",
            )
        }
        val normalizedTransport = transport?.trim()?.lowercase(Locale.US) ?: ""
        if (normalizedTransport != "spp" && normalizedTransport != "ble") {
            throw BtException(
                "validation",
                "transport is required and must be \"spp\" or \"ble\": $transport",
            )
        }
        if (normalizedTransport == "ble" && writeUuid.isNullOrBlank()) {
            throw BtException(
                "validation",
                "writeUuid is required for BLE. Discover it with POST /devices/inspect and store it on the Web side.",
            )
        }
        val descriptor = JSONObject()
        try {
            descriptor.put("address", normalizedAddress)
            descriptor.put("transport", normalizedTransport)
            serviceUuid?.trim()?.takeIf { it.isNotEmpty() }?.let { descriptor.put("serviceUuid", it) }
            writeUuid?.trim()?.takeIf { it.isNotEmpty() }?.let { descriptor.put("writeUuid", it) }
            notifyUuid?.trim()?.takeIf { it.isNotEmpty() }?.let { descriptor.put("notifyUuid", it) }
        } catch (ignored: Exception) {
            // 無視
        }
        return descriptor
    }

    @Throws(BtException::class)
    fun inspectBleProfile(address: String): JSONObject {
        return BleInspector.inspect(appContext, adapter, normalizeAddress(address))
    }

    @Throws(BtException::class)
    fun createTransport(entry: JSONObject): Transport {
        val currentAdapter = adapter ?: throw BtException("connect", "Bluetooth adapter is not available")
        val address = normalizeAddress(entry.optString("address", ""))
        if (address.isEmpty()) {
            throw BtException("connect", "Device address is empty")
        }
        val transport = entry.optString("transport", "").trim().lowercase(Locale.US)
        val serviceUuid = optStringOrNull(entry, "serviceUuid")
        val writeUuid = optStringOrNull(entry, "writeUuid")
        val notifyUuid = optStringOrNull(entry, "notifyUuid")
        return when (transport) {
            "ble" -> BleTransport(appContext, currentAdapter, address, serviceUuid, writeUuid, notifyUuid)
            "spp" -> SppTransport(appContext, currentAdapter, address)
            else -> throw BtException("validation", "transport must be \"spp\" or \"ble\": $transport")
        }
    }

    private fun getOrCreate(map: MutableMap<String, JSONObject>, address: String): JSONObject {
        return map.getOrPut(address) {
            JSONObject().apply {
                try {
                    put("address", address)
                    put("name", "")
                    put("bonded", false)
                    put("transports", JSONArray())
                } catch (ignored: Exception) {
                    // 無視
                }
            }
        }
    }

    private fun addTransport(item: JSONObject, transport: String) {
        var transports = item.optJSONArray("transports")
        if (transports == null) {
            transports = JSONArray()
            try {
                item.put("transports", transports)
            } catch (ignored: Exception) {
                return
            }
        }
        for (i in 0 until transports.length()) {
            if (transports.optString(i) == transport) return
        }
        transports.put(transport)
    }

    private fun safeName(device: BluetoothDevice): String? {
        return try {
            device.name
        } catch (e: SecurityException) {
            null
        }
    }
}
