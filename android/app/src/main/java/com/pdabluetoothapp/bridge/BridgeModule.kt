package com.pdabluetoothapp.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod

/**
 * React Native画面（初回セットアップ・状態確認）向けのネイティブモジュール。
 * 日常のBluetooth操作はHTTP API経由で行い、こちらは起動・停止・状態取得を担当します。
 */
class BridgeModule(reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    private val bluetoothCore = BluetoothCore(reactContext)

    override fun getName(): String = "Bridge"

    @ReactMethod
    fun getStatus(promise: Promise) {
        val context = reactApplicationContext
        val status = Arguments.createMap().apply {
            putBoolean("serviceRunning", BridgeService.isRunning())
            putInt("port", BridgeService.DEFAULT_PORT)
            putBoolean("bluetoothPresent", bluetoothCore.isAdapterPresent())
            putBoolean("bluetoothEnabled", bluetoothCore.isBluetoothEnabled())
            putInt(
                "activeSessions",
                BridgeService.getInstance()?.getJobManager()?.getActiveSessionCount() ?: 0,
            )
            putBoolean("hasScanPermission", BluetoothPermissions.hasScan(context))
            putBoolean("hasConnectPermission", BluetoothPermissions.hasConnect(context))
            putBoolean(
                "hasNotificationPermission",
                BluetoothPermissions.hasNotifications(context),
            )
            putArray(
                "missingPermissions",
                Arguments.createArray().apply {
                    BluetoothPermissions.missingEssential(context).forEach { pushString(it) }
                },
            )
        }
        promise.resolve(status)
    }

    @ReactMethod
    fun startService(promise: Promise) {
        try {
            val context = reactApplicationContext
            if (!BluetoothPermissions.hasEssential(context)) {
                promise.reject(
                    "ERR_PERMISSION",
                    "Bluetooth permissions are not granted: " +
                        BluetoothPermissions.missingEssential(context),
                )
                return
            }
            BridgeService.start(context)
            promise.resolve(true)
        } catch (e: RuntimeException) {
            promise.reject("ERR_START", e.message, e)
        }
    }

    @ReactMethod
    fun stopService(promise: Promise) {
        try {
            BridgeService.stop(reactApplicationContext)
            promise.resolve(true)
        } catch (e: RuntimeException) {
            promise.reject("ERR_STOP", e.message, e)
        }
    }

    @ReactMethod
    fun getBondedDevicesJson(promise: Promise) {
        promise.resolve(bluetoothCore.getBondedDevicesJson().toString())
    }

    @ReactMethod
    fun getLogsJson(promise: Promise) {
        promise.resolve(BridgeLog.snapshotJson().toString())
    }
}
