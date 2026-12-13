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
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * BLE (GATT) トランスポート。
 *
 * 1回の操作ごとに接続し、サービスを探索してベンダーの
 * 「書き込み用／通知用キャラクタリスティクス」を特定します。
 * UUIDのプリセットが登録情報にあればそれを優先し、なければ
 * 「書き込みと通知が両方ある非標準サービス」を推定します。
 * 推定に失敗する機種は、ブラウザ側から登録時にUUIDを渡すことで対応します。
 */
public class BleTransport extends Transport {

    private static final UUID CCCD_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    /** 推定探索で除外する標準プロファイル系サービス */
    private static final Set<String> SKIP_SERVICES = new HashSet<>(Arrays.asList(
            "00001800-0000-1000-8000-00805f9b34fb", // Generic Access
            "00001801-0000-1000-8000-00805f9b34fb", // Generic Attribute
            "0000180a-0000-1000-8000-00805f9b34fb", // Device Information
            "0000180f-0000-1000-8000-00805f9b34fb", // Battery
            "00001811-0000-1000-8000-00805f9b34fb", // Alert Notification
            "00001812-0000-1000-8000-00805f9b34fb"  // Human Interface Device
    ));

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

        // 登録情報にUUID設定がある場合はそれを優先します
        UUID presetService = parseUuid(serviceUuidText);
        UUID presetWrite = parseUuid(writeUuidText);
        UUID presetNotify = parseUuid(notifyUuidText);
        if (presetWrite != null || presetNotify != null) {
            for (BluetoothGattService service : services) {
                if (presetService != null && !presetService.equals(service.getUuid())) {
                    continue;
                }
                if (presetWrite != null) {
                    writeCharacteristic = service.getCharacteristic(presetWrite);
                }
                if (presetNotify != null) {
                    notifyCharacteristic = service.getCharacteristic(presetNotify);
                }
                if (writeCharacteristic != null || notifyCharacteristic != null) {
                    break;
                }
            }
            if (writeCharacteristic == null && notifyCharacteristic == null) {
                throw new BtException(
                        "discover",
                        "Configured BLE characteristics not found. services=" + describeServices(services));
            }
            return;
        }

        // プリセットが無い場合は「書き込み＋通知がある非標準サービス」を推定します
        BluetoothGattService best = null;
        int bestScore = -1;
        StringBuilder listing = new StringBuilder();
        for (BluetoothGattService service : services) {
            String uuidText = service.getUuid().toString();
            listing.append(uuidText).append(' ');
            if (SKIP_SERVICES.contains(uuidText.toLowerCase(Locale.US))) {
                continue;
            }
            boolean hasWrite = false;
            boolean hasNotify = false;
            for (BluetoothGattCharacteristic ch : service.getCharacteristics()) {
                int props = ch.getProperties();
                if ((props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                        || (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    hasWrite = true;
                }
                if ((props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                        || (props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                    hasNotify = true;
                }
            }
            int score = (hasWrite ? 10 : 0) + (hasNotify ? 6 : 0);
            // 16bit標準UUIDのサービスは少し減点します
            if (uuidText.length() > 8) {
                score += 3;
            }
            if (score > bestScore) {
                bestScore = score;
                best = service;
            }
        }
        if (best == null) {
            throw new BtException(
                    "discover", "No suitable BLE service found. services=" + listing);
        }

        for (BluetoothGattCharacteristic ch : best.getCharacteristics()) {
            int props = ch.getProperties();
            if (writeCharacteristic == null
                    && (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                writeCharacteristic = ch;
            } else if (writeCharacteristic == null
                    && (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    && ch.getUuid() != null) {
                // 応答なし書き込みのみの特性は後回し候補として保持します
                // （WRITE特性が見つかればそちらを優先するため、ここでは仮置きしません）
            }
            if (notifyCharacteristic == null
                    && (props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
                notifyCharacteristic = ch;
            } else if (notifyCharacteristic == null
                    && (props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                notifyCharacteristic = ch;
            }
        }
        // WRITE（応答あり）が無く WRITE_NO_RESPONSE のみの場合
        if (writeCharacteristic == null) {
            for (BluetoothGattCharacteristic ch : best.getCharacteristics()) {
                int props = ch.getProperties();
                if ((props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    writeCharacteristic = ch;
                    break;
                }
            }
        }

        if (writeCharacteristic == null && notifyCharacteristic == null) {
            throw new BtException(
                    "discover",
                    "No writable/notifiable characteristic in service "
                            + best.getUuid()
                            + ". services="
                            + listing);
        }
        BridgeLog.add("BLE heuristic service=" + best.getUuid() + " score=" + bestScore);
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
    public void close() {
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
