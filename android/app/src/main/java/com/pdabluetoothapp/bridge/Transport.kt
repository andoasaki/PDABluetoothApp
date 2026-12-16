package com.pdabluetoothapp.bridge

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SPP / BLE 共通のトランスポート基盤。
 *
 * 基本的な流れは connect → write（必要なら）→ readUntilIdle（必要なら）→ close。
 * 受信データはサブクラスから appendData でバッファへ追加します。
 * 維持接続では close せず保持し、readUntilIdle(..., false) で
 * 前回取得以降の新着データだけを取り出せます。
 */
abstract class Transport(protected val transportName: String) {

    fun interface UnexpectedDisconnectListener {
        fun onUnexpectedDisconnect(reason: String)
    }

    private val bufferLock = Any()
    private val receiveBuffer = ByteArrayOutputStream()

    @Volatile
    private var lastReceiveAt = 0L

    @Volatile
    private var readerError: String? = null

    @Volatile
    private var readerFailed = false

    /** 明示的なclose中は、予期しない切断として通知しません。 */
    @Volatile
    protected var closingIntentionally = false

    @Volatile
    private var disconnectListener: UnexpectedDisconnectListener? = null
    private val lostNotified = AtomicBoolean(false)

    val name: String
        get() = transportName

    fun setDisconnectListener(listener: UnexpectedDisconnectListener?) {
        disconnectListener = listener
    }

    protected fun markIntentionalClose() {
        closingIntentionally = true
    }

    protected fun notifyUnexpectedDisconnect(reason: String) {
        if (closingIntentionally) {
            return
        }
        if (!lostNotified.compareAndSet(false, true)) {
            return
        }
        disconnectListener?.onUnexpectedDisconnect(reason)
    }

    @Throws(BtException::class)
    abstract fun connect()

    @Throws(BtException::class)
    abstract fun write(data: ByteArray)

    abstract fun close()

    abstract fun isConnected(): Boolean

    protected fun appendData(data: ByteArray?, length: Int = data?.size ?: 0) {
        if (data == null || length <= 0) {
            return
        }
        synchronized(bufferLock) {
            receiveBuffer.write(data, 0, length)
        }
        lastReceiveAt = System.currentTimeMillis()
    }

    protected fun markReaderFailed(message: String?) {
        readerFailed = true
        readerError = message
    }

    fun bufferedSize(): Int = synchronized(bufferLock) { receiveBuffer.size() }

    fun drainData(): ByteArray = synchronized(bufferLock) {
        val data = receiveBuffer.toByteArray()
        receiveBuffer.reset()
        data
    }

    /**
     * 受信データが idleMs の間途切れるまで待ち、バッファに溜まったデータを返します。
     * データが一度も来ない場合は maxWaitMs で終了します。
     */
    @Throws(BtException::class)
    fun readUntilIdle(maxWaitMs: Long, idleMs: Long): ByteArray {
        return readUntilIdle(maxWaitMs, idleMs, true)
    }

    /**
     * @param clearAtStart true なら開始時に既存バッファを破棄（都度接続向け）。
     *                     false なら維持接続中に溜まった新着分も対象。
     */
    @Throws(BtException::class)
    fun readUntilIdle(maxWaitMs: Long, idleMs: Long, clearAtStart: Boolean): ByteArray {
        if (clearAtStart) {
            synchronized(bufferLock) { receiveBuffer.reset() }
        }
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + maxOf(0L, maxWaitMs)

        while (true) {
            val now = System.currentTimeMillis()
            val size: Int
            val lastAt: Long
            synchronized(bufferLock) {
                size = receiveBuffer.size()
                lastAt = lastReceiveAt
            }

            if (size > 0 && now - lastAt >= idleMs) {
                break
            }
            if (readerFailed && size == 0 && now - startedAt > 300) {
                throw BtException(
                    "receive",
                    "$transportName reader failed: ${readerError ?: "unknown"}",
                )
            }
            if (now >= deadline) {
                break
            }
            try {
                Thread.sleep(20)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return drainData()
    }
}
