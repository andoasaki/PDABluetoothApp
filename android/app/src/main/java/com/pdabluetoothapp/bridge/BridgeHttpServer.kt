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
 * localhost向けHTTP APIサーバー。
 *
 * 前提は「ブラウザ（HTTPS）→ http://127.0.0.1:{port}」へのfetchが通ること。
 * 通らない場合のフォールバックは実装しませんが、CORSと
 * Private Network Access（Access-Control-Allow-Private-Network）には
 * 最初から対応しておきます。
 *
 * API一覧:
 *   GET  /health
 *   GET  /devices                    (Android側のペアリング済み一覧のみ)
 *   POST /devices/scan      -> {jobId}   (GET /jobs/{id} で結果待ち)
 *   POST /devices/inspect   -> {jobId}   (BLEのGATTプロファイルを返却。保存しません)
 *   POST /devices/pair      -> {jobId}
 *   POST /devices/connect   -> {jobId}   (接続を維持。セッションはメモリ上のみ)
 *   POST /devices/disconnect -> {jobId}
 *   GET  /devices/connected            (維持中セッションとLOST状態を返却)
 *   POST /print             -> {jobId}   (octet-stream または JSON {dataBase64})
 *   POST /scale/read        -> {jobId}   (JSON または octet-stream の問い合わせ)
 *   GET  /jobs/{id}
 *   POST /shutdown
 *
 * ブリッジは機器設定を保存しません。/print と /scale/read では
 * Web側DBで管理する機器設定（address / transport / BLE用UUID）を
 * 毎回リクエストに含めてください。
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

        private fun clamp(value: Long, min: Long, max: Long): Long {
            return maxOf(min, minOf(max, value))
        }

        private fun parseLong(text: String?, fallback: Long): Long {
            if (text == null) {
                return fallback
            }
            return try {
                text.trim().toLong()
            } catch (e: NumberFormatException) {
                fallback
            }
        }
    }

    private val context: Context = context.applicationContext

    override fun serve(session: IHTTPSession): Response {
        return try {
            onActivity?.run()
            val uri = session.uri ?: "/"
            val method = session.method
            BridgeLog.add("$method $uri")

            if (method == Method.OPTIONS) {
                return withCors(newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_JSON, ""))
            }

            if ("/health" == uri && method == Method.GET) {
                return withCors(json(Response.Status.OK, healthJson()))
            }
            if ("/devices/disconnect" == uri && method == Method.POST) {
                val input = readJsonBody(session)
                val address = optStringOrNull(input, "address")
                if (address == null || address.trim().isEmpty()) {
                    return withCors(
                        error(Response.Status.BAD_REQUEST, "validation", "address is required"),
                    )
                }
                val jobId = jobManager.submitDisconnect(address)
                return withCors(
                    json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
                )
            }
            if ("/devices/connect" == uri && method == Method.POST) {
                val input = readJsonBody(session)
                val entry = jobManager.getCore().validateDescriptor(
                    optStringOrNull(input, "address"),
                    optStringOrNull(input, "transport"),
                    optStringOrNull(input, "serviceUuid"),
                    optStringOrNull(input, "writeUuid"),
                    optStringOrNull(input, "notifyUuid"),
                )
                val jobId = jobManager.submitConnect(entry)
                return withCors(
                    json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
                )
            }
            if ("/devices/pair" == uri && method == Method.POST) {
                val input = readJsonBody(session)
                val address = input.optString("address", "")
                if (address.isBlank()) {
                    return withCors(
                        error(Response.Status.BAD_REQUEST, "validation", "address is required"),
                    )
                }
                val jobId = jobManager.submitPair(address)
                return withCors(
                    json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
                )
            }
            if ("/devices/inspect" == uri && method == Method.POST) {
                val input = readJsonBody(session)
                val address = input.optString("address", "")
                if (address.isBlank()) {
                    return withCors(
                        error(Response.Status.BAD_REQUEST, "validation", "address is required"),
                    )
                }
                val jobId = jobManager.submitInspect(address)
                return withCors(
                    json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
                )
            }
            if ("/devices/scan" == uri && method == Method.POST) {
                val input = readJsonBody(session)
                val timeoutMs = clamp(input.optLong("timeoutMs", 8000), 1000, 30000)
                val jobId = jobManager.submitScan(timeoutMs)
                return withCors(
                    json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
                )
            }
            if ("/print" == uri && method == Method.POST) {
                return handlePrint(session)
            }
            if ("/scale/read" == uri && method == Method.POST) {
                return handleRead(session)
            }
            if ("/devices/connected" == uri && method == Method.GET) {
                val sessions = jobManager.listConnectedSessionsJson()
                val body = JSONObject()
                body.put("sessions", sessions)
                body.put("count", sessions.length())
                return withCors(json(Response.Status.OK, body))
            }
            if (("/devices" == uri || "/devices/paired" == uri) && method == Method.GET) {
                val body = JSONObject()
                val devices = jobManager.getCore().getBondedDevicesJson()
                body.put("devices", devices)
                body.put("count", devices.length())
                return withCors(json(Response.Status.OK, body))
            }

            if ("/shutdown" == uri && method == Method.POST) {
                val body = JSONObject()
                body.put("ok", true)
                onShutdownRequest?.let { request ->
                    Thread {
                        try {
                            Thread.sleep(150)
                        } catch (ignored: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                        request.run()
                    }.start()
                }
                return withCors(json(Response.Status.OK, body))
            }

            if (uri.startsWith("/jobs/") && method == Method.GET) {
                val jobId = uri.substring("/jobs/".length).replace("/", "")
                val job = jobManager.getJobJson(jobId)
                if (job == null) {
                    return withCors(
                        error(
                            Response.Status.NOT_FOUND,
                            "validation",
                            "job not found: $jobId",
                        ),
                    )
                }
                return withCors(json(Response.Status.OK, job))
            }

            if ("/" == uri && method == Method.GET) {
                val body = JSONObject()
                body.put("service", "pdabridge")
                body.put("port", port)
                body.put(
                    "endpoints",
                    JSONArray(
                        arrayOf(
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
                return withCors(json(Response.Status.OK, body))
            }

            withCors(
                error(
                    Response.Status.NOT_FOUND,
                    "validation",
                    "unknown endpoint: $method $uri",
                ),
            )
        } catch (e: BtException) {
            withCors(error(statusForStage(e.stage), e.stage, e.message ?: ""))
        } catch (e: JSONException) {
            withCors(
                error(
                    Response.Status.BAD_REQUEST,
                    "validation",
                    "invalid JSON: ${e.message}",
                ),
            )
        } catch (e: Exception) {
            BridgeLog.add("http error: $e")
            withCors(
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

        if (contentType != null && contentType.contains("application/octet-stream")) {
            val body = readBody(session)
            query = if (body.isNotEmpty()) body else null
            address = queryParam(session, "address")
            transport = queryParam(session, "transport")
            serviceUuid = queryParam(session, "serviceUuid")
            writeUuid = queryParam(session, "writeUuid")
            notifyUuid = queryParam(session, "notifyUuid")
            timeoutMs = parseLong(queryParam(session, "timeoutMs"), timeoutMs)
            idleMs = parseLong(queryParam(session, "idleMs"), idleMs)
        } else {
            val input = readJsonBody(session)
            val encoded = optStringOrNull(input, "queryBase64")
            if (encoded != null && encoded.isNotEmpty()) {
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
            address = optStringOrNull(input, "address")
            transport = optStringOrNull(input, "transport")
            serviceUuid = optStringOrNull(input, "serviceUuid")
            writeUuid = optStringOrNull(input, "writeUuid")
            notifyUuid = optStringOrNull(input, "notifyUuid")
            timeoutMs = input.optLong("timeoutMs", timeoutMs)
            idleMs = input.optLong("idleMs", idleMs)
        }

        timeoutMs = clamp(timeoutMs, 500, 60000)
        idleMs = clamp(idleMs, 50, 10000)

        val entry = jobManager.getCore().validateDescriptor(
            address,
            transport,
            serviceUuid,
            writeUuid,
            notifyUuid,
        )
        val jobId = jobManager.submitRead(entry, query, timeoutMs, idleMs)
        return withCors(
            json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
        )
    }

    private fun handlePrint(session: IHTTPSession): Response {
        val contentType = header(session, "content-type")
        val payload: ByteArray
        val address: String?
        val transport: String?
        val serviceUuid: String?
        val writeUuid: String?
        val notifyUuid: String?

        if (contentType != null && contentType.contains("application/octet-stream")) {
            payload = readBody(session)
            address = queryParam(session, "address")
            transport = queryParam(session, "transport")
            serviceUuid = queryParam(session, "serviceUuid")
            writeUuid = queryParam(session, "writeUuid")
            notifyUuid = queryParam(session, "notifyUuid")
        } else {
            val input = readJsonBody(session)
            var encoded = optStringOrNull(input, "dataBase64")
            if (encoded == null || encoded.isEmpty()) {
                encoded = optStringOrNull(input, "data")
            }
            if (encoded == null || encoded.isEmpty()) {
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
            address = optStringOrNull(input, "address")
            transport = optStringOrNull(input, "transport")
            serviceUuid = optStringOrNull(input, "serviceUuid")
            writeUuid = optStringOrNull(input, "writeUuid")
            notifyUuid = optStringOrNull(input, "notifyUuid")
        }

        if (payload.isEmpty()) {
            return withCors(
                error(Response.Status.BAD_REQUEST, "validation", "print payload is empty"),
            )
        }

        val entry = jobManager.getCore().validateDescriptor(
            address,
            transport,
            serviceUuid,
            writeUuid,
            notifyUuid,
        )
        val jobId = jobManager.submitPrint(entry, payload)
        return withCors(
            json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)),
        )
    }

    private fun healthJson(): JSONObject {
        val core = jobManager.getCore()
        val body = JSONObject()
        body.put("ok", true)
        body.put("serviceRunning", true)
        body.put("port", port)
        body.put("bluetoothPresent", core.isAdapterPresent())
        body.put("bluetoothEnabled", core.isBluetoothEnabled())
        body.put("busy", jobManager.isBusy())
        body.put("activeSessions", jobManager.getActiveSessionCount())

        val permissions = JSONObject()
        permissions.put("scan", BluetoothPermissions.hasScan(context))
        permissions.put("connect", BluetoothPermissions.hasConnect(context))
        permissions.put("notifications", BluetoothPermissions.hasNotifications(context))
        body.put("permissions", permissions)

        val missing = JSONArray()
        for (permission in BluetoothPermissions.missingEssential(context)) {
            missing.put(permission)
        }
        body.put("missingPermissions", missing)
        body.put("time", System.currentTimeMillis())
        return body
    }

    // ------------------------------------------------------------------ helpers

    private fun optStringOrNull(json: JSONObject, name: String): String? {
        if (!json.has(name) || json.isNull(name)) {
            return null
        }
        return json.optString(name)
    }

    @Throws(IOException::class, JSONException::class)
    private fun readJsonBody(session: IHTTPSession): JSONObject {
        val body = readBody(session)
        if (body.isEmpty()) {
            return JSONObject()
        }
        val text = String(body, StandardCharsets.UTF_8).trim()
        if (text.isEmpty()) {
            return JSONObject()
        }
        return JSONObject(text)
    }

    @Throws(IOException::class)
    private fun readBody(session: IHTTPSession): ByteArray {
        val input: InputStream = session.inputStream ?: return ByteArray(0)
        val lengthHeader = header(session, "content-length")
        if (lengthHeader != null) {
            val length = try {
                lengthHeader.trim().toInt()
            } catch (e: NumberFormatException) {
                -1
            }
            if (length >= 0) {
                val data = ByteArray(length)
                var offset = 0
                while (offset < length) {
                    val read = input.read(data, offset, length - offset)
                    if (read < 0) {
                        break
                    }
                    offset += read
                }
                if (offset == length) {
                    return data
                }
                return data.copyOf(offset)
            }
        }
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        var read = input.read(chunk)
        while (read >= 0) {
            if (read > 0) {
                out.write(chunk, 0, read)
            }
            read = input.read(chunk)
        }
        return out.toByteArray()
    }

    private fun queryParam(session: IHTTPSession, name: String): String? {
        val params = session.parameters ?: return null
        val values = params[name]
        return if (!values.isNullOrEmpty()) values[0] else null
    }

    private fun header(session: IHTTPSession, name: String): String? {
        val headers = session.headers ?: return null
        val direct = headers[name]
        if (direct != null) {
            return direct
        }
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) {
                return value
            }
        }
        return null
    }

    private fun json(status: Response.Status, body: JSONObject?): Response {
        val text = body?.toString() ?: "{}"
        return newFixedLengthResponse(status, MIME_JSON, text)
    }

    private fun error(status: Response.Status, stage: String, message: String): Response {
        val body = JSONObject()
        try {
            body.put("ok", false)
            val error = JSONObject()
            error.put("stage", stage)
            error.put("message", message)
            body.put("error", error)
        } catch (ignored: JSONException) {
            // 無視します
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
        // HTTPSの公開ページからlocalhostへfetchする際のPrivate Network Access対策
        response.addHeader("Access-Control-Allow-Private-Network", "true")
        return response
    }

    private fun statusForStage(stage: String): Response.Status {
        if ("permission" == stage) {
            return Response.Status.FORBIDDEN
        }
        if ("disconnected" == stage) {
            return Response.Status.CONFLICT
        }
        if ("validation" == stage) {
            return Response.Status.BAD_REQUEST
        }
        // connect / send / receive / scan / discover / pair は処理失敗として500で返します
        return Response.Status.INTERNAL_ERROR
    }
}
