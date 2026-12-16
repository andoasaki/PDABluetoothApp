package com.pdabluetoothapp.bridge

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 時間のかかるBluetooth操作を単一スレッドで直列実行します。
 * APIはジョブIDを返し、クライアントは GET /jobs/{id} で結果を取得します。
 */
class JobManager(context: Context) {

    companion object {
        const val STATUS_RUNNING = "running"
        const val STATUS_DONE = "done"
        const val STATUS_ERROR = "error"
    }

    private class Job(val id: String, val type: String) {
        val createdAt: Long = System.currentTimeMillis()

        @Volatile
        var status: String = STATUS_RUNNING

        @Volatile
        var result: JSONObject? = null

        @Volatile
        var errorStage: String? = null

        @Volatile
        var errorMessage: String? = null

        @Volatile
        var finishedAt: Long = 0L

        fun toJson(): JSONObject {
            val json = JSONObject()
            try {
                json.put("jobId", id)
                json.put("type", type)
                json.put("status", status)
                json.put("createdAt", createdAt)
                if (finishedAt > 0) {
                    json.put("finishedAt", finishedAt)
                    json.put("durationMs", finishedAt - createdAt)
                }
                result?.let { json.put("result", it) }
                if (status == STATUS_ERROR) {
                    val error = JSONObject()
                    error.put("stage", errorStage)
                    error.put("message", errorMessage)
                    json.put("error", error)
                }
            } catch (ignored: Exception) {
                // 無視
            }
            return json
        }
    }

    private val appContext: Context = context.applicationContext
    private val core = BluetoothCore(appContext)
    private val sessionManager = SessionManager()
    private val executor = Executors.newSingleThreadExecutor()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val busy = AtomicBoolean(false)

    fun isBusy(): Boolean = busy.get()

    fun getCore(): BluetoothCore = core

    fun getJobJson(jobId: String): JSONObject? = jobs[jobId]?.toJson()

    fun getSessions(): SessionManager = sessionManager

    fun listConnectedSessionsJson(): JSONArray = sessionManager.listJson()

    fun getActiveSessionCount(): Int = sessionManager.countConnected()

    fun submitConnect(entry: JSONObject): String {
        val job = newJob("connect")
        executor.execute {
            busy.set(true)
            var session: SessionManager.Session? = null
            try {
                val address = BluetoothCore.normalizeAddress(entry.optString("address", ""))
                val existing = sessionManager.get(address)
                if (existing != null && existing.isUsable()) {
                    if (existing.transportName == entry.optString("transport", "")) {
                        val result = JSONObject()
                        result.put("connected", true)
                        result.put("alreadyConnected", true)
                        result.put("address", address)
                        result.put("transport", existing.transportName)
                        result.put("state", existing.state)
                        result.put("connectedAt", existing.connectedAt)
                        finish(job, result)
                        return@execute
                    }
                    sessionManager.removeAndClose(address)
                } else if (existing != null) {
                    sessionManager.removeAndClose(address)
                }

                val transport = core.createTransport(entry)
                val newSession = SessionManager.Session(address, transport)
                session = newSession
                sessionManager.put(newSession)
                transport.setDisconnectListener { reason ->
                    sessionManager.markLost(address, reason)
                }
                transport.connect()
                newSession.connectedAt = System.currentTimeMillis()
                synchronized(newSession) {
                    newSession.state = SessionManager.STATE_CONNECTED
                }

                val result = JSONObject()
                result.put("connected", true)
                result.put("alreadyConnected", false)
                result.put("address", address)
                result.put("transport", transport.name)
                result.put("state", SessionManager.STATE_CONNECTED)
                result.put("connectedAt", newSession.connectedAt)
                finish(job, result)
            } catch (e: BtException) {
                session?.let { sessionManager.removeIfSame(it) }
                fail(job, e)
            } catch (e: Exception) {
                session?.let { sessionManager.removeIfSame(it) }
                fail(job, BtException("connect", e.message.toString(), e))
            } finally {
                busy.set(false)
            }
        }
        return job.id
    }

    fun submitDisconnect(address: String): String {
        val job = newJob("disconnect")
        executor.execute {
            busy.set(true)
            try {
                val normalized = BluetoothCore.normalizeAddress(address)
                val removed = sessionManager.removeAndClose(normalized)
                val result = JSONObject()
                result.put("disconnected", true)
                result.put("address", normalized)
                result.put("wasPresent", removed != null)
                if (removed != null) result.put("stateBefore", removed.state)
                finish(job, result)
            } catch (e: Exception) {
                fail(job, BtException("connect", e.message.toString(), e))
            } finally {
                busy.set(false)
            }
        }
        return job.id
    }

    fun submitScan(timeoutMs: Long): String {
        val job = newJob("scan")
        executor.execute {
            busy.set(true)
            try {
                val devices = core.scanDevices(timeoutMs)
                val result = JSONObject()
                result.put("devices", devices)
                result.put("count", devices.length())
                finish(job, result)
            } catch (e: BtException) {
                fail(job, e)
            } catch (e: Exception) {
                fail(job, BtException("scan", e.message.toString(), e))
            } finally {
                busy.set(false)
            }
        }
        return job.id
    }

    fun submitPrint(entry: JSONObject, payload: ByteArray): String {
        val job = newJob("print")
        executor.execute {
            busy.set(true)
            var transport: Transport? = null
            var persistent = false
            try {
                val session = requireUsableSession(entry)
                if (session != null) {
                    transport = session.transport
                    persistent = true
                } else {
                    transport = core.createTransport(entry)
                    transport.connect()
                }
                transport.write(payload)
                val result = JSONObject()
                result.put("address", entry.optString("address"))
                result.put("transport", transport.name)
                result.put("bytesSent", payload.size)
                result.put("persistent", persistent)
                finish(job, result)
            } catch (e: BtException) {
                fail(job, e)
            } catch (e: Exception) {
                fail(job, BtException("connect", e.message.toString(), e))
            } finally {
                val current = transport
                if (current != null && !persistent) current.close()
                busy.set(false)
            }
        }
        return job.id
    }

    fun submitRead(
        entry: JSONObject,
        query: ByteArray?,
        timeoutMs: Long,
        idleMs: Long,
    ): String {
        val job = newJob("read")
        executor.execute {
            busy.set(true)
            var transport: Transport? = null
            var persistent = false
            try {
                val session = requireUsableSession(entry)
                val data: ByteArray
                if (session != null) {
                    transport = session.transport
                    persistent = true
                    if (query != null && query.isNotEmpty()) transport.write(query)
                    data = transport.readUntilIdle(timeoutMs, idleMs, false)
                } else {
                    transport = core.createTransport(entry)
                    transport.connect()
                    if (query != null && query.isNotEmpty()) transport.write(query)
                    data = transport.readUntilIdle(timeoutMs, idleMs)
                }
                val result = JSONObject()
                result.put("address", entry.optString("address"))
                result.put("transport", transport.name)
                result.put("bytes", data.size)
                result.put("dataBase64", Base64.encodeToString(data, Base64.NO_WRAP))
                result.put("text", String(data, StandardCharsets.UTF_8))
                result.put("persistent", persistent)
                finish(job, result)
            } catch (e: BtException) {
                fail(job, e)
            } catch (e: Exception) {
                fail(job, BtException("receive", e.message.toString(), e))
            } finally {
                val current = transport
                if (current != null && !persistent) current.close()
                busy.set(false)
            }
        }
        return job.id
    }

    @Throws(BtException::class)
    private fun requireUsableSession(entry: JSONObject): SessionManager.Session? {
        val address = BluetoothCore.normalizeAddress(entry.optString("address", ""))
        val session = sessionManager.get(address) ?: return null
        if (!session.isUsable()) {
            val reason = session.disconnectReason
            throw BtException(
                "disconnected",
                "Session for $address is ${session.state}" +
                    (if (reason != null) " ($reason)" else "") +
                    ". Reconnect with POST /devices/connect.",
            )
        }
        val requestedTransport = entry.optString("transport", "")
        if (requestedTransport.isNotEmpty() && requestedTransport != session.transportName) {
            throw BtException(
                "validation",
                "Active session for $address uses transport ${session.transportName}" +
                    " but request transport is $requestedTransport. Disconnect the session first.",
            )
        }
        return session
    }

    fun submitInspect(address: String): String {
        val job = newJob("inspect")
        executor.execute {
            busy.set(true)
            try {
                val existing = sessionManager.get(address)
                if (existing != null) {
                    if (existing.state == SessionManager.STATE_LOST) {
                        sessionManager.removeAndClose(address)
                    } else {
                        throw BtException(
                            "validation",
                            "A session is active for $address. Disconnect it before inspect.",
                        )
                    }
                }
                finish(job, core.inspectBleProfile(address))
            } catch (e: BtException) {
                fail(job, e)
            } catch (e: Exception) {
                fail(job, BtException("discover", e.message.toString(), e))
            } finally {
                busy.set(false)
            }
        }
        return job.id
    }

    fun submitPair(address: String): String {
        val job = newJob("pair")
        executor.execute {
            busy.set(true)
            try {
                val bonded = core.pairDevice(address)
                val result = JSONObject()
                result.put("address", BluetoothCore.normalizeAddress(address))
                result.put("bonded", bonded)
                if (bonded) {
                    finish(job, result)
                } else {
                    fail(job, BtException("pair", "Pairing was not bonded: $address"))
                }
            } catch (e: BtException) {
                fail(job, e)
            } catch (e: Exception) {
                fail(job, BtException("pair", e.message.toString(), e))
            } finally {
                busy.set(false)
            }
        }
        return job.id
    }

    private fun newJob(type: String): Job {
        val job = Job(UUID.randomUUID().toString(), type)
        jobs[job.id] = job
        BridgeLog.add("job queued: $type id=${job.id}")
        return job
    }

    private fun finish(job: Job, result: JSONObject) {
        job.result = result
        job.status = STATUS_DONE
        job.finishedAt = System.currentTimeMillis()
        BridgeLog.add("job done: ${job.type} id=${job.id}")
    }

    private fun fail(job: Job, e: BtException) {
        job.status = STATUS_ERROR
        job.errorStage = e.stage
        job.errorMessage = e.message
        job.finishedAt = System.currentTimeMillis()
        BridgeLog.add("job error: ${job.type} stage=${e.stage} msg=${e.message}")
    }

    fun shutdown() {
        sessionManager.closeAll()
        executor.shutdownNow()
        jobs.clear()
    }
}
