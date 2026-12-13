package com.pdabluetoothapp.bridge;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

/**
 * Classic Bluetooth SPP (RFCOMM) トランスポート。
 * ラベルプリンタ（PW208NX等）やSPP対応計量器向けの基本形です。
 */
public class SppTransport extends Transport {

    /** SPPの標準サービスUUID */
    public static final UUID SPP_UUID =
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final BluetoothAdapter adapter;
    private final String address;

    private BluetoothSocket socket;
    private Thread readerThread;
    private volatile boolean closed = false;

    public SppTransport(Context context, BluetoothAdapter adapter, String address) {
        super("spp");
        this.context = context.getApplicationContext();
        this.adapter = adapter;
        this.address = address;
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

        // SPP接続中は探索を止めると接続が速くなります
        try {
            adapter.cancelDiscovery();
        } catch (SecurityException ignored) {
            // 探索キャンセルは必須処理ではないため無視します
        }

        try {
            socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
            socket.connect();
        } catch (SecurityException e) {
            throw new BtException("permission", e.getMessage(), e);
        } catch (IOException e) {
            close();
            throw new BtException(
                    "connect",
                    "SPP connect failed to " + address + ": " + e.getMessage(),
                    e);
        }

        startReader();
        BridgeLog.add("SPP connected: " + address);
    }

    private void startReader() {
        final InputStream input;
        try {
            input = socket.getInputStream();
        } catch (IOException e) {
            markReaderFailed(e.getMessage());
            return;
        }
        readerThread = new Thread(
                () -> {
                    byte[] chunk = new byte[4096];
                    try {
                        while (!closed) {
                            int n = input.read(chunk);
                            if (n < 0) {
                                if (!closed) {
                                    markReaderFailed("SPP connection closed by peer");
                                    notifyUnexpectedDisconnect(
                                            "SPP connection closed by peer to " + address);
                                }
                                break;
                            }
                            if (n > 0) {
                                appendData(chunk, n);
                            }
                        }
                    } catch (IOException e) {
                        if (!closed) {
                            markReaderFailed(e.getMessage());
                            notifyUnexpectedDisconnect(
                                    "SPP read failed to " + address + ": " + e.getMessage());
                        }
                    }
                },
                "spp-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    @Override
    public void write(byte[] data) throws BtException {
        if (socket == null || !socket.isConnected()) {
            throw new BtException("send", "SPP socket is not connected");
        }
        try {
            OutputStream out = socket.getOutputStream();
            out.write(data);
            out.flush();
        } catch (IOException e) {
            if (!closed) {
                markReaderFailed(e.getMessage());
                notifyUnexpectedDisconnect(
                        "SPP write failed to " + address + ": " + e.getMessage());
            }
            throw new BtException("send", "SPP write failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isConnected() {
        return !closed && socket != null && socket.isConnected();
    }

    @Override
    public void close() {
        markIntentionallyClosing();
        closed = true;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 切断時の例外は無視します
            }
            socket = null;
        }
    }
}
