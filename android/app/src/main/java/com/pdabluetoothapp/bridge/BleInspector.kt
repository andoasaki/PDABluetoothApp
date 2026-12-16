package com.pdabluetoothapp.bridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BLE機器へ一時接続し、GATTのサービス／特性一覧を返します。
 * 結果は保存しません。
 */
object BleInspector {

    @Throws(BtException::class)
    fun inspect(context: Context, adapter: BluetoothAdapter?, address: String): JSONObject {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }

        val currentAdapter = adapter ?: throw BtException("connect", "Bluetooth adapter is not available")
        val enabled = try {
            currentAdapter.isEnabled
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        }
        if (!enabled) {
            throw BtException("connect", "Bluetooth is turned off")
        }

        val device = try {
            currentAdapter.getRemoteDevice(address)
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        } catch (e: IllegalArgumentException) {
            throw BtException("connect", "Invalid Bluetooth address: $address", e)
        }

        val connectLatch = CountDownLatch(1)
        val discoverLatch = CountDownLatch(1)
        val connected = booleanArrayOf(false)
        val discovered = booleanArrayOf(false)

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected[0] = true
                    connectLatch.countDown()
                    try {
                        gatt.discoverServices()
                    } catch (ignored: SecurityException) {
                        // 権限不足時は探索失敗として扱う
                    } catch (ignored: RuntimeException) {
                        // 同上
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected[0] = false
                    connectLatch.countDown()
                    discoverLatch.countDown()
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                discovered[0] = status == BluetoothGatt.GATT_SUCCESS
                discoverLatch.countDown()
            }
        }

        var gatt: BluetoothGatt? = null
        try {
            gatt = try {
                device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            } catch (e: SecurityException) {
                throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
            } catch (e: RuntimeException) {
                throw BtException("connect", "connectGatt failed: ${e.message}", e)
            }
            if (gatt == null) {
                throw BtException("connect", "connectGatt returned null")
            }

            if (!awaitLatch(connectLatch, 15) || !connected[0]) {
                throw BtException("connect", "BLE connect failed or timeout to $address")
            }
            if (!awaitLatch(discoverLatch, 15) || !discovered[0]) {
                throw BtException("discover", "BLE service discovery failed to $address")
            }

            return buildProfile(address, gatt.services)
        } finally {
            val currentGatt = gatt
            if (currentGatt != null) {
                try {
                    currentGatt.disconnect()
                } catch (ignored: SecurityException) {
                    // 無視
                } catch (ignored: RuntimeException) {
                    // 無視
                }
                try {
                    currentGatt.close()
                } catch (ignored: SecurityException) {
                    // 無視
                } catch (ignored: RuntimeException) {
                    // 無視
                }
                try {
                    currentGatt.javaClass.getMethod("refresh").invoke(currentGatt)
                } catch (ignored: Exception) {
                    // リフレクション失敗は無視
                }
            }
        }
    }

    @Throws(BtException::class)
    private fun buildProfile(
        address: String,
        services: List<BluetoothGattService>?,
    ): JSONObject {
        val profile = JSONObject()
        try {
            profile.put("address", address)
            val servicesJson = JSONArray()
            for (service in services.orEmpty()) {
                val serviceJson = JSONObject()
                serviceJson.put("uuid", service.uuid.toString())
                val characteristicsJson = JSONArray()
                for (characteristic in service.characteristics) {
                    val characteristicJson = JSONObject()
                    characteristicJson.put("uuid", characteristic.uuid.toString())
                    characteristicJson.put("properties", propertyArray(characteristic.properties))
                    characteristicJson.put("propertiesValue", characteristic.properties)
                    characteristicsJson.put(characteristicJson)
                }
                serviceJson.put("characteristics", characteristicsJson)
                servicesJson.put(serviceJson)
            }
            profile.put("services", servicesJson)
        } catch (e: Exception) {
            throw BtException("discover", "Failed to build BLE profile: ${e.message}", e)
        }
        BridgeLog.add("BLE inspect done: $address")
        return profile
    }

    private fun propertyArray(properties: Int): JSONArray {
        val names = JSONArray()
        val mapping = listOf(
            BluetoothGattCharacteristic.PROPERTY_BROADCAST to "broadcast",
            BluetoothGattCharacteristic.PROPERTY_READ to "read",
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE to "writeWithoutResponse",
            BluetoothGattCharacteristic.PROPERTY_WRITE to "write",
            BluetoothGattCharacteristic.PROPERTY_NOTIFY to "notify",
            BluetoothGattCharacteristic.PROPERTY_INDICATE to "indicate",
            BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE to "signedWrite",
            BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS to "extendedProperties",
        )
        for ((mask, name) in mapping) {
            if ((properties and mask) != 0) {
                names.put(name)
            }
        }
        return names
    }

    @Throws(BtException::class)
    private fun awaitLatch(latch: CountDownLatch, seconds: Long): Boolean {
        return try {
            latch.await(seconds, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw BtException("connect", "BLE operation interrupted", e)
        }
    }
}
