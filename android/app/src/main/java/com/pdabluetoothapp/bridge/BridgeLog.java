package com.pdabluetoothapp.bridge;

import org.json.JSONArray;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;

/**
 * 現場切り分け用の簡易インメモリログ。
 * RNの設定画面とlocalhost API ({@code GET /health} の補助情報) から参照できます。
 */
public final class BridgeLog {

    private static final int MAX_LINES = 300;
    private static final Deque<String> LINES = new ArrayDeque<>();
    private static final SimpleDateFormat FORMAT =
            new SimpleDateFormat("HH:mm:ss", Locale.JAPAN);

    private BridgeLog() {
    }

    public static synchronized void add(String message) {
        String line = "[" + FORMAT.format(new Date()) + "] " + message;
        LINES.addLast(line);
        while (LINES.size() > MAX_LINES) {
            LINES.removeFirst();
        }
    }

    /** 新しい順に返します。 */
    public static synchronized JSONArray snapshotJson() {
        JSONArray out = new JSONArray();
        for (String line : LINES) {
            out.put(line);
        }
        // 新しい順にしたいので逆順へ詰め直します
        JSONArray reversed = new JSONArray();
        for (int i = out.length() - 1; i >= 0; i--) {
            reversed.put(out.optString(i));
        }
        return reversed;
    }
}
