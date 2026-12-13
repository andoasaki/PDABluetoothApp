package com.pdabluetoothapp.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 維持接続セッションをメモリ上のみで保持します（永続化はしません）。
 *
 * 状態:
 *   connecting : 接続試行中（ジョブ実行中のみ）
 *   connected  : 接続維持中
 *   lost       : 予期せず切断された（gattserverdisconnected 相当）。
 *                Web側が状態ポーリングで検知できるよう、次に
 *                disconnect / 再connect されるまで保持します。
 *
 * 意図的なdisconnectは通知せず、セッション自体を削除します。
 */
public class SessionManager {

    public static final String STATE_CONNECTING = "connecting";
    public static final String STATE_CONNECTED = "connected";
    public static final String STATE_LOST = "lost";

    public static final class Session {
        public final String address;
        public final String transportName;
        public final Transport transport;
        public volatile String state = STATE_CONNECTING;
        public volatile long connectedAt = 0;
        public volatile long disconnectedAt = 0;
        public volatile String disconnectReason = null;

        Session(String address, Transport transport) {
            this.address = address;
            this.transport = transport;
            this.transportName = transport.getName();
        }

        public boolean isUsable() {
            return STATE_CONNECTED.equals(state) && transport.isConnected();
        }
    }

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public Session get(String address) {
        if (address == null) {
            return null;
        }
        return sessions.get(BluetoothCore.normalizeAddress(address));
    }

    public void put(Session session) {
        sessions.put(session.address, session);
    }

    /** 予期しない切断を記録します。既にlostの場合は何もしません。 */
    public void markLost(String address, String reason) {
        Session session = get(address);
        if (session == null) {
            return;
        }
        synchronized (session) {
            if (STATE_LOST.equals(session.state)) {
                return;
            }
            session.state = STATE_LOST;
            session.disconnectedAt = System.currentTimeMillis();
            session.disconnectReason = reason;
        }
        BridgeLog.add("session lost: " + session.address + " reason=" + reason);
        // 残っているリソースは非同期で閉じます（セッション自体は状態確認用に残します）
        Transport transport = session.transport;
        new Thread(transport::close, "session-cleanup").start();
    }

    /**
     * セッションを取り除いてTransportを閉じます。
     * @return 取り除いたセッション（無ければnull）
     */
    public Session removeAndClose(String address) {
        if (address == null) {
            return null;
        }
        Session session = sessions.remove(BluetoothCore.normalizeAddress(address));
        if (session != null) {
            try {
                session.transport.close();
            } catch (RuntimeException ignored) {
                // 無視します
            }
        }
        return session;
    }

    /** connect失敗時の後始末用に、同じインスタンスだけを取り除きます。 */
    public void removeIfSame(Session expected) {
        sessions.remove(expected.address, expected);
        try {
            expected.transport.close();
        } catch (RuntimeException ignored) {
            // 無視します
        }
    }

    public void closeAll() {
        for (Session session : new ArrayList<>(sessions.values())) {
            removeAndClose(session.address);
        }
    }

    public int countConnected() {
        int count = 0;
        for (Session session : sessions.values()) {
            if (STATE_CONNECTED.equals(session.state)) {
                count++;
            }
        }
        return count;
    }

    public JSONArray listJson() {
        JSONArray out = new JSONArray();
        for (Session session : sessions.values()) {
            JSONObject item = new JSONObject();
            try {
                item.put("address", session.address);
                item.put("transport", session.transportName);
                item.put("state", session.state);
                if (session.connectedAt > 0) {
                    item.put("connectedAt", session.connectedAt);
                }
                if (session.disconnectedAt > 0) {
                    item.put("disconnectedAt", session.disconnectedAt);
                }
                if (session.disconnectReason != null) {
                    item.put("reason", session.disconnectReason);
                }
            } catch (JSONException ignored) {
                // 無視します
            }
            out.put(item);
        }
        return out;
    }

    /** テストや状態確認用に現在のセッション一覧を返します。 */
    public List<Session> list() {
        return new ArrayList<>(sessions.values());
    }
}
