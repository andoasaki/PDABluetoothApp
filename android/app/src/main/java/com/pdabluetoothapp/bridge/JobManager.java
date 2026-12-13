package com.pdabluetoothapp.bridge;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 長時間操作（スキャン・印刷・読み取り・ペアリング）を単一スレッドで直列実行します。
 * Bluetoothは同時に1操作だけ扱う前提とし、競合を避けます。
 *
 * HTTP API側はジョブを投入して jobId を返し、ブラウザは GET /jobs/{id} で結果を待ちます。
 */
public class JobManager {

    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_ERROR = "error";

    private final Context context;
    private final BluetoothCore core;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ConcurrentHashMap<String, Job> jobs = new ConcurrentHashMap<>();
    private final AtomicBoolean busy = new AtomicBoolean(false);

    private static final class Job {
        final String id;
        final String type;
        final long createdAt = System.currentTimeMillis();
        volatile String status = STATUS_RUNNING;
        volatile JSONObject result;
        volatile String errorStage;
        volatile String errorMessage;
        volatile long finishedAt = 0;

        Job(String id, String type) {
            this.id = id;
            this.type = type;
        }

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("jobId", id);
                json.put("type", type);
                json.put("status", status);
                json.put("createdAt", createdAt);
                if (finishedAt > 0) {
                    json.put("finishedAt", finishedAt);
                    json.put("durationMs", finishedAt - createdAt);
                }
                if (result != null) {
                    json.put("result", result);
                }
                if (STATUS_ERROR.equals(status)) {
                    JSONObject error = new JSONObject();
                    error.put("stage", errorStage);
                    error.put("message", errorMessage);
                    json.put("error", error);
                }
            } catch (JSONException ignored) {
                // 無視します
            }
            return json;
        }
    }

    public JobManager(Context context) {
        this.context = context.getApplicationContext();
        this.core = new BluetoothCore(this.context);
    }

    public boolean isBusy() {
        return busy.get();
    }

    public BluetoothCore getCore() {
        return core;
    }

    public JSONObject getJobJson(String jobId) {
        Job job = jobs.get(jobId);
        return job != null ? job.toJson() : null;
    }

    // ------------------------------------------------------------------ scan

    public String submitScan(long timeoutMs) {
        Job job = newJob("scan");
        executor.execute(
                () -> {
                    busy.set(true);
                    try {
                        JSONArray devices = core.scanDevices(timeoutMs);
                        JSONObject result = new JSONObject();
                        result.put("devices", devices);
                        result.put("count", devices.length());
                        finish(job, result);
                    } catch (BtException e) {
                        fail(job, e);
                    } catch (Exception e) {
                        fail(job, new BtException("scan", String.valueOf(e.getMessage()), e));
                    } finally {
                        busy.set(false);
                    }
                });
        return job.id;
    }

    // ------------------------------------------------------------------ print

    public String submitPrint(JSONObject entry, byte[] payload) {
        Job job = newJob("print");
        executor.execute(
                () -> {
                    busy.set(true);
                    Transport transport = null;
                    try {
                        transport = core.createTransport(entry);
                        transport.connect();
                        transport.write(payload);
                        JSONObject result = new JSONObject();
                        result.put("address", entry.optString("address"));
                        result.put("transport", transport.getName());
                        result.put("bytesSent", payload.length);
                        finish(job, result);
                    } catch (BtException e) {
                        fail(job, e);
                    } catch (Exception e) {
                        fail(job, new BtException("connect", String.valueOf(e.getMessage()), e));
                    } finally {
                        if (transport != null) {
                            transport.close();
                        }
                        busy.set(false);
                    }
                });
        return job.id;
    }

    // ------------------------------------------------------------------ read

    public String submitRead(
            JSONObject entry, byte[] query, long timeoutMs, long idleMs) {
        Job job = newJob("read");
        executor.execute(
                () -> {
                    busy.set(true);
                    Transport transport = null;
                    try {
                        transport = core.createTransport(entry);
                        transport.connect();
                        if (query != null && query.length > 0) {
                            transport.write(query);
                        }
                        byte[] data = transport.readUntilIdle(timeoutMs, idleMs);
                        JSONObject result = new JSONObject();
                        result.put("address", entry.optString("address"));
                        result.put("transport", transport.getName());
                        result.put("bytes", data.length);
                        result.put("dataBase64", Base64.encodeToString(data, Base64.NO_WRAP));
                        result.put("text", new String(data, StandardCharsets.UTF_8));
                        finish(job, result);
                    } catch (BtException e) {
                        fail(job, e);
                    } catch (Exception e) {
                        fail(job, new BtException("receive", String.valueOf(e.getMessage()), e));
                    } finally {
                        if (transport != null) {
                            transport.close();
                        }
                        busy.set(false);
                    }
                });
        return job.id;
    }

    // ------------------------------------------------------------------ inspect

    public String submitInspect(String address) {
        Job job = newJob("inspect");
        executor.execute(
                () -> {
                    busy.set(true);
                    try {
                        JSONObject profile = core.inspectBleProfile(address);
                        finish(job, profile);
                    } catch (BtException e) {
                        fail(job, e);
                    } catch (Exception e) {
                        fail(job, new BtException("discover", String.valueOf(e.getMessage()), e));
                    } finally {
                        busy.set(false);
                    }
                });
        return job.id;
    }

    // ------------------------------------------------------------------ pair

    public String submitPair(String address) {
        Job job = newJob("pair");
        executor.execute(
                () -> {
                    busy.set(true);
                    try {
                        boolean bonded = core.pairDevice(address);
                        JSONObject result = new JSONObject();
                        result.put("address", BluetoothCore.normalizeAddress(address));
                        result.put("bonded", bonded);
                        if (bonded) {
                            finish(job, result);
                        } else {
                            fail(job, new BtException("pair", "Pairing was not bonded: " + address));
                        }
                    } catch (BtException e) {
                        fail(job, e);
                    } catch (Exception e) {
                        fail(job, new BtException("pair", String.valueOf(e.getMessage()), e));
                    } finally {
                        busy.set(false);
                    }
                });
        return job.id;
    }

    // ------------------------------------------------------------------ utils

    private Job newJob(String type) {
        Job job = new Job(UUID.randomUUID().toString(), type);
        jobs.put(job.id, job);
        BridgeLog.add("job queued: " + type + " id=" + job.id);
        return job;
    }

    private void finish(Job job, JSONObject result) {
        job.result = result;
        job.status = STATUS_DONE;
        job.finishedAt = System.currentTimeMillis();
        BridgeLog.add("job done: " + job.type + " id=" + job.id);
    }

    private void fail(Job job, BtException e) {
        job.status = STATUS_ERROR;
        job.errorStage = e.getStage();
        job.errorMessage = e.getMessage();
        job.finishedAt = System.currentTimeMillis();
        BridgeLog.add(
                "job error: " + job.type + " stage=" + e.getStage() + " msg=" + e.getMessage());
    }

    public void shutdown() {
        executor.shutdownNow();
        jobs.clear();
    }
}
