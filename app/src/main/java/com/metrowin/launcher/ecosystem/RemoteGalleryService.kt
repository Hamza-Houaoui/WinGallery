package com.metrowin.launcher.ecosystem

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.metrowin.launcher.R
import com.metrowin.launcher.photos.PhotosActivity

/**
 * Keeps [RemoteGalleryServer] (port 17190) alive in the background across peer requests.
 */
class RemoteGalleryService : Service() {
    private var explicitStop = false
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private var chargingWakeLock: android.os.PowerManager.WakeLock? = null
    private var powerReceiver: android.content.BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        if (runCatching { startAsForeground() }.onFailure { stopSelf() }.isFailure) return
        RemoteGalleryServer.start(this)
        acquireHybridLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            explicitStop = true
            RemoteGalleryServer.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        RemoteGalleryServer.start(this)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 limits dataSync FGS to 6h; drop FGS cleanly while keeping port 17190 alive in-process.
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        releaseHybridLocks()
        if (explicitStop) RemoteGalleryServer.stop()
        super.onDestroy()
    }

    private fun acquireHybridLocks() {
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = runCatching {
            wm?.createWifiLock(mode, "WinGallery:RemoteWifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val bm = applicationContext.getSystemService(android.os.BatteryManager::class.java)
        updateChargingWakeLock(bm?.isCharging == true)

        val pr = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED -> updateChargingWakeLock(true)
                    Intent.ACTION_POWER_DISCONNECTED -> updateChargingWakeLock(false)
                }
            }
        }
        powerReceiver = pr
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(pr, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(pr, filter)
            }
        }
    }

    private fun updateChargingWakeLock(charging: Boolean) {
        if (charging) {
            if (chargingWakeLock == null) {
                val pm = applicationContext.getSystemService(android.os.PowerManager::class.java)
                chargingWakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "WinGallery:ChargingKeepAlive")?.apply {
                    setReferenceCounted(false)
                }
            }
            runCatching { if (chargingWakeLock?.isHeld == false) chargingWakeLock?.acquire() }
        } else {
            runCatching { if (chargingWakeLock?.isHeld == true) chargingWakeLock?.release() }
        }
    }

    private fun releaseHybridLocks() {
        powerReceiver?.let { runCatching { unregisterReceiver(it) } }
        powerReceiver = null
        runCatching { if (chargingWakeLock?.isHeld == true) chargingWakeLock?.release() }
        chargingWakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun startAsForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, PhotosActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RemoteGalleryService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_sync)
            .setContentTitle("Win Gallery")
            .setContentText("Remote server :${RemoteGalleryServer.PORT}")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Remote Gallery Server", NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                    },
                )
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "win_gallery_remote"
        private const val NOTIF_ID = 17190
        private const val ACTION_STOP = "com.wingallery.app.STOP_REMOTE_SERVER"

        fun start(context: Context) {
            val app = context.applicationContext
            val ok = runCatching {
                app.startForegroundService(Intent(app, RemoteGalleryService::class.java))
            }.isSuccess
            if (!ok) {
                RemoteGalleryServer.start(app)
            }
        }

        @Volatile
        private var demandWakeLock: android.os.PowerManager.WakeLock? = null

        fun boostWake(context: Context, durationMs: Long = 5 * 60_000L) {
            val pm = context.applicationContext.getSystemService(android.os.PowerManager::class.java) ?: return
            val wl = demandWakeLock ?: pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "WinGallery:DemandWake").apply {
                setReferenceCounted(false)
                demandWakeLock = this
            }
            runCatching { wl.acquire(durationMs) }
        }
    }
}

/** Receives Wake-on-Demand broadcasts from WinLauncher so sleeping devices serve Remote Gallery immediately. */
class EcosystemWakeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.metrowin.ecosystem.WAKE") return
        val target = intent.getStringExtra("target").orEmpty()
        if (target.isNotEmpty() && target != "all" && target != "gallery") return
        RemoteGalleryService.boostWake(context, 5 * 60_000L)
        RemoteGalleryServer.start(context.applicationContext)
        RemoteGalleryService.start(context.applicationContext)
    }
}
