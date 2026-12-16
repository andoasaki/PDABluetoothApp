package com.pdabluetoothapp.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.IOException

/**
 * localhost HTTPサーバーとBluetooth操作を保持するForeground Service。
 *
 * ブラウザがメイン画面の間も（=このアプリがバックグラウンドでも）動作し続けるよう、
 * 処理はすべてネイティブ側に保持します。起動直後からアイドル時間が経過したら
 * 自動で停止します（通知が常時残らないようにするための既定5分）。
 */
class BridgeService : Service() {

    companion object {
        const val DEFAULT_PORT = 8765
        private const val DEFAULT_IDLE_STOP_MS = 5 * 60 * 1000L
        private const val CHANNEL_ID = "pdabridge"
        private const val NOTIFICATION_ID = 8765

        @Volatile
        private var instance: BridgeService? = null

        @Volatile
        private var running = false

        fun isRunning(): Boolean = running

        fun getInstance(): BridgeService? = instance

        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BridgeService::class.java))
        }
    }

    private var server: BridgeHttpServer? = null
    private var jobManager: JobManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private val idleStopRunnable = Runnable {
        val manager = jobManager
        if (manager != null && manager.isBusy()) {
            scheduleIdleStop(30_000)
            return@Runnable
        }
        BridgeLog.add("idle timeout, stopping bridge service")
        stopSelf()
    }

    val port: Int
        get() = server?.port ?: DEFAULT_PORT

    fun getJobManager(): JobManager? = jobManager

    override fun onCreate() {
        super.onCreate()
        instance = this
        running = true
        BridgeLog.add("bridge service created")

        createNotificationChannel()
        val notification = buildNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val port = DEFAULT_PORT
        val manager = JobManager(this)
        jobManager = manager
        try {
            val httpServer = BridgeHttpServer(
                this,
                port,
                manager,
                Runnable { resetIdleTimer() },
                Runnable { stopSelf() },
            )
            server = httpServer
            httpServer.start()
            BridgeLog.add("http server listening on 127.0.0.1:$port")
        } catch (e: IOException) {
            BridgeLog.add("http server failed to start: ${e.message}")
            stopSelf()
            return
        }
        resetIdleTimer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        resetIdleTimer()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(idleStopRunnable)
        val currentServer = server
        if (currentServer != null) {
            try {
                currentServer.stop()
            } catch (ignored: RuntimeException) {
                // 無視します
            }
            server = null
        }
        val manager = jobManager
        if (manager != null) {
            manager.shutdown()
            jobManager = null
        }
        running = false
        instance = null
        BridgeLog.add("bridge service destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun resetIdleTimer() {
        handler.removeCallbacks(idleStopRunnable)
        handler.postDelayed(idleStopRunnable, DEFAULT_IDLE_STOP_MS)
    }

    private fun scheduleIdleStop(delayMs: Long) {
        handler.removeCallbacks(idleStopRunnable)
        handler.postDelayed(idleStopRunnable, delayMs)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PDA Bluetoothブリッジ",
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.description = "ブラウザからのlocalhost Bluetoothブリッジ"
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val port = DEFAULT_PORT
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("PDA Bluetoothブリッジ起動中")
            .setContentText("http://127.0.0.1:$port")
            .setOngoing(true)
            .build()
    }
}
