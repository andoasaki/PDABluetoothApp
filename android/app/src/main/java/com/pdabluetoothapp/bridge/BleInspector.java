package com.pdabluetoothapp.bridge;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * BLE機器のGATTプロファイルを1回だけ接続して列挙し、返却します。
 * 結果は保存しません。どのUUIDを使うかの選択とDBへの登録はWeb側で行います。
 */
public final class BleInspector {

    private BleInspector() {
    }

    /**
     * @return {address, services: [{uuid, characteristics: [{uuid, properties: [...]}]}]}
     */
    public static JSONObject inspect(Context context, BluetoothAdapter adapter, String address)
            throws BtException {
        Context appContext = context.getApplicationContext();
        if (adapter == null) {
            throw new BtException("connect", "Bluetooth adapter is not available");
        }
        if (!adapter.isEnabled()) {
            throw new BtException("connect", "Bluetooth is turned off");
        }
        if (!BluetoothPermissions.hasConnect(appContext)) {
            throw new BtException(
                    "permission", "BLUETOOTH_CONNECT permission is not granted");
        }

        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(address);
        } catch (IllegalArgumentException e) {
            throw new BtException("connect", "Invalid Bluetooth address: " + address, e);
        }

        CountDownLatch connectLatch = new CountDownLatch(1);
        CountDownLatch discoverLatch = new CountDownLatch(1);
        final boolean[] connected = {false};
        final boolean[] discovered = {false};

        BluetoothGattCallback callback =
                new BluetoothGattCallback() {
                    @Override
                    public void onConnectionStateChange(
                            BluetoothGatt gatt, int status, int newState) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            connected[0] = true;
                            connectLatch.countDown();
                            try {
                                gatt.discoverServices();
                            } catch (RuntimeException ignored) {
                                // 無視します
                            }
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            connected[0] = false;
                            connectLatch.countDown();
                            discoverLatch.countDown();
                        }
                    }

                    @Override
                    public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                        discovered[0] = (status == BluetoothGatt.GATT_SUCCESS);
                        discoverLatch.countDown();
                    }
                };

        BluetoothGatt gatt = null;
        try {
            try {
                gatt = device.connectGatt(
                        appContext, false, callback, BluetoothDevice.TRANSPORT_LE);
            } catch (RuntimeException e) {
                throw new BtException("connect", "connectGatt failed: " + e.getMessage(), e);
            }
            if (gatt == null) {
                throw new BtException("connect", "connectGatt returned null");
            }

            boolean connectedInTime = await(connectLatch, 15);
            if (!connectedInTime || !connected[0]) {
                throw new BtException("connect", "BLE connect failed or timeout to " + address);
            }
            boolean discoveredInTime = await(discoverLatch, 15);
            if (!discoveredInTime || !discovered[0]) {
                throw new BtException("discover", "BLE service discovery failed to " + address);
            }

            return buildProfileJson(address, gatt.getServices());
        } finally {
            if (gatt != null) {
                try {
                    gatt.disconnect();
                } catch (RuntimeException ignored) {
                    // 無視します
                }
                try {
                    gatt.close();
                } catch (RuntimeException ignored) {
                    // 無視します
                }
                try {
                    Method refresh = gatt.getClass().getMethod("refresh");
                    refresh.invoke(gatt);
                } catch (Exception ignored) {
                    // リフレクション失敗は無視します
                }
            }
        }
    }

    private static JSONObject buildProfileJson(
            String address, List<BluetoothGattService> services) throws BtException {
        JSONObject profile = new JSONObject();
        try {
            profile.put("address", address);
            JSONArray servicesJson = new JSONArray();
            if (services != null) {
                for (BluetoothGattService service : services) {
                    JSONObject serviceJson = new JSONObject();
                    serviceJson.put("uuid", service.getUuid().toString());
                    JSONArray characteristicsJson = new JSONArray();
                    for (BluetoothGattCharacteristic characteristic :
                            service.getCharacteristics()) {
                        JSONObject characteristicJson = new JSONObject();
                        characteristicJson.put(
                                "uuid", characteristic.getUuid().toString());
                        JSONArray properties = new JSONArray();
                        for (String property : propertyNames(characteristic.getProperties())) {
                            properties.put(property);
                        }
                        characteristicJson.put("properties", properties);
                        characteristicJson.put("propertiesValue", characteristic.getProperties());
                        characteristicsJson.put(characteristicJson);
                    }
                    serviceJson.put("characteristics", characteristicsJson);
                    servicesJson.put(serviceJson);
                }
            }
            profile.put("services", servicesJson);
        } catch (JSONException e) {
            throw new BtException("discover", "Failed to build BLE profile: " + e.getMessage(), e);
        }
        BridgeLog.add("BLE inspect done: " + address);
        return profile;
    }

    private static List<String> propertyNames(int properties) {
        List<String> names = new ArrayList<>();
        if ((properties & BluetoothGattCharacteristic.PROPERTY_BROADCAST) != 0) {
            names.add("broadcast");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
            names.add("read");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            names.add("writeWithoutResponse");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            names.add("write");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            names.add("notify");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            names.add("indicate");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE) != 0) {
            names.add("signedWrite");
        }
        if ((properties & BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS) != 0) {
            names.add("extendedProperties");
        }
        return names;
    }

    private static boolean await(CountDownLatch latch, long timeoutSeconds) throws BtException {
        try {
            return latch.await(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BtException("connect", "BLE operation interrupted", e);
        }
    }
}
