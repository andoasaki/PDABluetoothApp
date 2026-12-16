package com.pdabluetoothapp.bridge

import android.content.Context
import android.util.Base64
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * localhost限定のHTTP APIサーバー。
 * ブラウザ（HTTPSページ）から http://127.0.0.1:8765 へfetchする利用を想定し、
 * CORSとPrivate Network Access用ヘッダーを付与します。
 */
class BridgeHttpServer(
    context: Context,
    val port: Int,
    private val jobManager: JobManager,
    private val onActivity: Runnable?,
    private val onShutdownRequest: Runnable?,
) : NanoHTTPD("127.0.0.1", port) {

    companion object {
        const val MIME_JSON = "application/json"

        private fun clamp(value: Long, min: Long, max: Long): Long = maxOf(min, minOf(max, value))

        private fun parseLongOr(text: String?, fallback: Long): Long {
            if (text == null) return fallback
            return try {
                text.trim().toLong()
            } catch (e: NumberFormatException) {
                fallback
            }
        }
    }

    private val appContext: Context = context.applicationContext

    override fun serve(session: IHTTPSession): Response {
        try {
            onActivity?.run()
            val uri = session.uri ?: "/"
            val method = session.method
            BridgeLog.add("$method $uri")

            if (method == Method.OPTIONS) {
                return withCors(newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_JSON, ""))
            }

            if (method == Method.GET && uri == "/health") {
                return withCors(json(Response.Status.OK, healthJson()))
            }

            if (method == Method.POST && uri == "/print") {
                return handlePrint(session)
            }

            if (method == Method.POST && uri == "/scale/read") {
                return handleRead(session)
            }

            if (method == Method.POST && uri == "/devices/disconnect") {
                val input = readJsonBody(session)
                val address = jsonStringOrNull(input, "address")
                if (address.isNullOrBlank()) {
                    return withCors(
                        error(Response.Status.BAD_REQUEST, "validation", "address is required"),
                    )
                }
                val jobId = jobManager.submitDisconnect(address)
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
            }

            if (method == Method.POST && uri == "/devices/connect") {
                val input = readJsonBody(session)
                val descriptor = jobManager.getCore().validateDescriptor(
                    jsonStringOrNull(input, "address"),
                    jsonStringOrNull(input, "transport"),
                    jsonStringOrNull(input, "serviceUuid"),
                    jsonStringOrNull(input, "writeUuid"),
                    jsonStringOrNull(input, "notifyUuid"),
                )
                val jobId = jobManager.submitConnect(descriptor)
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
            }

            if (method == Method.POST && uri == "/devices/pair") {
                val input = readJsonBody(session)
                val address = jsonStringOrNull(input, "address")
                if (address.isNullOrBlank()) {
                    return withCors(
                        error(Response.Status.BAD_REQUEST, "validation", "address is required"),
                    )
                }
                val jobId = jobManager.submitPair(address)
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
            }

            if (method == Method.POST && uri == "/devices/inspect") {
                val input = readJsonBody(session)
                val address = jsonStringOrNull(input, "address")
                if (address.isNullOrBlank()) {
                    return withCors(
                        error(Response.Status.BAD_REQUEST, "validation", "address is required"),
                    )
                }
                val jobId = jobManager.submitInspect(address)
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
            }

            if (method == Method.POST && uri == "/devices/scan") {
                val input = readJsonBody(session)
                val timeoutMs = clamp(input.optLong("timeoutMs", 8000L), 1000L, 30000L)
                val jobId = jobManager.submitScan(timeoutMs)
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
            }

            if (method == Method.GET && uri == "/devices/connected") {
                val sessions = jobManager.listConnectedSessionsJson()
                val body = JSONObject().apply {
                    put("sessions", sessions)
                    put("count", sessions.length())
                }
                return withCors(json(Response.Status.OK, body))
            }

            if (method == Method.GET && (uri == "/devices" || uri == "/devices/paired")) {
                val devices = jobManager.getCore().getBondedDevicesJson()
                val body = JSONObject().apply {
                    put("devices", devices)
                    put("count", devices.length())
                }
                return withCors(json(Response.Status.OK, body))
            }

            if (method == Method.POST && uri == "/shutdown") {
                val body = JSONObject().apply { put("ok", true) }
                onShutdownRequest?.let { request ->
                    Thread {
                        try {
                            Thread.sleep(150)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                        request.run()
                    }.start()
                }
                return withCors(json(Response.Status.OK, body))
            }

            if (method == Method.GET && uri.startsWith("/jobs/")) {
                val jobId = uri.substring("/jobs/".length).replace("/", "")
                val job = jobManager.getJobJson(jobId)
                if (job == null) {
                    return withCors(
                        error(Response.Status.NOT_FOUND, "validation", "job not found: $jobId"),
                    )
                }
                return withCors(json(Response.Status.OK, job))
            }

            if (method == Method.GET && uri == "/") {
                return withCors(json(Response.Status.OK, rootJson()))
            }

            return withCors(
                error(Response.Status.NOT_FOUND, "validation", "unknown endpoint: $method $uri"),
            )
        } catch (e: BtException) {
            return withCors(error(statusForStage(e.stage), e.stage, e.message ?: ""))
        } catch (e: JSONException) {
            return withCors(
                error(
                    Response.Status.BAD_REQUEST,
                    "validation",
                    "invalid JSON: ${e.message}",
                ),
            )
        } catch (e: Exception) {
            BridgeLog.add("http error: $e")
            return withCors(
                error(
                    Response.Status.INTERNAL_ERROR,
                    "internal",
                    e.message ?: e.toString(),
                ),
            )
        }
    }

    private fun handleRead(session: IHTTPSession): Response {
        val contentType = header(session, "content-type")
        var query: ByteArray? = null
        val address: String?
        val transport: String?
        val serviceUuid: String?
        val writeUuid: String?
        val notifyUuid: String?
        var timeoutMs = 10000L
        var idleMs = 800L

        if (contentType?.contains("application/octet-stream") == true) {
            val body = readBody(session)
            query = body.takeIf { it.isNotEmpty() }
            address = queryParam(session, "address")
            transport = queryParam(session, "transport")
            serviceUuid = queryParam(session, "serviceUuid")
            writeUuid = queryParam(session, "writeUuid")
            notifyUuid = queryParam(session, "notifyUuid")
            timeoutMs = parseLongOr(queryParam(session, "timeoutMs"), timeoutMs)
            idleMs = parseLongOr(queryParam(session, "idleMs"), idleMs)
        } else {
            val input = readJsonBody(session)
            val encoded = jsonStringOrNull(input, "queryBase64")
            if (!encoded.isNullOrEmpty()) {
                query = try {
                    Base64.decode(encoded, Base64.DEFAULT)
                } catch (e: IllegalArgumentException) {
                    return withCors(
                        error(
                            Response.Status.BAD_REQUEST,
                            "validation",
                            "queryBase64 is not valid Base64: ${e.message}",
                        ),
                    )
                }
            }
            address = jsonStringOrNull(input, "address")
            transport = jsonStringOrNull(input, "transport")
            serviceUuid = jsonStringOrNull(input, "serviceUuid")
            writeUuid = jsonStringOrNull(input, "writeUuid")
            notifyUuid = jsonStringOrNull(input, "notifyUuid")
            timeoutMs = input.optLong("timeoutMs", timeoutMs)
            idleMs = input.optLong("idleMs", idleMs)
        }

        timeoutMs = clamp(timeoutMs, 500L, 60000L)
        idleMs = clamp(idleMs, 50L, 10000L)

        val descriptor = jobManager.getCore().validateDescriptor(
            address,
            transport,
            serviceUuid,
            writeUuid,
            notifyUuid,
        )
        val jobId = jobManager.submitRead(descriptor, query, timeoutMs, idleMs)
        return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
    }

    private fun handlePrint(session: IHTTPSession): Response {
        val contentType = header(session, "content-type")
        val payload: ByteArray
        val address: String?
        val transport: String?
        val serviceUuid: String?
        val writeUuid: String?
        val notifyUuid: String?

        if (contentType?.contains("application/octet-stream") == true) {
            payload = readBody(session)
            address = queryParam(session, "address")
            transport = queryParam(session, "transport")
            serviceUuid = queryParam(session, "serviceUuid")
            writeUuid = queryParam(session, "writeUuid")
            notifyUuid = queryParam(session, "notifyUuid")
        } else {
            val input = readJsonBody(session)
            var encoded = jsonStringOrNull(input, "dataBase64")
            if (encoded.isNullOrEmpty()) {
                encoded = jsonStringOrNull(input, "data")
            }
            if (encoded.isNullOrEmpty()) {
                return withCors(
                    error(
                        Response.Status.BAD_REQUEST,
                        "validation",
                        "dataBase64 is required for JSON print requests",
                    ),
                )
            }
            payload = try {
                Base64.decode(encoded, Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                return withCors(
                    error(
                        Response.Status.BAD_REQUEST,
                        "validation",
                        "dataBase64 is not valid Base64: ${e.message}",
                    ),
                )
            }
            address = jsonStringOrNull(input, "address")
            transport = jsonStringOrNull(input, "transport")
            serviceUuid = jsonStringOrNull(input, "serviceUuid")
            writeUuid = jsonStringOrNull(input, "writeUuid")
            notifyUuid = jsonStringOrNull(input, "notifyUuid")
        }

        if (payload.isEmpty()) {
            return withCors(
                error(Response.Status.BAD_REQUEST, "validation", "print payload is empty"),
            )
        }

        val descriptor = jobManager.getCore().validateDescriptor(
            address,
            transport,
            serviceUuid,
            writeUuid,
            notifyUuid,
        )
        val jobId = jobManager.submitPrint(descriptor, payload)
        return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)))
    }

    private fun healthJson(): JSONObject {
        val core = jobManager.getCore()
        val missing = JSONArray()
        BluetoothPermissions.missingEssential(appContext).forEach { missing.put(it) }
        return JSONObject().apply {
            put("ok", true)
            put("serviceRunning", true)
            put("port", port)
            put("bluetoothPresent", core.isAdapterPresent())
            put("bluetoothEnabled", core.isBluetoothEnabled())
            put("busy", jobManager.isBusy())
            put("activeSessions", jobManager.getActiveSessionCount())
            put(
                "permissions",
                JSONObject().apply {
                    put("scan", BluetoothPermissions.hasScan(appContext))
                    put("connect", BluetoothPermissions.hasConnect(appContext))
                    put("notifications", BluetoothPermissions.hasNotifications(appContext))
                },
            )
            put("missingPermissions", missing)
            put("time", System.currentTimeMillis())
        }
    }

    private fun rootJson(): JSONObject {
        return JSONObject().apply {
            put("service", "pdabridge")
            put("port", port)
            put(
                "endpoints",
                JSONArray(
                    listOf(
                        "GET /health",
                        "GET /devices",
                        "GET /devices/connected",
                        "POST /devices/scan",
                        "POST /devices/inspect",
                        "POST /devices/pair",
                        "POST /devices/connect",
                        "POST /devices/disconnect",
                        "POST /print",
                        "POST /scale/read",
                        "GET /jobs/{id}",
                        "POST /shutdown",
                    ),
                ),
            )
        }
    }

    private fun jsonStringOrNull(json: JSONObject, name: String): String? {
        if (!json.has(name) || json.isNull(name)) return null
        return json.optString(name)
    }

    private fun readJsonBody(session: IHTTPSession): JSONObject {
        val body = readBody(session)
        if (body.isEmpty()) return JSONObject()
        val text = String(body, StandardCharsets.UTF_8).trim()
        if (text.isEmpty()) return JSONObject()
        return JSONObject(text)
    }

    private fun readBody(session: IHTTPSession): ByteArray {
        val input: InputStream = session.inputStream ?: return ByteArray(0)
        val contentLength = header(session, "content-length")
        if (contentLength != null) {
            val length = try {
                contentLength.trim().toInt()
            } catch (e: NumberFormatException) {
                -1
            }
            if (length >= 0) {
                val data = ByteArray(length)
                var offset = 0
                while (offset < length) {
                    val count = input.read(data, offset, length - offset)
                    if (count < 0) break
                    offset += count
                }
                return if (offset == length) data else data.copyOf(offset)
            }
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count > 0) out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun queryParam(session: IHTTPSession, name: String): String? {
        val parameters = session.parameters ?: return null
        val values = parameters[name] ?: return null
        return values.firstOrNull()
    }

    private fun header(session: IHTTPSession, name: String): String? {
        val headers = session.headers ?: return null
        headers[name]?.let { return it }
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) return value
        }
        return null
    }

    private fun json(status: Response.Status, body: JSONObject?): Response {
        return newFixedLengthResponse(status, MIME_JSON, body?.toString() ?: "{}")
    }

    private fun error(status: Response.Status, stage: String, message: String): Response {
        val body = JSONObject().apply {
            put("ok", false)
            put(
                "error",
                JSONObject().apply {
                    put("stage", stage)
                    put("message", message)
                },
            )
        }
        return json(status, body)
    }

    private fun withCors(response: Response): Response {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        response.addHeader(
            "Access-Control-Allow-Headers",
            "Content-Type, Authorization, X-Requested-With",
        )
        response.addHeader("Access-Control-Max-Age", "86400")
        response.addHeader("Access-Control-Allow-Private-Network", "true")
        return response
    }

    private fun statusForStage(stage: String): Response.Status {
        return when (stage) {
            "permission" -> Response.Status.FORBIDDEN
            "disconnected" -> Response.Status.CONFLICT
            "validation" -> Response.Status.BAD_REQUEST
            else -> Response.Status.INTERNAL_ERROR
        }
    }
}
