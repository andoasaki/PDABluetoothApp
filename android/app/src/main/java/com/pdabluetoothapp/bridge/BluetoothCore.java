package com.pdabluetoothapp.bridge;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Bluetooth全体の操作（スキャン、ペアリング、一覧、デバイス解決）を集約します。
 * 実際の接続・送受信は Transport 実装（SPP/BLE）に委譲します。
 */
public class BluetoothCore {

    private final Context context;
    private final BluetoothAdapter adapter;

    public BluetoothCore(Context context) {
        this.context = context.getApplicationContext();
        BluetoothManager manager =
                (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = manager != null ? manager.getAdapter() : null;
    }

    public boolean isAdapterPresent() {
        return adapter != null;
    }

    public boolean isBluetoothEnabled() {
        return adapter != null && adapter.isEnabled();
    }

    /**
     * Android側でペアリング済みの機器一覧を返します。
     * ブリッジは機器設定を保存しないため、ここにはOSのボンディング情報のみが入ります。
     * 各要素: {address, name, bonded: true}
     */
    public JSONArray getBondedDevicesJson() {
        JSONArray out = new JSONArray();
        if (adapter == null || !BluetoothPermissions.hasConnect(context)) {
            return out;
        }
        Set<BluetoothDevice> bonded;
        try {
            bonded = adapter.getBondedDevices();
        } catch (SecurityException e) {
            return out;
        }
        if (bonded == null) {
            return out;
        }
        for (BluetoothDevice device : bonded) {
            JSONObject item = new JSONObject();
            putQuiet(item, "address", normalizeAddress(device.getAddress()));
            String name = safeName(device);
            putQuiet(item, "name", name != null ? name : "");
            putQuiet(item, "bonded", true);
            out.put(item);
        }
        return out;
    }

    /**
     * BLEスキャンとClassic探索を順に実行し、結果を統合して返します。
     * 1トランスポートあたり timeoutMs ずつ待ちます（ジョブスレッドから呼んでください）。
     *
     * 各要素: {address, name, rssi, transports: ["spp"|"ble", ...], bonded}
     */
    public JSONArray scanDevices(long timeoutMs) throws BtException {
        if (adapter == null) {
            throw new BtException("scan", "Bluetooth adapter is not available");
        }
        if (!adapter.isEnabled()) {
            throw new BtException("scan", "Bluetooth is turned off");
        }
        if (!BluetoothPermissions.hasScan(context)) {
            throw new BtException(
                    "permission", "BLUETOOTH_SCAN permission is not granted");
        }

        Map<String, JSONObject> found = new ConcurrentHashMap<>();

        // ペアリング済み機器は探索前に一覧へ入れておきます
        mergeBonded(found);

        scanBle(timeoutMs, found);
        scanClassic(timeoutMs, found);

        JSONArray out = new JSONArray(found.values());
        BridgeLog.add("scan finished: " + out.length() + " devices");
        return out;
    }

    private void mergeBonded(Map<String, JSONObject> into) {
        if (!BluetoothPermissions.hasConnect(context)) {
            return;
        }
        Set<BluetoothDevice> bonded;
        try {
            bonded = adapter.getBondedDevices();
        } catch (SecurityException e) {
            return;
        }
        if (bonded == null) {
            return;
        }
        for (BluetoothDevice device : bonded) {
            String address = normalizeAddress(device.getAddress());
            JSONObject item = getOrCreate(into, address);
            putQuiet(item, "bonded", true);
            String name = safeName(device);
            if (name != null && !name.isEmpty()) {
                putQuiet(item, "name", name);
            }
            addTransport(item, "spp");
            addTransport(item, "ble");
        }
    }

    private void scanBle(long timeoutMs, Map<String, JSONObject> into)
            throws BtException {
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            BridgeLog.add("BLE scanner is null, skipping BLE scan");
            return;
        }

        ScanCallback callback =
                new ScanCallback() {
                    @Override
                    public void onScanResult(int callbackType, ScanResult result) {
                        if (result == null || result.getDevice() == null) {
                            return;
                        }
                        String address =
                                normalizeAddress(result.getDevice().getAddress());
                        JSONObject item = getOrCreate(into, address);
                        String name = safeName(result.getDevice());
                        if (name == null || name.isEmpty()) {
                            // アドバタイズメント側の名前も拾います
                            if (result.getScanRecord() != null) {
                                name = result.getScanRecord().getDeviceName();
                            }
                        }
                        if (name != null && !name.isEmpty()) {
                            putQuiet(item, "name", name);
                        }
                        putQuiet(item, "rssi", result.getRssi());
                        addTransport(item, "ble");
                    }

                    @Override
                    public void onScanFailed(int errorCode) {
                        BridgeLog.add("BLE scan failed: " + errorCode);
                    }
                };

        Handler handler = new Handler(Looper.getMainLooper());
        try {
            handler.post(
                    () -> {
                        try {
                            ScanSettings settings =
                                    new ScanSettings.Builder()
                                            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                                            .build();
                            scanner.startScan(null, settings, callback);
                        } catch (RuntimeException e) {
                            BridgeLog.add("BLE startScan failed: " + e.getMessage());
                        }
                    });
        } catch (RuntimeException e) {
            BridgeLog.add("BLE scan post failed: " + e.getMessage());
            return;
        }

        sleep(timeoutMs);

        try {
            handler.post(() -> {
                try {
                    scanner.stopScan(callback);
                } catch (RuntimeException ignored) {
                    // 無視します
                }
            });
        } catch (RuntimeException ignored) {
            // 無視します
        }
    }

    private void scanClassic(long timeoutMs, Map<String, JSONObject> into)
            throws BtException {
        CountDownLatch latch = new CountDownLatch(1);
        BroadcastReceiver receiver =
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        String action = intent.getAction();
                        if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                            BluetoothDevice device =
                                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                            if (device == null) {
                                return;
                            }
                            String address = normalizeAddress(device.getAddress());
                            JSONObject item = getOrCreate(into, address);
                            String name = safeName(device);
                            if (name != null && !name.isEmpty()) {
                                putQuiet(item, "name", name);
                            }
                            int rssi = intent.getShortExtra(
                                    BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE);
                            if (rssi != Short.MIN_VALUE) {
                                putQuiet(item, "rssi", rssi);
                            }
                            addTransport(item, "spp");
                        } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                            latch.countDown();
                        }
                    }
                };

        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        try {
            context.registerReceiver(receiver, filter);
        } catch (RuntimeException e) {
            BridgeLog.add("Classic discovery receiver failed: " + e.getMessage());
            return;
        }

        try {
            // 前回の探索が残っていたら止めてから開始します
            try {
                adapter.cancelDiscovery();
            } catch (SecurityException ignored) {
                // 無視します
            }
            boolean started = false;
            try {
                started = adapter.startDiscovery();
            } catch (SecurityException e) {
                throw new BtException("permission", e.getMessage(), e);
            }
            if (!started) {
                BridgeLog.add("Classic startDiscovery returned false");
                return;
            }
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } finally {
            try {
                adapter.cancelDiscovery();
            } catch (RuntimeException ignored) {
                // 無視します
            }
            try {
                context.unregisterReceiver(receiver);
            } catch (RuntimeException ignored) {
                // 無視します
            }
        }
    }

    /**
     * SPPペアリング（ボンディング）を開始し、結果が確定するまで待ちます。
     * ペアリング確認ダイアログがシステム側に表示される場合があります。
     */
    public boolean pairDevice(String address) throws BtException {
        if (adapter == null || !adapter.isEnabled()) {
            throw new BtException("pair", "Bluetooth is not available or turned off");
        }
        if (!BluetoothPermissions.hasConnect(context)) {
            throw new BtException(
                    "permission", "BLUETOOTH_CONNECT permission is not granted");
        }
        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(normalizeAddress(address));
        } catch (IllegalArgumentException e) {
            throw new BtException("pair", "Invalid Bluetooth address: " + address, e);
        }

        if (device.getBondState() == BluetoothDevice.BOND_BONDED) {
            return true;
        }

        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] bondedResult = {false};
        BroadcastReceiver receiver =
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        int state = intent.getIntExtra(
                                BluetoothDevice.EXTRA_BOND_STATE,
                                BluetoothDevice.BOND_NONE);
                        if (state == BluetoothDevice.BOND_BONDED) {
                            bondedResult[0] = true;
                            latch.countDown();
                        } else if (state == BluetoothDevice.BOND_NONE) {
                            bondedResult[0] = false;
                            latch.countDown();
                        }
                    }
                };
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        context.registerReceiver(receiver, filter);
        try {
            boolean started;
            try {
                started = device.createBond();
            } catch (SecurityException e) {
                throw new BtException("permission", e.getMessage(), e);
            }
            if (!started) {
                // 既に処理中などの場合は、状態変化を待たずに現在状態で判定します
                bondedResult[0] =
                        device.getBondState() == BluetoothDevice.BOND_BONDED;
                return bondedResult[0];
            }
            try {
                latch.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BtException("pair", "Pairing interrupted", e);
            }
            return bondedResult[0];
        } finally {
            try {
                context.unregisterReceiver(receiver);
            } catch (RuntimeException ignored) {
                // 無視します
            }
        }
    }

    /**
     * Bluetoothアドレスを大文字表記の正規形に揃えます。
     */
    public static String normalizeAddress(String address) {
        return address == null ? "" : address.trim().toUpperCase(java.util.Locale.US);
    }

    /**
     * リクエストで渡された機器設定を検証し、そのままTransport生成に渡せる形にします。
     * ブリッジは機器設定を保存しないため、addressとtransportは必須です。
     * BLEの場合はwriteUuidが必須です（POST /devices/inspect で特定した値をWeb側で保持します）。
     */
    public JSONObject validateDescriptor(
            String address,
            String transport,
            String serviceUuid,
            String writeUuid,
            String notifyUuid)
            throws BtException {
        String normalizedAddress = normalizeAddress(address);
        if (!normalizedAddress.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}")) {
            throw new BtException(
                    "validation", "address is required and must be a Bluetooth address: " + address);
        }
        String normalizedTransport =
                transport != null ? transport.trim().toLowerCase(java.util.Locale.US) : "";
        if (!"spp".equals(normalizedTransport) && !"ble".equals(normalizedTransport)) {
            throw new BtException(
                    "validation", "transport is required and must be \"spp\" or \"ble\": " + transport);
        }
        if ("ble".equals(normalizedTransport)
                && (writeUuid == null || writeUuid.trim().isEmpty())) {
            throw new BtException(
                    "validation",
                    "writeUuid is required for BLE. Discover it with POST /devices/inspect and store it on the Web side.");
        }

        JSONObject entry = new JSONObject();
        try {
            entry.put("address", normalizedAddress);
            entry.put("transport", normalizedTransport);
            if (serviceUuid != null && !serviceUuid.trim().isEmpty()) {
                entry.put("serviceUuid", serviceUuid.trim());
            }
            if (writeUuid != null && !writeUuid.trim().isEmpty()) {
                entry.put("writeUuid", writeUuid.trim());
            }
            if (notifyUuid != null && !notifyUuid.trim().isEmpty()) {
                entry.put("notifyUuid", notifyUuid.trim());
            }
        } catch (JSONException ignored) {
            // 無視します
        }
        return entry;
    }

    /**
     * BLE機器のGATTプロファイル（サービス／キャラクタリスティクス一覧）を取得します。
     * 結果は保存せず、そのままWeb側へ返却します。
     */
    public JSONObject inspectBleProfile(String address) throws BtException {
        return BleInspector.inspect(context, adapter, normalizeAddress(address));
    }

    /**
     * エントリのtransport設定に従ってTransport実装を生成します。
     */
    public Transport createTransport(JSONObject entry) throws BtException {
        if (adapter == null) {
            throw new BtException("connect", "Bluetooth adapter is not available");
        }
        String address = normalizeAddress(entry.optString("address", ""));
        if (address.isEmpty()) {
            throw new BtException("connect", "Device address is empty");
        }
        String transport = entry.optString("transport", "").trim().toLowerCase();
        String serviceUuid = entry.optString("serviceUuid", null);
        String writeUuid = entry.optString("writeUuid", null);
        String notifyUuid = entry.optString("notifyUuid", null);

        if ("ble".equals(transport)) {
            return new BleTransport(context, adapter, address, serviceUuid, writeUuid, notifyUuid);
        }
        if ("spp".equals(transport)) {
            return new SppTransport(context, adapter, address);
        }
        throw new BtException(
                "validation", "transport must be \"spp\" or \"ble\": " + transport);
    }

    private JSONObject getOrCreate(Map<String, JSONObject> map, String address) {
        JSONObject item = map.get(address);
        if (item == null) {
            item = new JSONObject();
            try {
                item.put("address", address);
                item.put("name", "");
                item.put("bonded", false);
                JSONArray transports = new JSONArray();
                item.put("transports", transports);
            } catch (JSONException ignored) {
                // 無視します
            }
            map.put(address, item);
        }
        return item;
    }

    private void addTransport(JSONObject item, String transport) {
        JSONArray transports = item.optJSONArray("transports");
        if (transports == null) {
            transports = new JSONArray();
            try {
                item.put("transports", transports);
            } catch (JSONException ignored) {
                return;
            }
        }
        for (int i = 0; i < transports.length(); i++) {
            if (transport.equals(transports.optString(i))) {
                return;
            }
        }
        transports.put(transport);
    }

    private String safeName(BluetoothDevice device) {
        try {
            return device.getName();
        } catch (SecurityException e) {
            return null;
        }
    }

    private static void putQuiet(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (JSONException ignored) {
            // 無視します
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(Math.max(0, millis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
