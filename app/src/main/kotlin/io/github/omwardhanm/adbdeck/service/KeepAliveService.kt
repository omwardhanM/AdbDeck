package io.github.omwardhanm.adbdeck.service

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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.omwardhanm.adbdeck.MainActivity
import io.github.omwardhanm.adbdeck.R
import java.lang.ref.WeakReference

/**
 * Lightweight foreground keep-alive service (`connectedDevice`) that keeps
 * the app process and open TV/STB sockets alive while backgrounded.
 *
 * Uses zero runtime permission prompts: `FOREGROUND_SERVICE` and
 * `FOREGROUND_SERVICE_CONNECTED_DEVICE` are install-time normal permissions,
 * and `CHANGE_WIFI_MULTICAST_STATE` (from `:deck-android`) satisfies the
 * Android 14–16 runtime prerequisite automatically.
 */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnectCallback?.get()?.invoke()
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_SYNC -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "AdbDeck" }
                val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty().ifBlank { "Connected" }
                val minimal = intent.getBooleanExtra(EXTRA_MINIMAL, true)
                ensureChannels()
                val notification = buildNotification(title, subtitle, minimal)
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                } else {
                    0
                }
                isRunning = true
                try {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
                } catch (_: IllegalStateException) {
                    stopSelfCleanly()
                } catch (_: SecurityException) {
                    stopSelfCleanly()
                }
                return START_NOT_STICKY
            }
            else -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelfCleanly()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    private fun stopSelfCleanly() {
        isRunning = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_VISIBLE) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_VISIBLE,
                    "Active connection",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows the connected TV or STB with a quick Disconnect button."
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_MINIMAL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_MINIMAL,
                    "Background connection (minimal)",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    description = "Lowest-visibility notification used to keep connections alive."
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
            )
        }
    }

    private fun buildNotification(
        title: String,
        subtitle: String,
        minimal: Boolean
    ): Notification {
        val channelId = if (minimal) CHANNEL_MINIMAL else CHANNEL_VISIBLE
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            REQ_OPEN,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val disconnectIntent = Intent(this, KeepAliveService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            REQ_DISCONNECT,
            disconnectIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_adbdeck)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(if (minimal) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (!minimal) {
                    addAction(0, "Disconnect", disconnectPending)
                }
            }
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1002
        private const val CHANNEL_VISIBLE = "adbdeck_keep_alive_visible"
        private const val CHANNEL_MINIMAL = "adbdeck_keep_alive_minimal"
        private const val ACTION_SYNC = "io.github.omwardhanm.adbdeck.action.KEEP_ALIVE_SYNC"
        private const val ACTION_STOP = "io.github.omwardhanm.adbdeck.action.KEEP_ALIVE_STOP"
        private const val ACTION_DISCONNECT = "io.github.omwardhanm.adbdeck.action.KEEP_ALIVE_DISCONNECT"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_MINIMAL = "minimal"
        private const val REQ_OPEN = 10
        private const val REQ_DISCONNECT = 11

        @Volatile
        private var isRunning: Boolean = false

        @Volatile
        private var appInForeground: Boolean = false

        @Volatile
        private var disconnectCallback: WeakReference<() -> Unit>? = null

        fun setAppInForeground(inForeground: Boolean) {
            appInForeground = inForeground
        }

        fun setDisconnectCallback(callback: (() -> Unit)?) {
            disconnectCallback = callback?.let { WeakReference(it) }
        }

        fun sync(
            context: Context,
            title: String,
            subtitle: String,
            minimal: Boolean
        ) {
            // Avoid API 31+ ForegroundServiceStartNotAllowedException when not already running.
            if (!isRunning && !appInForeground) return
            val intent = Intent(context.applicationContext, KeepAliveService::class.java).apply {
                action = ACTION_SYNC
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_MINIMAL, minimal)
            }
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (_: IllegalStateException) {
                // System blocked FGS start from background.
            } catch (_: SecurityException) {
                // Defensive guard against vendor ROM restrictions.
            }
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val appCtx = context.applicationContext
            try {
                appCtx.stopService(Intent(appCtx, KeepAliveService::class.java))
            } catch (_: Throwable) {
                // Already stopped.
            }
            isRunning = false
        }
    }
}
