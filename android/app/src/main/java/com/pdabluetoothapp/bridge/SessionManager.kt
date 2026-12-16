package com.pdabluetoothapp.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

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
class SessionManager {

    companion object {
        const val STATE_CONNECTING = "connecting"
        const val STATE_CONNECTED = "connected"
        const val STATE_LOST = "lost"
    }

    class Session internal constructor(
        val address: String,
        val transport: Transport,
    ) {
        val transportName: String = transport.name

        @Volatile
        var state: String = STATE_CONNECTING

        @Volatile
        var connectedAt: Long = 0

        @Volatile
        var disconnectedAt: Long = 0

        @Volatile
        var disconnectReason: String? = null

        fun isUsable(): Boolean {
            return STATE_CONNECTED == state && transport.isConnected()
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    fun get(address: String?): Session? {
        if (address == null) {
            return null
        }
        return sessions[BluetoothCore.normalizeAddress(address)]
    }

    fun put(session: Session) {
        sessions[session.address] = session
    }

    /** 予期しない切断を記録します。既にlostの場合は何もしません。 */
    fun markLost(address: String, reason: String) {
        val session = get(address) ?: return
        synchronized(session) {
            if (STATE_LOST == session.state) {
                return
            }
            session.state = STATE_LOST
            session.disconnectedAt = System.currentTimeMillis()
            session.disconnectReason = reason
        }
        BridgeLog.add("session lost: ${session.address} reason=$reason")
        // 残っているリソースは非同期で閉じます（セッション自体は状態確認用に残します）
        val transport = session.transport
        Thread({ transport.close() }, "session-cleanup").start()
    }

    /**
     * セッションを取り除いてTransportを閉じます。
     * @return 取り除いたセッション（無ければnull）
     */
    fun removeAndClose(address: String?): Session? {
        if (address == null) {
            return null
        }
        val session = sessions.remove(BluetoothCore.normalizeAddress(address))
        if (session != null) {
            try {
                session.transport.close()
            } catch (ignored: RuntimeException) {
                // 無視します
            }
        }
        return session
    }

    /** connect失敗時の後始末用に、同じインスタンスだけを取り除きます。 */
    fun removeIfSame(expected: Session) {
        sessions.remove(expected.address, expected)
        try {
            expected.transport.close()
        } catch (ignored: RuntimeException) {
            // 無視します
        }
    }

    fun closeAll() {
        for (session in ArrayList(sessions.values)) {
            removeAndClose(session.address)
        }
    }

    fun countConnected(): Int {
        var count = 0
        for (session in sessions.values) {
            if (STATE_CONNECTED == session.state) {
                count++
            }
        }
        return count
    }

    fun listJson(): JSONArray {
        val out = JSONArray()
        for (session in sessions.values) {
            val item = JSONObject()
            try {
                item.put("address", session.address)
                item.put("transport", session.transportName)
                item.put("state", session.state)
                if (session.connectedAt > 0) {
                    item.put("connectedAt", session.connectedAt)
                }
                if (session.disconnectedAt > 0) {
                    item.put("disconnectedAt", session.disconnectedAt)
                }
                if (session.disconnectReason != null) {
                    item.put("reason", session.disconnectReason)
                }
            } catch (ignored: Exception) {
                // 無視します
            }
            out.put(item)
        }
        return out
    }

    /** テストや状態確認用に現在のセッション一覧を返します。 */
    fun list(): List<Session> {
        return ArrayList(sessions.values)
    }
}
