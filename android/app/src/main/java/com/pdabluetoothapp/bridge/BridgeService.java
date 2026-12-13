package com.pdabluetoothapp.bridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.IOException;

/**
 * localhost HTTPサーバーとBluetooth操作を保持するForeground Service。
 *
 * ブラウザがメイン画面の間も（=このアプリがバックグラウンドでも）動作し続けるよう、
 * 処理はすべてネイティブ側に保持します。起動直後からアイドル時間が経過したら
 * 自動で停止します（通知が常時残らないようにするための既定5分）。
 */
public class BridgeService extends Service {

    public static final int DEFAULT_PORT = 8765;
    private static final long DEFAULT_IDLE_STOP_MS = 5 * 60 * 1000L;
    private static final String CHANNEL_ID = "pdabridge";
    private static final int NOTIFICATION_ID = 8765;

    private static volatile BridgeService instance;
    private static volatile boolean running = false;

    private BridgeHttpServer server;
    private JobManager jobManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable idleStopRunnable =
            () -> {
                if (jobManager != null && jobManager.isBusy()) {
                    scheduleIdleStop(30_000);
                    return;
                }
                BridgeLog.add("idle timeout, stopping bridge service");
                stopSelf();
            };

    public static boolean isRunning() {
        return running;
    }

    public static BridgeService getInstance() {
        return instance;
    }

    public static int getConfiguredPort(Context context) {
        SharedPreferences prefs =
                context.getSharedPreferences("bridge_settings", Context.MODE_PRIVATE);
        return prefs.getInt("port", DEFAULT_PORT);
    }

    public static long getIdleStopMs(Context context) {
        SharedPreferences prefs =
                context.getSharedPreferences("bridge_settings", Context.MODE_PRIVATE);
        return prefs.getLong("idleStopMs", DEFAULT_IDLE_STOP_MS);
    }

    public int getPort() {
        return server != null ? server.getPort() : getConfiguredPort(this);
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, BridgeService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, BridgeService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        running = true;
        BridgeLog.add("bridge service created");

        createNotificationChannel();
        Notification notification = buildNotification();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        int port = getConfiguredPort(this);
        jobManager = new JobManager(this);
        try {
            server =
                    new BridgeHttpServer(
                            this,
                            port,
                            jobManager,
                            this::resetIdleTimer,
                            this::stopSelf);
            server.start();
            BridgeLog.add("http server listening on 127.0.0.1:" + port);
        } catch (IOException e) {
            BridgeLog.add("http server failed to start: " + e.getMessage());
            stopSelf();
            return;
        }
        resetIdleTimer();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        resetIdleTimer();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(idleStopRunnable);
        if (server != null) {
            try {
                server.stop();
            } catch (RuntimeException ignored) {
                // 無視します
            }
            server = null;
        }
        if (jobManager != null) {
            jobManager.shutdown();
            jobManager = null;
        }
        running = false;
        instance = null;
        BridgeLog.add("bridge service destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void resetIdleTimer() {
        handler.removeCallbacks(idleStopRunnable);
        long idleStopMs = getIdleStopMs(this);
        if (idleStopMs > 0) {
            handler.postDelayed(idleStopRunnable, idleStopMs);
        }
    }

    private void scheduleIdleStop(long delayMs) {
        handler.removeCallbacks(idleStopRunnable);
        handler.postDelayed(idleStopRunnable, delayMs);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel channel =
                new NotificationChannel(
                        CHANNEL_ID, "PDA Bluetoothブリッジ", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("ブラウザからのlocalhost Bluetoothブリッジ");
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        int port = getConfiguredPort(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return new Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(getApplicationInfo().icon)
                    .setContentTitle("PDA Bluetoothブリッジ起動中")
                    .setContentText("http://127.0.0.1:" + port)
                    .setOngoing(true)
                    .build();
        }
        return new Notification.Builder(this)
                .setSmallIcon(getApplicationInfo().icon)
                .setContentTitle("PDA Bluetoothブリッジ起動中")
                .setContentText("http://127.0.0.1:" + port)
                .setOngoing(true)
                .build();
    }
}
