package com.pdabluetoothapp.bridge;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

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
public class BridgeHttpServer extends NanoHTTPD {

    public static final String MIME_JSON = "application/json";

    private final Context context;
    private final JobManager jobManager;
    private final Runnable onActivity;
    private final Runnable onShutdownRequest;
    private final int port;

    public BridgeHttpServer(
            Context context,
            int port,
            JobManager jobManager,
            Runnable onActivity,
            Runnable onShutdownRequest) throws IOException {
        super("127.0.0.1", port);
        this.context = context.getApplicationContext();
        this.port = port;
        this.jobManager = jobManager;
        this.onActivity = onActivity;
        this.onShutdownRequest = onShutdownRequest;
    }

    public int getPort() {
        return port;
    }

    @Override
    public Response serve(IHTTPSession session) {
        try {
            if (onActivity != null) {
                onActivity.run();
            }
            String uri = session.getUri();
            Method method = session.getMethod();
            if (uri == null) {
                uri = "/";
            }
            BridgeLog.add(method + " " + uri);

            if (method == Method.OPTIONS) {
                return withCors(newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_JSON, ""));
            }

            if ("/health".equals(uri) && method == Method.GET) {
                return withCors(json(Response.Status.OK, healthJson()));
            }
            if (("/devices".equals(uri) || "/devices/paired".equals(uri))
                    && method == Method.GET) {
                JSONObject body = new JSONObject();
                JSONArray devices = jobManager.getCore().getBondedDevicesJson();
                body.put("devices", devices);
                body.put("count", devices.length());
                return withCors(json(Response.Status.OK, body));
            }
            if ("/devices/connected".equals(uri) && method == Method.GET) {
                JSONArray sessions = jobManager.listConnectedSessionsJson();
                JSONObject body = new JSONObject();
                body.put("sessions", sessions);
                body.put("count", sessions.length());
                return withCors(json(Response.Status.OK, body));
            }
            if ("/devices/connect".equals(uri) && method == Method.POST) {
                JSONObject input = readJsonBody(session);
                JSONObject entry =
                        jobManager.getCore().validateDescriptor(
                                input.optString("address", null),
                                input.optString("transport", null),
                                input.optString("serviceUuid", null),
                                input.optString("writeUuid", null),
                                input.optString("notifyUuid", null));
                String jobId = jobManager.submitConnect(entry);
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
            }
            if ("/devices/disconnect".equals(uri) && method == Method.POST) {
                JSONObject input = readJsonBody(session);
                String address = input.optString("address", null);
                if (address == null || address.trim().isEmpty()) {
                    return withCors(error(
                            Response.Status.BAD_REQUEST, "validation", "address is required"));
                }
                String jobId = jobManager.submitDisconnect(address);
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
            }
            if ("/devices/scan".equals(uri) && method == Method.POST) {
                JSONObject input = readJsonBody(session);
                long timeoutMs = clamp(input.optLong("timeoutMs", 8000), 1000, 30000);
                String jobId = jobManager.submitScan(timeoutMs);
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
            }
            if ("/devices/inspect".equals(uri) && method == Method.POST) {
                JSONObject input = readJsonBody(session);
                String address = input.optString("address", null);
                if (address == null || address.trim().isEmpty()) {
                    return withCors(error(
                            Response.Status.BAD_REQUEST, "validation", "address is required"));
                }
                String jobId = jobManager.submitInspect(address);
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
            }
            if ("/devices/pair".equals(uri) && method == Method.POST) {
                JSONObject input = readJsonBody(session);
                String address = input.optString("address", null);
                if (address == null || address.trim().isEmpty()) {
                    return withCors(error(
                            Response.Status.BAD_REQUEST, "validation", "address is required"));
                }
                String jobId = jobManager.submitPair(address);
                return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
            }
            if ("/print".equals(uri) && method == Method.POST) {
                return handlePrint(session);
            }
            if ("/scale/read".equals(uri) && method == Method.POST) {
                return handleRead(session);
            }
            if (uri.startsWith("/jobs/") && method == Method.GET) {
                String jobId = uri.substring("/jobs/".length()).replace("/", "");
                JSONObject job = jobManager.getJobJson(jobId);
                if (job == null) {
                    return withCors(error(
                            Response.Status.NOT_FOUND, "validation", "job not found: " + jobId));
                }
                return withCors(json(Response.Status.OK, job));
            }
            if ("/shutdown".equals(uri) && method == Method.POST) {
                JSONObject body = new JSONObject();
                body.put("ok", true);
                if (onShutdownRequest != null) {
                    new Thread(
                                    () -> {
                                        try {
                                            Thread.sleep(150);
                                        } catch (InterruptedException ignored) {
                                            Thread.currentThread().interrupt();
                                        }
                                        onShutdownRequest.run();
                                    })
                            .start();
                }
                return withCors(json(Response.Status.OK, body));
            }
            if ("/".equals(uri) && method == Method.GET) {
                JSONObject body = new JSONObject();
                body.put("service", "pdabridge");
                body.put("port", port);
                body.put("endpoints", new JSONArray(new String[]{
                    "GET /health", "GET /devices", "GET /devices/connected",
                    "POST /devices/scan",
                    "POST /devices/inspect", "POST /devices/pair",
                    "POST /devices/connect", "POST /devices/disconnect",
                    "POST /print", "POST /scale/read", "GET /jobs/{id}", "POST /shutdown"
                }));
                return withCors(json(Response.Status.OK, body));
            }

            return withCors(error(
                    Response.Status.NOT_FOUND,
                    "validation",
                    "unknown endpoint: " + method + " " + uri));
        } catch (BtException e) {
            return withCors(error(statusForStage(e.getStage()), e.getStage(), e.getMessage()));
        } catch (JSONException e) {
            return withCors(error(
                    Response.Status.BAD_REQUEST, "validation", "invalid JSON: " + e.getMessage()));
        } catch (Exception e) {
            BridgeLog.add("http error: " + e);
            return withCors(error(
                    Response.Status.INTERNAL_ERROR,
                    "internal",
                    e.getMessage() != null ? e.getMessage() : String.valueOf(e)));
        }
    }

    private Response handlePrint(IHTTPSession session) throws Exception {
        String contentType = header(session, "content-type");
        byte[] payload;
        String address = null;
        String transport = null;
        String serviceUuid = null;
        String writeUuid = null;
        String notifyUuid = null;

        if (contentType != null && contentType.contains("application/octet-stream")) {
            payload = readBody(session);
            address = queryParam(session, "address");
            transport = queryParam(session, "transport");
            serviceUuid = queryParam(session, "serviceUuid");
            writeUuid = queryParam(session, "writeUuid");
            notifyUuid = queryParam(session, "notifyUuid");
        } else {
            JSONObject input = readJsonBody(session);
            String encoded = input.optString("dataBase64", null);
            if (encoded == null || encoded.isEmpty()) {
                encoded = input.optString("data", null);
            }
            if (encoded == null || encoded.isEmpty()) {
                return withCors(error(
                        Response.Status.BAD_REQUEST,
                        "validation",
                        "dataBase64 is required for JSON print requests"));
            }
            try {
                payload = Base64.decode(encoded, Base64.DEFAULT);
            } catch (IllegalArgumentException e) {
                return withCors(error(
                        Response.Status.BAD_REQUEST,
                        "validation",
                        "dataBase64 is not valid Base64: " + e.getMessage()));
            }
            address = input.optString("address", null);
            transport = input.optString("transport", null);
            serviceUuid = input.optString("serviceUuid", null);
            writeUuid = input.optString("writeUuid", null);
            notifyUuid = input.optString("notifyUuid", null);
        }

        if (payload == null || payload.length == 0) {
            return withCors(error(
                    Response.Status.BAD_REQUEST, "validation", "print payload is empty"));
        }

        JSONObject entry =
                jobManager.getCore().validateDescriptor(
                        address, transport, serviceUuid, writeUuid, notifyUuid);
        String jobId = jobManager.submitPrint(entry, payload);
        return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
    }

    private Response handleRead(IHTTPSession session) throws Exception {
        String contentType = header(session, "content-type");
        byte[] query = null;
        String address = null;
        String transport = null;
        String serviceUuid = null;
        String writeUuid = null;
        String notifyUuid = null;
        long timeoutMs = 10000;
        long idleMs = 800;

        if (contentType != null && contentType.contains("application/octet-stream")) {
            byte[] body = readBody(session);
            query = (body != null && body.length > 0) ? body : null;
            address = queryParam(session, "address");
            transport = queryParam(session, "transport");
            serviceUuid = queryParam(session, "serviceUuid");
            writeUuid = queryParam(session, "writeUuid");
            notifyUuid = queryParam(session, "notifyUuid");
            timeoutMs = parseLong(queryParam(session, "timeoutMs"), timeoutMs);
            idleMs = parseLong(queryParam(session, "idleMs"), idleMs);
        } else {
            JSONObject input = readJsonBody(session);
            String encoded = input.optString("queryBase64", null);
            if (encoded != null && !encoded.isEmpty()) {
                try {
                    query = Base64.decode(encoded, Base64.DEFAULT);
                } catch (IllegalArgumentException e) {
                    return withCors(error(
                            Response.Status.BAD_REQUEST,
                            "validation",
                            "queryBase64 is not valid Base64: " + e.getMessage()));
                }
            }
            address = input.optString("address", null);
            transport = input.optString("transport", null);
            serviceUuid = input.optString("serviceUuid", null);
            writeUuid = input.optString("writeUuid", null);
            notifyUuid = input.optString("notifyUuid", null);
            timeoutMs = input.optLong("timeoutMs", timeoutMs);
            idleMs = input.optLong("idleMs", idleMs);
        }

        timeoutMs = clamp(timeoutMs, 500, 60000);
        idleMs = clamp(idleMs, 50, 10000);

        JSONObject entry =
                jobManager.getCore().validateDescriptor(
                        address, transport, serviceUuid, writeUuid, notifyUuid);
        String jobId = jobManager.submitRead(entry, query, timeoutMs, idleMs);
        return withCors(json(Response.Status.ACCEPTED, jobManager.getJobJson(jobId)));
    }

    private JSONObject healthJson() throws JSONException {
        BluetoothCore core = jobManager.getCore();
        JSONObject body = new JSONObject();
        body.put("ok", true);
        body.put("serviceRunning", true);
        body.put("port", port);
        body.put("bluetoothPresent", core.isAdapterPresent());
        body.put("bluetoothEnabled", core.isBluetoothEnabled());
        body.put("busy", jobManager.isBusy());
        body.put("activeSessions", jobManager.getActiveSessionCount());

        JSONObject permissions = new JSONObject();
        permissions.put("scan", BluetoothPermissions.hasScan(context));
        permissions.put("connect", BluetoothPermissions.hasConnect(context));
        permissions.put("notifications", BluetoothPermissions.hasNotifications(context));
        body.put("permissions", permissions);

        JSONArray missing = new JSONArray();
        for (String permission : BluetoothPermissions.missingEssential(context)) {
            missing.put(permission);
        }
        body.put("missingPermissions", missing);
        body.put("time", System.currentTimeMillis());
        return body;
    }

    // ------------------------------------------------------------------ helpers

    private JSONObject readJsonBody(IHTTPSession session) throws IOException, JSONException {
        byte[] body = readBody(session);
        if (body == null || body.length == 0) {
            return new JSONObject();
        }
        String text = new String(body, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return new JSONObject();
        }
        return new JSONObject(text);
    }

    private byte[] readBody(IHTTPSession session) throws IOException {
        InputStream input = session.getInputStream();
        if (input == null) {
            return new byte[0];
        }
        String lengthHeader = header(session, "content-length");
        if (lengthHeader != null) {
            int length;
            try {
                length = Integer.parseInt(lengthHeader.trim());
            } catch (NumberFormatException e) {
                length = -1;
            }
            if (length >= 0) {
                byte[] data = new byte[length];
                int offset = 0;
                while (offset < length) {
                    int read = input.read(data, offset, length - offset);
                    if (read < 0) {
                        break;
                    }
                    offset += read;
                }
                if (offset == length) {
                    return data;
                }
                byte[] trimmed = new byte[offset];
                System.arraycopy(data, 0, trimmed, 0, offset);
                return trimmed;
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int read;
        while ((read = input.read(chunk)) >= 0) {
            if (read > 0) {
                out.write(chunk, 0, read);
            }
        }
        return out.toByteArray();
    }

    private String queryParam(IHTTPSession session, String name) {
        Map<String, List<String>> params = session.getParameters();
        if (params == null) {
            return null;
        }
        List<String> values = params.get(name);
        return (values != null && !values.isEmpty()) ? values.get(0) : null;
    }

    private String header(IHTTPSession session, String name) {
        Map<String, String> headers = session.getHeaders();
        if (headers == null) {
            return null;
        }
        String direct = headers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private Response json(Response.Status status, JSONObject body) {
        String text = body != null ? body.toString() : "{}";
        return newFixedLengthResponse(status, MIME_JSON, text);
    }

    private Response error(Response.Status status, String stage, String message) {
        JSONObject body = new JSONObject();
        try {
            body.put("ok", false);
            JSONObject error = new JSONObject();
            error.put("stage", stage);
            error.put("message", message);
            body.put("error", error);
        } catch (JSONException ignored) {
            // 無視します
        }
        return json(status, body);
    }

    private Response withCors(Response response) {
        response.addHeader("Access-Control-Allow-Origin", "*");
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        response.addHeader(
                "Access-Control-Allow-Headers", "Content-Type, Authorization, X-Requested-With");
        response.addHeader("Access-Control-Max-Age", "86400");
        // HTTPSの公開ページからlocalhostへfetchする際のPrivate Network Access対策
        response.addHeader("Access-Control-Allow-Private-Network", "true");
        return response;
    }

    private Response.Status statusForStage(String stage) {
        if ("permission".equals(stage)) {
            return Response.Status.FORBIDDEN;
        }
        if ("disconnected".equals(stage)) {
            return Response.Status.CONFLICT;
        }
        if ("validation".equals(stage)) {
            return Response.Status.BAD_REQUEST;
        }
        // connect / send / receive / scan / discover / pair は処理失敗として500で返します
        return Response.Status.INTERNAL_ERROR;
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long parseLong(String text, long fallback) {
        if (text == null) {
            return fallback;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
