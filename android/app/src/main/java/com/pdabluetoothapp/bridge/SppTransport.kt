package com.pdabluetoothapp.bridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Classic Bluetooth SPP (RFCOMM) トランスポート。
 */
class SppTransport(
    context: Context,
    private val adapter: BluetoothAdapter?,
    private val address: String,
) : Transport("spp") {

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val appContext: Context = context.applicationContext
    private var socket: BluetoothSocket? = null

    @Volatile
    private var closed = false

    @Throws(BtException::class)
    override fun connect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw BtException("permission", "BLUETOOTH_CONNECT permission is not granted")
        }
        val currentAdapter = adapter ?: throw BtException("connect", "Bluetooth adapter is not available")
        val enabled = try {
            currentAdapter.isEnabled
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        }
        if (!enabled) {
            throw BtException("connect", "Bluetooth is turned off")
        }

        val device = try {
            currentAdapter.getRemoteDevice(address)
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        } catch (e: IllegalArgumentException) {
            throw BtException("connect", "Invalid Bluetooth address: $address", e)
        }

        try {
            currentAdapter.cancelDiscovery()
        } catch (ignored: SecurityException) {
            // 探索停止は必須処理ではない
        }

        try {
            val newSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket = newSocket
            newSocket.connect()
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        } catch (e: IOException) {
            close()
            throw BtException("connect", "SPP connect failed to $address: ${e.message}", e)
        }

        startReader()
        BridgeLog.add("SPP connected: $address")
    }

    private fun startReader() {
        val input: InputStream = try {
            socket?.inputStream ?: return
        } catch (e: SecurityException) {
            markReaderFailed(e.message)
            return
        } catch (e: IOException) {
            markReaderFailed(e.message)
            return
        }

        Thread({
            val chunk = ByteArray(4096)
            try {
                while (!closed) {
                    val count = input.read(chunk)
                    if (count < 0) {
                        if (!closed) {
                            markReaderFailed("SPP connection closed by peer")
                            notifyUnexpectedDisconnect("SPP connection closed by peer to $address")
                        }
                        break
                    }
                    if (count > 0) {
                        appendData(chunk, count)
                    }
                }
            } catch (e: IOException) {
                if (!closed) {
                    markReaderFailed(e.message)
                    notifyUnexpectedDisconnect("SPP read failed to $address: ${e.message}")
                }
            }
        }, "spp-reader").apply {
            isDaemon = true
            start()
        }
    }

    @Throws(BtException::class)
    override fun write(data: ByteArray) {
        val current = socket
        if (current == null || !current.isConnected) {
            throw BtException("send", "SPP socket is not connected")
        }
        try {
            val output = current.outputStream
            output.write(data)
            output.flush()
        } catch (e: SecurityException) {
            throw BtException("permission", e.message ?: "Bluetooth permission denied", e)
        } catch (e: IOException) {
            if (!closed) {
                markReaderFailed(e.message)
                notifyUnexpectedDisconnect("SPP write failed to $address: ${e.message}")
            }
            throw BtException("send", "SPP write failed: ${e.message}", e)
        }
    }

    override fun isConnected(): Boolean = !closed && socket?.isConnected == true

    override fun close() {
        markIntentionalClose()
        closed = true
        val current = socket
        if (current != null) {
            try {
                current.close()
            } catch (ignored: IOException) {
                // 切断時の例外は無視
            }
            socket = null
        }
    }
}
