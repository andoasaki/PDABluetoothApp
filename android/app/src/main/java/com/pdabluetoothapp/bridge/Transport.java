package com.pdabluetoothapp.bridge;

import java.io.ByteArrayOutputStream;

/**
 * トランスポート（SPP / BLE）の共通基盤。
 *
 * 1回の操作は「connect → write（任意）→ readUntilIdle（任意）→ close」で完結します。
 * 受信バッファと「無受信で打ち切る」ロジックをここに集約し、
 * SPPの読み取りスレッドとBLEのNotificationコールバックの両方から
 * {@link #appendData} を呼ぶ形にしています。
 */
public abstract class Transport {

    private final String name;
    private final Object bufferLock = new Object();
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private volatile long lastDataAtMillis = 0;
    private volatile boolean readerFailed = false;
    private volatile String readerErrorMessage = null;

    protected Transport(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public abstract void connect() throws BtException;

    public abstract void write(byte[] data) throws BtException;

    public abstract void close();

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
     * データを受信し切るまで待ちます。
     * 「最初のデータ以降、idleMs の間新しいデータが来なければ終了」し、
     * データが一切来なければ maxWaitMs で終了します（計量器の1回読み取り用）。
     *
     * @param maxWaitMs 最大待ち時間
     * @param idleMs    無受信で終了とみなす時間
     * @return 受信したバイト列（無ければ空配列）
     */
    public byte[] readUntilIdle(long maxWaitMs, long idleMs) throws BtException {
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
        synchronized (bufferLock) {
            return buffer.toByteArray();
        }
    }
}
