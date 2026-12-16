package com.pdabluetoothapp.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import org.json.JSONArray

/**
 * RN画面（初回セットアップ／状態確認）専用のネイティブモジュール。
 * 日常のBluetooth操作はブラウザからのHTTP APIで完結させ、
 * このモジュールは起動・停止・状態取得だけを担当します。
 */
class BridgeModule(reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    private val core = BluetoothCore(reactContext)

    override fun getName(): String = "Bridge"

    @ReactMethod
    fun getStatus(promise: Promise) {
        val context = reactApplicationContext
        val status = Arguments.createMap()
        status.putBoolean("serviceRunning", BridgeService.isRunning())
        status.putInt("port", BridgeService.DEFAULT_PORT)
        status.putBoolean("bluetoothPresent", core.isAdapterPresent())
        status.putBoolean("bluetoothEnabled", core.isBluetoothEnabled())
        val service = BridgeService.getInstance()
        status.putInt(
            "activeSessions",
            service?.getJobManager()?.getActiveSessionCount() ?: 0,
        )
        status.putBoolean("hasScanPermission", BluetoothPermissions.hasScan(context))
        status.putBoolean("hasConnectPermission", BluetoothPermissions.hasConnect(context))
        status.putBoolean(
            "hasNotificationPermission",
            BluetoothPermissions.hasNotifications(context),
        )

        val missing = Arguments.createArray()
        for (permission in BluetoothPermissions.missingEssential(context)) {
            missing.pushString(permission)
        }
        status.putArray("missingPermissions", missing)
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

    /** Android側でペアリング済みの機器一覧をJSON文字列で返します（JS側でパースします）。 */
    @ReactMethod
    fun getBondedDevicesJson(promise: Promise) {
        val devices: JSONArray = core.getBondedDevicesJson()
        promise.resolve(devices.toString())
    }

    /** 最近のログをJSON文字列で返します（JS側でパースします）。 */
    @ReactMethod
    fun getLogsJson(promise: Promise) {
        val logs: JSONArray = BridgeLog.snapshotJson()
        promise.resolve(logs.toString())
    }
}
