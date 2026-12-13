package com.pdabluetoothapp.bridge;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * トランスポート（SPP / BLE）の共通基盤。
 *
 * 1回の操作は「connect → write（任意）→ readUntilIdle（任意）→ close」で完結します。
 * 受信バッファと「無受信で打ち切る」ロジックをここに集約し、
 * SPPの読み取りスレッドとBLEのNotificationコールバックの両方から
 * {@link #appendData} を呼ぶ形にしています。
 *
 * セッションを維持する場合は connect 後に close せず保持し、
 * {@link #readUntilIdle(long, long, boolean)} に clearAtStart=false を渡すことで
 * 前回取得以降の新しいデータだけを返せます（characteristicvaluechanged のポーリング相当）。
 */
public abstract class Transport {

    /** 予期しない切断（gattserverdisconnected 相当）を通知するリスナー。 */
    public interface UnexpectedDisconnectListener {
        void onUnexpectedDisconnect(String reason);
    }

    private final String name;
    private final Object bufferLock = new Object();
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private volatile long lastDataAtMillis = 0;
    private volatile boolean readerFailed = false;
    private volatile String readerErrorMessage = null;
    /** 意図的な close の場合は true。予期しない切断の通知を抑制します。 */
    protected volatile boolean intentionallyClosed = false;
    private volatile UnexpectedDisconnectListener disconnectListener;
    private final AtomicBoolean lostNotified = new AtomicBoolean(false);

    protected Transport(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    /** 明示的に close() を呼んだことを記録します（サブクラスの close() から呼びます）。 */
    protected void markIntentionallyClosing() {
        intentionallyClosed = true;
    }

    public void setDisconnectListener(UnexpectedDisconnectListener listener) {
        this.disconnectListener = listener;
    }

    /**
     * 予期しない切断を一度だけリスナーへ通知します。
     * 意図的な close 中は通知しません。
     */
    protected void notifyUnexpectedDisconnect(String reason) {
        if (intentionallyClosed) {
            return;
        }
        if (!lostNotified.compareAndSet(false, true)) {
            return;
        }
        UnexpectedDisconnectListener listener = disconnectListener;
        if (listener != null) {
            listener.onUnexpectedDisconnect(reason);
        }
    }

    public abstract void connect() throws BtException;

    public abstract void write(byte[] data) throws BtException;

    public abstract void close();

    /** 現在接続中かどうかを返します。 */
    public abstract boolean isConnected();

    protected void appendData(byte[] data, int length) {
        if (data == null || length <= 0) {
            return;
        }
        synchronized (bufferLock) {
            buffer.write(data, 0, length);
        }
        lastDataAtMillis = System.currentTimeMillis();
    }

    protected void appendData(byte[] data) {
        if (data == null) {
            return;
        }
        appendData(data, data.length);
    }

    protected void markReaderFailed(String message) {
        readerFailed = true;
        readerErrorMessage = message;
    }

    public int bufferedSize() {
        synchronized (bufferLock) {
            return buffer.size();
        }
    }

    /**
     * バッファに溜まったデータを「新しい分だけ」取り出してクリアします。
     */
    public byte[] drainData() {
        synchronized (bufferLock) {
            byte[] data = buffer.toByteArray();
            buffer.reset();
            return data;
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
    public byte[] readUntilIdle(long maxWaitMs, long idleMs) throws BtException {
        return readUntilIdle(maxWaitMs, idleMs, true);
    }

    /**
     * @param clearAtStart trueの場合は開始時にバッファを捨てます（都度接続用）。
     *                     falseの場合は接続維持中に溜まった分を含めて返します（セッション用）。
     *                     戻り値は常に「今回取り出した分だけ」で、バッファは空になります。
     */
    public byte[] readUntilIdle(long maxWaitMs, long idleMs, boolean clearAtStart)
            throws BtException {
        if (clearAtStart) {
            synchronized (bufferLock) {
                buffer.reset();
            }
        }
        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + Math.max(0, maxWaitMs);
        while (true) {
            long now = System.currentTimeMillis();
            int size;
            long last;
            synchronized (bufferLock) {
                size = buffer.size();
                last = lastDataAtMillis;
            }

            if (size > 0 && now - last >= idleMs) {
                break;
            }
            if (readerFailed && size == 0 && now - startedAt > 300) {
                throw new BtException(
                        "receive",
                        (name + " reader failed: "
                                + (readerErrorMessage != null ? readerErrorMessage : "unknown")));
            }
            if (now >= deadline) {
                break;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return drainData();
    }
}
