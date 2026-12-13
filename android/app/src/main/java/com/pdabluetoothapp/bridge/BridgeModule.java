package com.pdabluetoothapp.bridge;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.bridge.Arguments;

import org.json.JSONArray;

/**
 * RN画面（初回セットアップ／状態確認）専用のネイティブモジュール。
 * 日常のBluetooth操作はブラウザからのHTTP APIで完結させ、
 * このモジュールは起動・停止・状態取得だけを担当します。
 */
public class BridgeModule extends ReactContextBaseJavaModule {

    private final BluetoothCore core;

    public BridgeModule(ReactApplicationContext reactContext) {
        super(reactContext);
        this.core = new BluetoothCore(reactContext);
    }

    @Override
    @NonNull
    public String getName() {
        return "Bridge";
    }

    @ReactMethod
    public void getStatus(Promise promise) {
        ReactApplicationContext context = getReactApplicationContext();
        WritableMap status = Arguments.createMap();
        status.putBoolean("serviceRunning", BridgeService.isRunning());
        status.putInt("port", BridgeService.DEFAULT_PORT);
        status.putBoolean("bluetoothPresent", core.isAdapterPresent());
        status.putBoolean("bluetoothEnabled", core.isBluetoothEnabled());
        BridgeService service = BridgeService.getInstance();
        status.putInt(
                "activeSessions",
                service != null && service.getJobManager() != null
                        ? service.getJobManager().getActiveSessionCount()
                        : 0);
        status.putBoolean(
                "hasScanPermission", BluetoothPermissions.hasScan(context));
        status.putBoolean(
                "hasConnectPermission", BluetoothPermissions.hasConnect(context));
        status.putBoolean(
                "hasNotificationPermission",
                BluetoothPermissions.hasNotifications(context));

        WritableArray missing = Arguments.createArray();
        for (String permission : BluetoothPermissions.missingEssential(context)) {
            missing.pushString(permission);
        }
        status.putArray("missingPermissions", missing);
        promise.resolve(status);
    }

    @ReactMethod
    public void startService(Promise promise) {
        try {
            ReactApplicationContext context = getReactApplicationContext();
            if (!BluetoothPermissions.hasEssential(context)) {
                promise.reject(
                        "ERR_PERMISSION",
                        "Bluetooth permissions are not granted: "
                                + BluetoothPermissions.missingEssential(context));
                return;
            }
            BridgeService.start(context);
            promise.resolve(true);
        } catch (RuntimeException e) {
            promise.reject("ERR_START", e.getMessage(), e);
        }
    }

    @ReactMethod
    public void stopService(Promise promise) {
        try {
            BridgeService.stop(getReactApplicationContext());
            promise.resolve(true);
        } catch (RuntimeException e) {
            promise.reject("ERR_STOP", e.getMessage(), e);
        }
    }

    /** Android側でペアリング済みの機器一覧をJSON文字列で返します（JS側でパースします）。 */
    @ReactMethod
    public void getBondedDevicesJson(Promise promise) {
        JSONArray devices = core.getBondedDevicesJson();
        promise.resolve(devices.toString());
    }

    /** 最近のログをJSON文字列で返します（JS側でパースします）。 */
    @ReactMethod
    public void getLogsJson(Promise promise) {
        JSONArray logs = BridgeLog.snapshotJson();
        promise.resolve(logs.toString());
    }
}
