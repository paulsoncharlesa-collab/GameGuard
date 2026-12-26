package org.gameguard.android

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.gameguard.android.vpn.GameGuardVpnService

/**
 * Keeps a low-activity foreground monitor alive while the display is on.
 * The DNS VPN itself is only started when a non-GameGuard, non-launcher app
 * is the most recently resumed application.
 */
class ForegroundAppMonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastEventTime = 0L
    private var foregroundPackage: String? = null
    private var vpnRequested = false
    private var lastVpnAttemptAt = 0L
    private var receiverRegistered = false
    private var lastPublishedState: String? = null
    private var lastNotificationMessage: String? = null

    private val poll = object : Runnable {
        override fun run() {
            if (!isEnabled()) {
                stopSelf()
                return
            }
            if (!isInteractive()) {
                pauseForScreenOff()
                return
            }
            updateForegroundApp()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> pauseForScreenOff()
                Intent.ACTION_SCREEN_ON -> {
                    lastEventTime = System.currentTimeMillis() - EVENT_LOOKBACK_MS
                    foregroundPackage = homePackage()
                    handler.removeCallbacks(poll)
                    handler.post(poll)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
                .putBoolean(KEY_AUTO_ENABLED, false)
                .apply()
            handler.removeCallbacks(poll)
            stopVpn()
            setState("stopped", "Automatic protection is turned off")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_ENABLED, true)
            .apply()
        startForeground(NOTIFICATION_ID, notification("Automatic protection is on"))
        if (isInteractive()) {
            lastEventTime = System.currentTimeMillis() - EVENT_LOOKBACK_MS
            foregroundPackage = homePackage()
            handler.removeCallbacks(poll)
            handler.post(poll)
        } else {
            pauseForScreenOff()
        }
        return START_STICKY
    }

    private fun updateForegroundApp() {
        if (!hasUsageAccess()) {
            stopVpn()
            setState("needs_usage_access", "Grant Usage Access to GameGuard to detect which app is open")
            return
        }

        val now = System.currentTimeMillis()
        val usage = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usage.queryEvents((lastEventTime - 1_000L).coerceAtLeast(0L).coerceAtMost(now - 1), now)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val isResumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (isResumed) foregroundPackage = event.packageName
        }
        lastEventTime = now

        val current = foregroundPackage
        val shouldProtect = !current.isNullOrBlank() &&
            current != packageName &&
            current != homePackage() &&
            current != "com.android.systemui"

        if (shouldProtect && vpnRequested &&
            getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE)
                .getString("service_status", "") == "error"
        ) {
            vpnRequested = false
        }

        if (shouldProtect && !vpnRequested && now - lastVpnAttemptAt >= RETRY_INTERVAL_MS) {
            vpnRequested = true
            lastVpnAttemptAt = now
            setState("starting", "Opening $current; starting DNS protection")
            val vpnIntent = Intent(this, GameGuardVpnService::class.java)
                .setAction(GameGuardVpnService.ACTION_START)
            ContextCompat.startForegroundService(this, vpnIntent)
        } else if (!shouldProtect && vpnRequested) {
            stopVpn()
            setState("watching", "Automatic protection is on; waiting for another app")
        } else if (!shouldProtect) {
            setState("watching", "Automatic protection is on; waiting for another app")
        }
        updateNotification(if (shouldProtect) "Protecting the foreground app" else "Waiting for an app to open")
    }

    private fun pauseForScreenOff() {
        handler.removeCallbacks(poll)
        foregroundPackage = null
        lastEventTime = System.currentTimeMillis()
        stopVpn()
        if (isEnabled()) {
            setState("screen_off", "Screen is off; DNS VPN is paused")
            updateNotification("Screen off — protection paused")
        }
    }

    private fun stopVpn() {
        stopService(Intent(this, GameGuardVpnService::class.java))
        vpnRequested = false
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        return appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName
        ) == AppOpsManager.MODE_ALLOWED
    }

    private fun isEnabled(): Boolean =
        getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE)
            .getBoolean(KEY_AUTO_ENABLED, false)

    private fun isInteractive(): Boolean =
        (getSystemService(POWER_SERVICE) as PowerManager).isInteractive

    private fun homePackage(): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }

    private fun setState(state: String, detail: String) {
        val value = "$state|$detail"
        if (lastPublishedState != value) {
            lastPublishedState = value
            getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
                .putString("service_status", state)
                .putString("service_detail", detail)
                .apply()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "GameGuard automatic protection", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_secure)
            .setContentTitle("GameGuard")
            .setContentText(message)
            .setOngoing(true)
            .build()

    private fun updateNotification(message: String) {
        if (lastNotificationMessage == message) return
        lastNotificationMessage = message
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(message))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Some device builds are aggressive about services whose launcher task
        // was swiped away. Reassert the foreground notification and monitoring.
        if (isEnabled()) {
            startForeground(NOTIFICATION_ID, notification("Automatic protection is on"))
            handler.removeCallbacks(poll)
            if (isInteractive()) {
                handler.post(poll)
            } else {
                pauseForScreenOff()
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
            receiverRegistered = false
        }
        // Do not tear down the VPN during an automatic monitor restart. The
        // sticky monitor service will resume and decide whether VPN is needed.
        // Explicit user shutdown clears this flag before onDestroy is reached.
        if (!isEnabled()) stopVpn()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "org.gameguard.android.AUTO_START"
        const val ACTION_STOP = "org.gameguard.android.AUTO_STOP"
        const val KEY_AUTO_ENABLED = "auto_protection_enabled"
        private const val CHANNEL_ID = "gameguard_auto_protection"
        private const val NOTIFICATION_ID = 4202
        private const val POLL_INTERVAL_MS = 1_500L
        private const val EVENT_LOOKBACK_MS = 10_000L
        private const val RETRY_INTERVAL_MS = 5_000L
    }
}
