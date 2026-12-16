package com.pdabluetoothapp.bridge

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BLE機器のGATTプロファイルを1回だけ接続して列挙し、返却します。
 * 結果は保存しません。どのUUIDを使うかの選択とDBへの登録はWeb側で行います。
 */
object BleInspector {

    /**
     * @return {address, services: [{uuid, characteristics: [{uuid, properties: [...]}]}]}
     */
    @Throws(BtException::class)
    fun inspect(context: Context, adapter: BluetoothAdapter?, address: String): JSONObject {
        val appContext = context.applicationContext
        if (adapter == null) {
            throw BtException("connect", "Bluetooth adapter is not available")
        }
        if (!adapter.isEnabled) {
            throw BtException("connect", "Bluetooth is turned off")
        }
        if (!BluetoothPermissions.hasConnect(appContext)) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }

        val device = try {
            adapter.getRemoteDevice(address)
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
                    } catch (ignored: RuntimeException) {
                        // 無視します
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
            } catch (e: RuntimeException) {
                throw BtException("connect", "connectGatt failed: ${e.message}", e)
            }
            if (gatt == null) {
                throw BtException("connect", "connectGatt returned null")
            }

            val connectedInTime = await(connectLatch, 15)
            if (!connectedInTime || !connected[0]) {
                throw BtException("connect", "BLE connect failed or timeout to $address")
            }
            val discoveredInTime = await(discoverLatch, 15)
            if (!discoveredInTime || !discovered[0]) {
                throw BtException("discover", "BLE service discovery failed to $address")
            }

            return buildProfileJson(address, gatt.services)
        } finally {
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
                try {
                    val refresh = currentGatt.javaClass.getMethod("refresh")
                    refresh.invoke(currentGatt)
                } catch (ignored: Exception) {
                    // リフレクション失敗は無視します
                }
            }
        }
    }

    @Throws(BtException::class)
    private fun buildProfileJson(
        address: String,
        services: List<BluetoothGattService>?,
    ): JSONObject {
        val profile = JSONObject()
        try {
            profile.put("address", address)
            val servicesJson = JSONArray()
            if (services != null) {
                for (service in services) {
                    val serviceJson = JSONObject()
                    serviceJson.put("uuid", service.uuid.toString())
                    val characteristicsJson = JSONArray()
                    for (characteristic in service.characteristics) {
                        val characteristicJson = JSONObject()
                        characteristicJson.put("uuid", characteristic.uuid.toString())
                        val properties = JSONArray()
                        for (property in propertyNames(characteristic.properties)) {
                            properties.put(property)
                        }
                        characteristicJson.put("properties", properties)
                        characteristicJson.put("propertiesValue", characteristic.properties)
                        characteristicsJson.put(characteristicJson)
                    }
                    serviceJson.put("characteristics", characteristicsJson)
                    servicesJson.put(serviceJson)
                }
            }
            profile.put("services", servicesJson)
        } catch (e: Exception) {
            throw BtException("discover", "Failed to build BLE profile: ${e.message}", e)
        }
        BridgeLog.add("BLE inspect done: $address")
        return profile
    }

    private fun propertyNames(properties: Int): List<String> {
        val names = ArrayList<String>()
        if ((properties and BluetoothGattCharacteristic.PROPERTY_BROADCAST) != 0) {
            names.add("broadcast")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
            names.add("read")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            names.add("writeWithoutResponse")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            names.add("write")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            names.add("notify")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            names.add("indicate")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE) != 0) {
            names.add("signedWrite")
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS) != 0) {
            names.add("extendedProperties")
        }
        return names
    }

    @Throws(BtException::class)
    private fun await(latch: CountDownLatch, timeoutSeconds: Long): Boolean {
        return try {
            latch.await(timeoutSeconds, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw BtException("connect", "BLE operation interrupted", e)
        }
    }
}
