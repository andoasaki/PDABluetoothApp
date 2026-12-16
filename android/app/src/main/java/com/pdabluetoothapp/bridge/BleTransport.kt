package com.pdabluetoothapp.bridge

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * BLE (GATT) トランスポート。
 *
 * 1回の操作ごとに接続し、サービスを探索して、
 * リクエストで指定されたUUIDのキャラクタリスティクスを使います。
 * UUIDの特定は POST /devices/inspect で行い、結果の保存はWeb側DBの責務です。
 * ブリッジ側でUUIDを推定することはしません。
 */
class BleTransport(
    context: Context,
    private val adapter: BluetoothAdapter?,
    private val address: String,
    serviceUuidText: String?,
    writeUuidText: String?,
    notifyUuidText: String?,
) : Transport("ble") {

    companion object {
        private val CCCD_UUID: UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private fun parseUuid(text: String?): UUID? {
            if (text == null) {
                return null
            }
            return try {
                UUID.fromString(text.trim())
            } catch (e: IllegalArgumentException) {
                null
            }
        }

        private fun emptyToNull(value: String?): String? {
            if (value == null || value.trim().isEmpty()) {
                return null
            }
            return value.trim()
        }

        private fun sleepQuietly(millis: Long) {
            try {
                Thread.sleep(millis)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private val context: Context = context.applicationContext
    private val serviceUuidText: String? = emptyToNull(serviceUuidText)
    private val writeUuidText: String? = emptyToNull(writeUuidText)
    private val notifyUuidText: String? = emptyToNull(notifyUuidText)

    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null

    @Volatile
    private var mtu = 23

    @Volatile
    private var connected = false

    @Volatile
    private var closed = false

    private var connectLatch: CountDownLatch? = null
    private var discoverLatch: CountDownLatch? = null
    private var mtuLatch: CountDownLatch? = null
    private var descriptorLatch: CountDownLatch? = null

    @Volatile
    private var servicesDiscovered = false
    private val writeDone = Semaphore(0)
    private val writeLock = Any()

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true
                BridgeLog.add("BLE connected status=$status $address")
                connectLatch?.countDown()
                // 接続直後にサービス探索を開始します
                try {
                    gatt.discoverServices()
                } catch (e: RuntimeException) {
                    markReaderFailed("discoverServices failed: ${e.message}")
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false
                connectLatch?.countDown()
                discoverLatch?.countDown()
                if (!closed) {
                    BridgeLog.add("BLE disconnected status=$status $address")
                    // gattserverdisconnected 相当の通知
                    notifyUnexpectedDisconnect(
                        "BLE disconnected status=$status to $address",
                    )
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            servicesDiscovered = status == BluetoothGatt.GATT_SUCCESS
            BridgeLog.add("BLE services discovered status=$status")
            discoverLatch?.countDown()
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtuValue: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mtu = mtuValue
                BridgeLog.add("BLE MTU = $mtuValue")
            }
            mtuLatch?.countDown()
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = characteristic.value
            if (value != null && value.isNotEmpty()) {
                appendData(value)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (value.isNotEmpty()) {
                appendData(value)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            writeDone.release()
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BridgeLog.add("BLE write completed with status=$status")
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            descriptorLatch?.countDown()
        }
    }

    @Throws(BtException::class)
    override fun connect() {
        if (adapter == null) {
            throw BtException("connect", "Bluetooth adapter is not available")
        }
        if (!adapter.isEnabled) {
            throw BtException("connect", "Bluetooth is turned off")
        }
        if (!BluetoothPermissions.hasConnect(context)) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw BtException("connect", "Invalid Bluetooth address: $address", e)
        }

        connectLatch = CountDownLatch(1)
        discoverLatch = CountDownLatch(1)
        mtuLatch = CountDownLatch(1)
        servicesDiscovered = false
        closed = false

        try {
            gatt = device.connectGatt(
                context,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE,
            )
        } catch (e: RuntimeException) {
            throw BtException("connect", "connectGatt failed: ${e.message}", e)
        }
        val currentGatt = gatt ?: throw BtException("connect", "connectGatt returned null")

        val connectedInTime = try {
            connectLatch?.await(15, TimeUnit.SECONDS) ?: false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw BtException("connect", "BLE connect interrupted", e)
        }
        if (!connectedInTime) {
            throw BtException("connect", "BLE connect timeout to $address")
        }
        if (!connected) {
            throw BtException("connect", "BLE connect failed to $address")
        }

        val discoveredInTime = try {
            discoverLatch?.await(15, TimeUnit.SECONDS) ?: false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw BtException("discover", "BLE service discovery interrupted", e)
        }
        if (!discoveredInTime || !servicesDiscovered) {
            throw BtException("discover", "BLE service discovery failed to $address")
        }

        selectCharacteristics(currentGatt)

        // MTU交渉（失敗しても標準のまま続行します）
        try {
            if (currentGatt.requestMtu(512)) {
                mtuLatch?.await(2, TimeUnit.SECONDS)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            BridgeLog.add("BLE requestMtu interrupted (ignored)")
        } catch (e: RuntimeException) {
            BridgeLog.add("BLE requestMtu failed (ignored): ${e.message}")
        }

        enableNotificationsIfNeeded(currentGatt)
        BridgeLog.add("BLE ready: ${describeSelected()}")
    }

    @Throws(BtException::class)
    private fun selectCharacteristics(currentGatt: BluetoothGatt) {
        val services = currentGatt.services
        if (services == null || services.isEmpty()) {
            throw BtException("discover", "No GATT services found on $address")
        }

        // UUIDはリクエスト時に必ず指定されます（保存はWeb側DBで行います）。
        // 未指定の場合は推定せず、inspectで特定するよう促します。
        val presetService = parseUuid(serviceUuidText)
        val presetWrite = parseUuid(writeUuidText)
        val presetNotify = parseUuid(notifyUuidText)
        if (presetWrite == null) {
            throw BtException(
                "discover",
                "writeUuid is required for BLE. Use POST /devices/inspect to discover it. services=" +
                    describeServices(services),
            )
        }

        for (service in services) {
            if (presetService != null && presetService != service.uuid) {
                continue
            }
            if (writeCharacteristic == null) {
                writeCharacteristic = service.getCharacteristic(presetWrite)
            }
            if (presetNotify != null && notifyCharacteristic == null) {
                notifyCharacteristic = service.getCharacteristic(presetNotify)
            }
            if (writeCharacteristic != null &&
                (presetNotify == null || notifyCharacteristic != null)
            ) {
                break
            }
        }

        if (writeCharacteristic == null) {
            throw BtException(
                "discover",
                "Configured BLE write characteristic not found: $writeUuidText. services=" +
                    describeServices(services),
            )
        }
        if (presetNotify != null && notifyCharacteristic == null) {
            throw BtException(
                "discover",
                "Configured BLE notify characteristic not found: $notifyUuidText. services=" +
                    describeServices(services),
            )
        }
    }

    private fun describeServices(services: List<BluetoothGattService>): String {
        val sb = StringBuilder()
        for (s in services) {
            sb.append(s.uuid).append('[')
            for (ch in s.characteristics) {
                sb.append(ch.uuid)
                    .append("(props=")
                    .append(ch.properties)
                    .append(") ")
            }
            sb.append("] ")
        }
        return sb.toString()
    }

    private fun describeSelected(): String {
        val service = writeCharacteristic?.service?.uuid
            ?: notifyCharacteristic?.service?.uuid
            ?: "?"
        val write = writeCharacteristic?.uuid ?: "none"
        val notify = notifyCharacteristic?.uuid ?: "none"
        return "service=$service write=$write notify=$notify"
    }

    private fun enableNotificationsIfNeeded(currentGatt: BluetoothGatt) {
        val notify = notifyCharacteristic ?: return
        try {
            val enabled = currentGatt.setCharacteristicNotification(notify, true)
            if (!enabled) {
                BridgeLog.add("BLE setCharacteristicNotification returned false")
                return
            }
            val cccd = notify.getDescriptor(CCCD_UUID) ?: return
            val props = notify.properties
            val value = if ((props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            cccd.value = value
            val latch = CountDownLatch(1)
            descriptorLatch = latch
            currentGatt.writeDescriptor(cccd)
            try {
                latch.await(3, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } catch (e: RuntimeException) {
            BridgeLog.add("BLE enable notifications failed (ignored): ${e.message}")
        }
    }

    @Throws(BtException::class)
    override fun write(data: ByteArray) {
        val currentGatt = gatt
        if (currentGatt == null || !connected) {
            throw BtException("send", "BLE GATT is not connected")
        }
        val characteristic = writeCharacteristic
            ?: throw BtException("send", "No BLE writable characteristic")
        if (data.isEmpty()) {
            return
        }

        val supportsWriteResponse =
            (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val payloadLimit = maxOf(20, mtu - 3)

        synchronized(writeLock) {
            var offset = 0
            while (offset < data.size) {
                val length = minOf(payloadLimit, data.size - offset)
                val chunk = data.copyOfRange(offset, offset + length)

                var queued = false
                var attempt = 0
                while (attempt < 50 && !queued) {
                    characteristic.value = chunk
                    characteristic.writeType = if (supportsWriteResponse) {
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    } else {
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    }
                    writeDone.drainPermits()
                    queued = try {
                        currentGatt.writeCharacteristic(characteristic)
                    } catch (e: RuntimeException) {
                        false
                    }
                    if (!queued) {
                        // キュー溢れの場合は少し待って再試行します
                        sleepQuietly(20)
                    }
                    attempt++
                }
                if (!queued) {
                    if (!closed) {
                        notifyUnexpectedDisconnect(
                            "BLE write queue failed to $address at offset $offset",
                        )
                    }
                    throw BtException(
                        "send",
                        "BLE writeCharacteristic queue failed at offset $offset",
                    )
                }

                if (supportsWriteResponse) {
                    val completed = try {
                        writeDone.tryAcquire(5, TimeUnit.SECONDS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw BtException("send", "BLE write interrupted", e)
                    }
                    if (!completed) {
                        if (!closed) {
                            notifyUnexpectedDisconnect(
                                "BLE write timeout to $address at offset $offset",
                            )
                        }
                        throw BtException("send", "BLE write timeout at offset $offset")
                    }
                } else {
                    // 応答なし書き込みは間隔を空けて流します
                    sleepQuietly(10)
                }
                offset += length
            }
        }
        BridgeLog.add("BLE wrote ${data.size} bytes (mtu=$mtu)")
    }

    override fun isConnected(): Boolean {
        return connected && gatt != null && !closed
    }

    override fun close() {
        markIntentionallyClosing()
        closed = true
        val currentGatt = gatt
        if (currentGatt != null) {
            try {
                currentGatt.disconnect()
            } catch (ignored: RuntimeException) {
                // 無視します
            }
            try {
                currentGatt.close()
            } catch (ignored: RuntimeException) {
                // 無視します
            }
            // GATTキャッシュを消しておかないと再接続時に探索結果が古いままになる機種があります
            try {
                val refresh = currentGatt.javaClass.getMethod("refresh")
                refresh.invoke(currentGatt)
            } catch (ignored: Exception) {
                // リフレクション失敗は無視します
            }
            gatt = null
        }
        connected = false
    }
}
