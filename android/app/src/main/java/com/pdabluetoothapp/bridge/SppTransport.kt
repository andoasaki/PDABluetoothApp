package com.pdabluetoothapp.bridge

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Classic Bluetooth SPP (RFCOMM) トランスポート。
 * ラベルプリンタ（PW208NX等）やSPP対応計量器向けの基本形です。
 */
class SppTransport(
    context: Context,
    private val adapter: BluetoothAdapter?,
    private val address: String,
) : Transport("spp") {

    companion object {
        /** SPPの標準サービスUUID */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val context: Context = context.applicationContext
    private var socket: BluetoothSocket? = null
    private var readerThread: Thread? = null

    @Volatile
    private var closed = false

    @Throws(BtException::class)
    override fun connect() {
        if (adapter == null) {
            throw BtException("connect", "Bluetooth adapter is not available")
        }
        if (!adapter.isEnabled) {
            throw BtException("connect", "Bluetooth is turned off")
        }
        if (!BluetoothPermissions.hasConnect(context)) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw BtException("connect", "Invalid Bluetooth address: $address", e)
        }

        // SPP接続中は探索を止めると接続が速くなります
        try {
            adapter.cancelDiscovery()
        } catch (ignored: SecurityException) {
            // 探索キャンセルは必須処理ではないため無視します
        }

        try {
            val newSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket = newSocket
            newSocket.connect()
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "permission denied", e)
        } catch (e: IOException) {
            close()
            throw BtException(
                "connect",
                "SPP connect failed to $address: ${e.message}",
                e,
            )
        }

        startReader()
        BridgeLog.add("SPP connected: $address")
    }

    private fun startReader() {
        val input: InputStream = try {
            socket?.inputStream ?: return
        } catch (e: IOException) {
            markReaderFailed(e.message)
            return
        }
        val thread = Thread(
            {
                val chunk = ByteArray(4096)
                try {
                    while (!closed) {
                        val n = input.read(chunk)
                        if (n < 0) {
                            if (!closed) {
                                markReaderFailed("SPP connection closed by peer")
                                notifyUnexpectedDisconnect(
                                    "SPP connection closed by peer to $address",
                                )
                            }
                            break
                        }
                        if (n > 0) {
                            appendData(chunk, n)
                        }
                    }
                } catch (e: IOException) {
                    if (!closed) {
                        markReaderFailed(e.message)
                        notifyUnexpectedDisconnect(
                            "SPP read failed to $address: ${e.message}",
                        )
                    }
                }
            },
            "spp-reader",
        )
        thread.isDaemon = true
        readerThread = thread
        thread.start()
    }

    @Throws(BtException::class)
    override fun write(data: ByteArray) {
        val current = socket
        if (current == null || !current.isConnected) {
            throw BtException("send", "SPP socket is not connected")
        }
        try {
            val out = current.outputStream
            out.write(data)
            out.flush()
        } catch (e: IOException) {
            if (!closed) {
                markReaderFailed(e.message)
                notifyUnexpectedDisconnect(
                    "SPP write failed to $address: ${e.message}",
                )
            }
            throw BtException("send", "SPP write failed: ${e.message}", e)
        }
    }

    override fun isConnected(): Boolean {
        return !closed && socket?.isConnected == true
    }

    override fun close() {
        markIntentionallyClosing()
        closed = true
        val current = socket
        if (current != null) {
            try {
                current.close()
            } catch (ignored: IOException) {
                // 切断時の例外は無視します
            }
            socket = null
        }
    }
}
