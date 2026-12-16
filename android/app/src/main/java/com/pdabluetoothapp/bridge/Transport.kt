package com.pdabluetoothapp.bridge

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * トランスポート（SPP / BLE）の共通基盤。
 *
 * 1回の操作は「connect → write（任意）→ readUntilIdle（任意）→ close」で完結します。
 * 受信バッファと「無受信で打ち切る」ロジックをここに集約し、
 * SPPの読み取りスレッドとBLEのNotificationコールバックの両方から
 * appendData を呼ぶ形にしています。
 *
 * セッションを維持する場合は connect 後に close せず保持し、
 * readUntilIdle(maxWaitMs, idleMs, false) を渡すことで
 * 前回取得以降の新しいデータだけを返せます（characteristicvaluechanged のポーリング相当）。
 */
abstract class Transport(protected val transportName: String) {

    /** 予期しない切断（gattserverdisconnected 相当）を通知するリスナー。 */
    fun interface UnexpectedDisconnectListener {
        fun onUnexpectedDisconnect(reason: String)
    }

    private val bufferLock = Any()
    private val buffer = ByteArrayOutputStream()

    @Volatile
    private var lastDataAtMillis = 0L

    @Volatile
    private var readerFailed = false

    @Volatile
    private var readerErrorMessage: String? = null

    /** 意図的な close の場合は true。予期しない切断の通知を抑制します。 */
    @Volatile
    protected var intentionallyClosed = false

    @Volatile
    private var disconnectListener: UnexpectedDisconnectListener? = null
    private val lostNotified = AtomicBoolean(false)

    val name: String
        get() = transportName

    /** 明示的に close() を呼んだことを記録します（サブクラスの close() から呼びます）。 */
    protected fun markIntentionallyClosing() {
        intentionallyClosed = true
    }

    fun setDisconnectListener(listener: UnexpectedDisconnectListener?) {
        disconnectListener = listener
    }

    /**
     * 予期しない切断を一度だけリスナーへ通知します。
     * 意図的な close 中は通知しません。
     */
    protected fun notifyUnexpectedDisconnect(reason: String) {
        if (intentionallyClosed) {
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

    /** 現在接続中かどうかを返します。 */
    abstract fun isConnected(): Boolean

    protected fun appendData(data: ByteArray?, length: Int) {
        if (data == null || length <= 0) {
            return
        }
        synchronized(bufferLock) {
            buffer.write(data, 0, length)
        }
        lastDataAtMillis = System.currentTimeMillis()
    }

    protected fun appendData(data: ByteArray?) {
        if (data == null) {
            return
        }
        appendData(data, data.size)
    }

    protected fun markReaderFailed(message: String?) {
        readerFailed = true
        readerErrorMessage = message
    }

    fun bufferedSize(): Int {
        synchronized(bufferLock) {
            return buffer.size()
        }
    }

    /**
     * バッファに溜まったデータを「新しい分だけ」取り出してクリアします。
     */
    fun drainData(): ByteArray {
        synchronized(bufferLock) {
            val data = buffer.toByteArray()
            buffer.reset()
            return data
        }
    }

    /**
     * データを受信し切るまで待ち、その時点までに溜まった分を返してバッファを空にします。
     * 「最初のデータ以降、idleMs の間新しいデータが来なければ終了」し、
     * データが一切来なければ maxWaitMs で終了します（計量器の1回読み取り用）。
     *
     * @param maxWaitMs 最大待ち時間
     * @param idleMs    無受信で終了とみなす時間
     * @return 受信したバイト列（無ければ空配列）
     */
    @Throws(BtException::class)
    fun readUntilIdle(maxWaitMs: Long, idleMs: Long): ByteArray {
        return readUntilIdle(maxWaitMs, idleMs, true)
    }

    /**
     * @param clearAtStart trueの場合は開始時にバッファを捨てます（都度接続用）。
     *                     falseの場合は接続維持中に溜まった分を含めて返します（セッション用）。
     *                     戻り値は常に「今回取り出した分だけ」で、バッファは空になります。
     */
    @Throws(BtException::class)
    fun readUntilIdle(maxWaitMs: Long, idleMs: Long, clearAtStart: Boolean): ByteArray {
        if (clearAtStart) {
            synchronized(bufferLock) {
                buffer.reset()
            }
        }
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + maxOf(0L, maxWaitMs)
        while (true) {
            val now = System.currentTimeMillis()
            val size: Int
            val last: Long
            synchronized(bufferLock) {
                size = buffer.size()
                last = lastDataAtMillis
            }

            if (size > 0 && now - last >= idleMs) {
                break
            }
            if (readerFailed && size == 0 && now - startedAt > 300) {
                throw BtException(
                    "receive",
                    "$transportName reader failed: ${readerErrorMessage ?: "unknown"}",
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
