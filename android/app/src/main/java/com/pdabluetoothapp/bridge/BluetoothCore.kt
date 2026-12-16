package com.pdabluetoothapp.bridge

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
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Bluetooth全体の操作（スキャン、ペアリング、一覧、デバイス解決）を集約します。
 * 実際の接続・送受信は Transport 実装（SPP/BLE）に委譲します。
 */
class BluetoothCore(context: Context) {

    companion object {
        /**
         * Bluetoothアドレスを大文字表記の正規形に揃えます。
         */
        fun normalizeAddress(address: String?): String {
            return address?.trim()?.uppercase(Locale.US) ?: ""
        }

        private fun optStringOrNull(json: JSONObject, name: String): String? {
            if (!json.has(name) || json.isNull(name)) {
                return null
            }
            return json.optString(name)
        }

        private fun putQuiet(json: JSONObject, key: String, value: Any?) {
            try {
                json.put(key, value)
            } catch (ignored: Exception) {
                // 無視します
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

    private val context: Context = context.applicationContext
    private val adapter: BluetoothAdapter? =
        (this.context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun isAdapterPresent(): Boolean = adapter != null

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    /**
     * Android側でペアリング済みの機器一覧を返します。
     * ブリッジは機器設定を保存しないため、ここにはOSのボンディング情報のみが入ります。
     * 各要素: {address, name, bonded: true}
     */
    fun getBondedDevicesJson(): JSONArray {
        val out = JSONArray()
        if (adapter == null || !BluetoothPermissions.hasConnect(context)) {
            return out
        }
        val bonded = try {
            adapter.bondedDevices
        } catch (e: SecurityException) {
            return out
        } ?: return out
        for (device in bonded) {
            val item = JSONObject()
            putQuiet(item, "address", normalizeAddress(device.address))
            val name = safeName(device)
            putQuiet(item, "name", name ?: "")
            putQuiet(item, "bonded", true)
            out.put(item)
        }
        return out
    }

    /**
     * BLEスキャンとClassic探索を順に実行し、結果を統合して返します。
     * 1トランスポートあたり timeoutMs ずつ待ちます（ジョブスレッドから呼んでください）。
     *
     * 各要素: {address, name, rssi, transports: ["spp"|"ble", ...], bonded}
     */
    @Throws(BtException::class)
    fun scanDevices(timeoutMs: Long): JSONArray {
        val currentAdapter = adapter
            ?: throw BtException("scan", "Bluetooth adapter is not available")
        if (!currentAdapter.isEnabled) {
            throw BtException("scan", "Bluetooth is turned off")
        }
        if (!BluetoothPermissions.hasScan(context)) {
            throw BtException("permission", "BLUETOOTH_SCAN permission is not granted")
        }

        val found = ConcurrentHashMap<String, JSONObject>()

        // ペアリング済み機器は探索前に一覧へ入れておきます
        mergeBonded(currentAdapter, found)

        scanBle(currentAdapter, timeoutMs, found)
        scanClassic(currentAdapter, timeoutMs, found)

        val out = JSONArray(found.values)
        BridgeLog.add("scan finished: ${out.length()} devices")
        return out
    }

    private fun mergeBonded(
        currentAdapter: BluetoothAdapter,
        into: MutableMap<String, JSONObject>,
    ) {
        if (!BluetoothPermissions.hasConnect(context)) {
            return
        }
        val bonded = try {
            currentAdapter.bondedDevices
        } catch (e: SecurityException) {
            return
        } ?: return
        for (device in bonded) {
            val address = normalizeAddress(device.address)
            val item = getOrCreate(into, address)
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
        into: MutableMap<String, JSONObject>,
    ) {
        val scanner = currentAdapter.bluetoothLeScanner
        if (scanner == null) {
            BridgeLog.add("BLE scanner is null, skipping BLE scan")
            return
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                if (result == null || result.device == null) {
                    return
                }
                val address = normalizeAddress(result.device.address)
                val item = getOrCreate(into, address)
                var name = safeName(result.device)
                if (name.isNullOrEmpty()) {
                    // アドバタイズメント側の名前も拾います
                    if (result.scanRecord != null) {
                        name = result.scanRecord?.deviceName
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
                } catch (ignored: RuntimeException) {
                    // 無視します
                }
            }
        } catch (ignored: RuntimeException) {
            // 無視します
        }
    }

    @Throws(BtException::class)
    private fun scanClassic(
        currentAdapter: BluetoothAdapter,
        timeoutMs: Long,
        into: MutableMap<String, JSONObject>,
    ) {
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val action = intent?.action
                if (BluetoothDevice.ACTION_FOUND == action) {
                    @Suppress("DEPRECATION")
                    val device: BluetoothDevice? =
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (device == null) {
                        return
                    }
                    val address = normalizeAddress(device.address)
                    val item = getOrCreate(into, address)
                    val name = safeName(device)
                    if (!name.isNullOrEmpty()) {
                        putQuiet(item, "name", name)
                    }
                    val rssi = intent.getShortExtra(
                        BluetoothDevice.EXTRA_RSSI,
                        Short.MIN_VALUE,
                    ).toInt()
                    if (rssi != Short.MIN_VALUE.toInt()) {
                        putQuiet(item, "rssi", rssi)
                    }
                    addTransport(item, "spp")
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED == action) {
                    latch.countDown()
                }
            }
        }

        val filter = IntentFilter()
        filter.addAction(BluetoothDevice.ACTION_FOUND)
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        try {
            context.registerReceiver(receiver, filter)
        } catch (e: RuntimeException) {
            BridgeLog.add("Classic discovery receiver failed: ${e.message}")
            return
        }

        try {
            // 前回の探索が残っていたら止めてから開始します
            try {
                currentAdapter.cancelDiscovery()
            } catch (ignored: SecurityException) {
                // 無視します
            }
            val started = try {
                currentAdapter.startDiscovery()
            } catch (e: SecurityException) {
                throw BtException("permission", e.message ?: "permission denied", e)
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
            } catch (ignored: RuntimeException) {
                // 無視します
            }
            try {
                context.unregisterReceiver(receiver)
            } catch (ignored: RuntimeException) {
                // 無視します
            }
        }
    }

    /**
     * SPPペアリング（ボンディング）を開始し、結果が確定するまで待ちます。
     * ペアリング確認ダイアログがシステム側に表示される場合があります。
     */
    @Throws(BtException::class)
    fun pairDevice(address: String): Boolean {
        val currentAdapter = adapter
        if (currentAdapter == null || !currentAdapter.isEnabled) {
            throw BtException("pair", "Bluetooth is not available or turned off")
        }
        if (!BluetoothPermissions.hasConnect(context)) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }
        val device = try {
            currentAdapter.getRemoteDevice(normalizeAddress(address))
        } catch (e: IllegalArgumentException) {
            throw BtException("pair", "Invalid Bluetooth address: $address", e)
        }

        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            return true
        }

        val latch = CountDownLatch(1)
        val bondedResult = booleanArrayOf(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(
                    BluetoothDevice.EXTRA_BOND_STATE,
                    BluetoothDevice.BOND_NONE,
                ) ?: BluetoothDevice.BOND_NONE
                if (state == BluetoothDevice.BOND_BONDED) {
                    bondedResult[0] = true
                    latch.countDown()
                } else if (state == BluetoothDevice.BOND_NONE) {
                    bondedResult[0] = false
                    latch.countDown()
                }
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        context.registerReceiver(receiver, filter)
        try {
            val started = try {
                device.createBond()
            } catch (e: SecurityException) {
                throw BtException("permission", e.message ?: "permission denied", e)
            }
            if (!started) {
                // 既に処理中などの場合は、状態変化を待たずに現在状態で判定します
                bondedResult[0] = device.bondState == BluetoothDevice.BOND_BONDED
                return bondedResult[0]
            }
            try {
                latch.await(30, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw BtException("pair", "Pairing interrupted", e)
            }
            return bondedResult[0]
        } finally {
            try {
                context.unregisterReceiver(receiver)
            } catch (ignored: RuntimeException) {
                // 無視します
            }
        }
    }

    /**
     * リクエストで渡された機器設定を検証し、そのままTransport生成に渡せる形にします。
     * ブリッジは機器設定を保存しないため、addressとtransportは必須です。
     * BLEの場合はwriteUuidが必須です（POST /devices/inspect で特定した値をWeb側で保持します）。
     */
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

        val entry = JSONObject()
        try {
            entry.put("address", normalizedAddress)
            entry.put("transport", normalizedTransport)
            if (!serviceUuid.isNullOrBlank()) {
                entry.put("serviceUuid", serviceUuid.trim())
            }
            if (!writeUuid.isNullOrBlank()) {
                entry.put("writeUuid", writeUuid.trim())
            }
            if (!notifyUuid.isNullOrBlank()) {
                entry.put("notifyUuid", notifyUuid.trim())
            }
        } catch (ignored: Exception) {
            // 無視します
        }
        return entry
    }

    /**
     * BLE機器のGATTプロファイル（サービス/キャラクタリスティクス一覧）を取得します。
     * 結果は保存せず、そのままWeb側へ返却します。
     */
    @Throws(BtException::class)
    fun inspectBleProfile(address: String): JSONObject {
        return BleInspector.inspect(context, adapter, normalizeAddress(address))
    }

    /**
     * エントリのtransport設定に従ってTransport実装を生成します。
     */
    @Throws(BtException::class)
    fun createTransport(entry: JSONObject): Transport {
        val currentAdapter = adapter
            ?: throw BtException("connect", "Bluetooth adapter is not available")
        val address = normalizeAddress(entry.optString("address", ""))
        if (address.isEmpty()) {
            throw BtException("connect", "Device address is empty")
        }
        val transport = entry.optString("transport", "").trim().lowercase(Locale.US)
        val serviceUuid = optStringOrNull(entry, "serviceUuid")
        val writeUuid = optStringOrNull(entry, "writeUuid")
        val notifyUuid = optStringOrNull(entry, "notifyUuid")

        if (transport == "ble") {
            return BleTransport(
                context,
                currentAdapter,
                address,
                serviceUuid,
                writeUuid,
                notifyUuid,
            )
        }
        if (transport == "spp") {
            return SppTransport(context, currentAdapter, address)
        }
        throw BtException("validation", "transport must be \"spp\" or \"ble\": $transport")
    }

    private fun getOrCreate(
        map: MutableMap<String, JSONObject>,
        address: String,
    ): JSONObject {
        var item = map[address]
        if (item == null) {
            item = JSONObject()
            try {
                item.put("address", address)
                item.put("name", "")
                item.put("bonded", false)
                val transports = JSONArray()
                item.put("transports", transports)
            } catch (ignored: Exception) {
                // 無視します
            }
            map[address] = item
        }
        return item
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
            if (transport == transports.optString(i)) {
                return
            }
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
