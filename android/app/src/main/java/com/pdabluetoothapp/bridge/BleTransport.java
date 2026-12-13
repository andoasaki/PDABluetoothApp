package com.pdabluetoothapp.bridge;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * BLE (GATT) トランスポート。
 *
 * 1回の操作ごとに接続し、サービスを探索して、
 * リクエストで指定されたUUIDのキャラクタリスティクスを使います。
 * UUIDの特定は POST /devices/inspect で行い、結果の保存はWeb側DBの責務です。
 * ブリッジ側でUUIDを推定することはしません。
 */
public class BleTransport extends Transport {

    private static final UUID CCCD_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context context;
    private final BluetoothAdapter adapter;
    private final String address;
    private final String serviceUuidText;
    private final String writeUuidText;
    private final String notifyUuidText;

    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeCharacteristic;
    private BluetoothGattCharacteristic notifyCharacteristic;
    private int mtu = 23;
    private volatile boolean connected = false;
    private volatile boolean closed = false;

    private CountDownLatch connectLatch;
    private CountDownLatch discoverLatch;
    private CountDownLatch mtuLatch;
    private CountDownLatch descriptorLatch;
    private volatile boolean servicesDiscovered = false;
    private final Semaphore writeDone = new Semaphore(0);
    private final Object writeLock = new Object();

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                BridgeLog.add("BLE connected status=" + status + " " + address);
                if (connectLatch != null) {
                    connectLatch.countDown();
                }
                // 接続直後にサービス探索を開始します
                try {
                    gatt.discoverServices();
                } catch (RuntimeException e) {
                    markReaderFailed("discoverServices failed: " + e.getMessage());
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false;
                if (connectLatch != null) {
                    connectLatch.countDown();
                }
                if (discoverLatch != null) {
                    discoverLatch.countDown();
                }
                if (!closed) {
                    BridgeLog.add("BLE disconnected status=" + status + " " + address);
                    // gattserverdisconnected 相当の通知
                    notifyUnexpectedDisconnect(
                            "BLE disconnected status=" + status + " to " + address);
                }
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            servicesDiscovered = (status == BluetoothGatt.GATT_SUCCESS);
            BridgeLog.add("BLE services discovered status=" + status);
            if (discoverLatch != null) {
                discoverLatch.countDown();
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtuValue, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mtu = mtuValue;
                BridgeLog.add("BLE MTU = " + mtuValue);
            }
            if (mtuLatch != null) {
                mtuLatch.countDown();
            }
        }

        @Override
        public void onCharacteristicChanged(
                BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            byte[] value = characteristic.getValue();
            if (value != null && value.length > 0) {
                appendData(value);
            }
        }

        @Override
        public void onCharacteristicChanged(
                BluetoothGatt gatt,
                BluetoothGattCharacteristic characteristic,
                byte[] value) {
            if (value != null && value.length > 0) {
                appendData(value);
            }
        }

        @Override
        public void onCharacteristicWrite(
                BluetoothGatt gatt,
                BluetoothGattCharacteristic characteristic,
                int status) {
            writeDone.release();
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BridgeLog.add("BLE write completed with status=" + status);
            }
        }

        @Override
        public void onDescriptorWrite(
                BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            if (descriptorLatch != null) {
                descriptorLatch.countDown();
            }
        }
    };

    public BleTransport(
            Context context,
            BluetoothAdapter adapter,
            String address,
            String serviceUuidText,
            String writeUuidText,
            String notifyUuidText) {
        super("ble");
        this.context = context.getApplicationContext();
        this.adapter = adapter;
        this.address = address;
        this.serviceUuidText = emptyToNull(serviceUuidText);
        this.writeUuidText = emptyToNull(writeUuidText);
        this.notifyUuidText = emptyToNull(notifyUuidText);
    }

    @Override
    public void connect() throws BtException {
        if (adapter == null) {
            throw new BtException("connect", "Bluetooth adapter is not available");
        }
        if (!adapter.isEnabled()) {
            throw new BtException("connect", "Bluetooth is turned off");
        }
        if (!BluetoothPermissions.hasConnect(context)) {
            throw new BtException(
                    "permission", "BLUETOOTH_CONNECT permission is not granted");
        }

        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(address);
        } catch (IllegalArgumentException e) {
            throw new BtException("connect", "Invalid Bluetooth address: " + address, e);
        }

        connectLatch = new CountDownLatch(1);
        discoverLatch = new CountDownLatch(1);
        mtuLatch = new CountDownLatch(1);
        servicesDiscovered = false;
        closed = false;

        try {
            gatt = device.connectGatt(
                    context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } catch (RuntimeException e) {
            throw new BtException("connect", "connectGatt failed: " + e.getMessage(), e);
        }
        if (gatt == null) {
            throw new BtException("connect", "connectGatt returned null");
        }

        boolean connectedInTime;
        try {
            connectedInTime = connectLatch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BtException("connect", "BLE connect interrupted", e);
        }
        if (!connectedInTime) {
            throw new BtException("connect", "BLE connect timeout to " + address);
        }
        if (!connected) {
            throw new BtException("connect", "BLE connect failed to " + address);
        }

        boolean discoveredInTime;
        try {
            discoveredInTime = discoverLatch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BtException("discover", "BLE service discovery interrupted", e);
        }
        if (!discoveredInTime || !servicesDiscovered) {
            throw new BtException("discover", "BLE service discovery failed to " + address);
        }

        selectCharacteristics();

        // MTU交渉（失敗しても標準のまま続行します）
        try {
            if (gatt.requestMtu(512)) {
                mtuLatch.await(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            BridgeLog.add("BLE requestMtu interrupted (ignored)");
        } catch (RuntimeException e) {
            BridgeLog.add("BLE requestMtu failed (ignored): " + e.getMessage());
        }

        enableNotificationsIfNeeded();
        BridgeLog.add("BLE ready: " + describeSelected());
    }

    private void selectCharacteristics() throws BtException {
        java.util.List<BluetoothGattService> services = gatt.getServices();
        if (services == null || services.isEmpty()) {
            throw new BtException("discover", "No GATT services found on " + address);
        }

        // UUIDはリクエスト時に必ず指定されます（保存はWeb側DBで行います）。
        // 未指定の場合は推定せず、inspectで特定するよう促します。
        UUID presetService = parseUuid(serviceUuidText);
        UUID presetWrite = parseUuid(writeUuidText);
        UUID presetNotify = parseUuid(notifyUuidText);
        if (presetWrite == null) {
            throw new BtException(
                    "discover",
                    "writeUuid is required for BLE. Use POST /devices/inspect to discover it. services="
                            + describeServices(services));
        }

        for (BluetoothGattService service : services) {
            if (presetService != null && !presetService.equals(service.getUuid())) {
                continue;
            }
            if (writeCharacteristic == null) {
                writeCharacteristic = service.getCharacteristic(presetWrite);
            }
            if (presetNotify != null && notifyCharacteristic == null) {
                notifyCharacteristic = service.getCharacteristic(presetNotify);
            }
            if (writeCharacteristic != null
                    && (presetNotify == null || notifyCharacteristic != null)) {
                break;
            }
        }

        if (writeCharacteristic == null) {
            throw new BtException(
                    "discover",
                    "Configured BLE write characteristic not found: "
                            + writeUuidText
                            + ". services="
                            + describeServices(services));
        }
        if (presetNotify != null && notifyCharacteristic == null) {
            throw new BtException(
                    "discover",
                    "Configured BLE notify characteristic not found: "
                            + notifyUuidText
                            + ". services="
                            + describeServices(services));
        }
    }

    private String describeServices(java.util.List<BluetoothGattService> services) {
        StringBuilder sb = new StringBuilder();
        for (BluetoothGattService s : services) {
            sb.append(s.getUuid()).append('[');
            for (BluetoothGattCharacteristic ch : s.getCharacteristics()) {
                sb.append(ch.getUuid())
                        .append("(props=")
                        .append(ch.getProperties())
                        .append(") ");
            }
            sb.append("] ");
        }
        return sb.toString();
    }

    private String describeSelected() {
        return "service="
                + (writeCharacteristic != null
                        ? writeCharacteristic.getService().getUuid()
                        : (notifyCharacteristic != null
                                ? notifyCharacteristic.getService().getUuid()
                                : "?"))
                + " write="
                + (writeCharacteristic != null ? writeCharacteristic.getUuid() : "none")
                + " notify="
                + (notifyCharacteristic != null ? notifyCharacteristic.getUuid() : "none");
    }

    private void enableNotificationsIfNeeded() {
        if (notifyCharacteristic == null || gatt == null) {
            return;
        }
        try {
            boolean enabled = gatt.setCharacteristicNotification(notifyCharacteristic, true);
            if (!enabled) {
                BridgeLog.add("BLE setCharacteristicNotification returned false");
                return;
            }
            BluetoothGattDescriptor cccd = notifyCharacteristic.getDescriptor(CCCD_UUID);
            if (cccd == null) {
                return;
            }
            int props = notifyCharacteristic.getProperties();
            byte[] value =
                    (props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                            ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                            : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
            cccd.setValue(value);
            descriptorLatch = new CountDownLatch(1);
            gatt.writeDescriptor(cccd);
            try {
                descriptorLatch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } catch (RuntimeException e) {
            BridgeLog.add("BLE enable notifications failed (ignored): " + e.getMessage());
        }
    }

    @Override
    public void write(byte[] data) throws BtException {
        if (gatt == null || !connected) {
            throw new BtException("send", "BLE GATT is not connected");
        }
        if (writeCharacteristic == null) {
            throw new BtException("send", "No BLE writable characteristic");
        }
        if (data == null || data.length == 0) {
            return;
        }

        boolean supportsWriteResponse =
                (writeCharacteristic.getProperties()
                                & BluetoothGattCharacteristic.PROPERTY_WRITE)
                        != 0;
        int payloadLimit = Math.max(20, mtu - 3);

        synchronized (writeLock) {
            int offset = 0;
            while (offset < data.length) {
                int length = Math.min(payloadLimit, data.length - offset);
                byte[] chunk = Arrays.copyOfRange(data, offset, offset + length);

                boolean queued = false;
                for (int attempt = 0; attempt < 50 && !queued; attempt++) {
                    writeCharacteristic.setValue(chunk);
                    writeCharacteristic.setWriteType(
                            supportsWriteResponse
                                    ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                                    : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                    writeDone.drainPermits();
                    try {
                        queued = gatt.writeCharacteristic(writeCharacteristic);
                    } catch (RuntimeException e) {
                        queued = false;
                    }
                    if (!queued) {
                        // キュー溢れの場合は少し待って再試行します
                        sleepQuietly(20);
                    }
                }
                if (!queued) {
                    if (!closed) {
                        notifyUnexpectedDisconnect(
                                "BLE write queue failed to " + address + " at offset " + offset);
                    }
                    throw new BtException(
                            "send", "BLE writeCharacteristic queue failed at offset " + offset);
                }

                if (supportsWriteResponse) {
                    boolean completed;
                    try {
                        completed = writeDone.tryAcquire(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new BtException("send", "BLE write interrupted", e);
                    }
                    if (!completed) {
                        if (!closed) {
                            notifyUnexpectedDisconnect(
                                    "BLE write timeout to " + address + " at offset " + offset);
                        }
                        throw new BtException(
                                "send", "BLE write timeout at offset " + offset);
                    }
                } else {
                    // 応答なし書き込みは間隔を空けて流します
                    sleepQuietly(10);
                }
                offset += length;
            }
        }
        BridgeLog.add("BLE wrote " + data.length + " bytes (mtu=" + mtu + ")");
    }

    @Override
    public boolean isConnected() {
        return connected && gatt != null && !closed;
    }

    @Override
    public void close() {
        markIntentionallyClosing();
        closed = true;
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
            // GATTキャッシュを消しておかないと再接続時に探索結果が古いままになる機種があります
            try {
                Method refresh = gatt.getClass().getMethod("refresh");
                refresh.invoke(gatt);
            } catch (Exception ignored) {
                // リフレクション失敗は無視します
            }
            gatt = null;
        }
        connected = false;
    }

    private static UUID parseUuid(String text) {
        if (text == null) {
            return null;
        }
        try {
            return UUID.fromString(text.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String emptyToNull(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return value.trim();
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
