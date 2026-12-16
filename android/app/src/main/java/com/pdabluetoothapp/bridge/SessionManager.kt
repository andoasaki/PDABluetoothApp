package com.pdabluetoothapp.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 維持接続セッションをメモリ上だけで管理します。
 * 状態は connecting / connected / lost の3つです。
 * 予期しない切断は lost として残し、明示的な切断では削除します。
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
        var connectedAt: Long = 0L

        @Volatile
        var disconnectedAt: Long = 0L

        @Volatile
        var disconnectReason: String? = null

        fun isUsable(): Boolean = state == STATE_CONNECTED && transport.isConnected()
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    fun get(address: String?): Session? {
        if (address == null) return null
        return sessions[BluetoothCore.normalizeAddress(address)]
    }

    fun put(session: Session) {
        sessions[session.address] = session
    }

    fun markLost(address: String, reason: String) {
        val session = get(address) ?: return
        synchronized(session) {
            if (session.state == STATE_LOST) return
            session.state = STATE_LOST
            session.disconnectedAt = System.currentTimeMillis()
            session.disconnectReason = reason
        }
        BridgeLog.add("session lost: ${session.address} reason=$reason")
        val transport = session.transport
        Thread({ transport.close() }, "session-cleanup").start()
    }

    fun removeAndClose(address: String?): Session? {
        if (address == null) return null
        val session = sessions.remove(BluetoothCore.normalizeAddress(address))
        if (session != null) {
            try {
                session.transport.close()
            } catch (ignored: RuntimeException) {
                // 無視
            }
        }
        return session
    }

    fun removeIfSame(expected: Session) {
        sessions.remove(expected.address, expected)
        try {
            expected.transport.close()
        } catch (ignored: RuntimeException) {
            // 無視
        }
    }

    fun closeAll() {
        for (session in sessions.values.toList()) {
            removeAndClose(session.address)
        }
    }

    fun countConnected(): Int = sessions.values.count { it.state == STATE_CONNECTED }

    fun listJson(): JSONArray {
        val result = JSONArray()
        for (session in sessions.values) {
            val item = JSONObject()
            try {
                item.put("address", session.address)
                item.put("transport", session.transportName)
                item.put("state", session.state)
                if (session.connectedAt > 0) item.put("connectedAt", session.connectedAt)
                if (session.disconnectedAt > 0) item.put("disconnectedAt", session.disconnectedAt)
                session.disconnectReason?.let { item.put("reason", it) }
            } catch (ignored: Exception) {
                // 無視
            }
            result.put(item)
        }
        return result
    }

    fun list(): List<Session> = sessions.values.toList()
}
