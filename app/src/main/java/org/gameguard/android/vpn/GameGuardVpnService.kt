package org.gameguard.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import org.gameguard.android.filter.AdDomainFilter
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class GameGuardVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    private val running = AtomicBoolean(false)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopFiltering()
            stopSelf()
            return START_NOT_STICKY
        }
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, notification("Starting local DNS protection"))
        if (!running.get()) startFiltering()
        return START_STICKY
    }

    private fun startFiltering() {
        setServiceState("starting", "Creating the local DNS-only VPN")
        val descriptor = try {
            Builder()
                .setSession("GameGuard local DNS filter")
                .setMtu(1500)
                .addAddress(VPN_ADDRESS, 32)
                .addDnsServer(DNS_ADDRESS)
                .addRoute(DNS_ADDRESS, 32)
                .establish()
        } catch (error: Exception) {
            setServiceState("error", "Could not establish VPN: ${error.message ?: error.javaClass.simpleName}")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (descriptor == null) {
            setServiceState("error", "Android did not establish the VPN interface. Check VPN permission and system VPN settings.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        tun = descriptor
        val filter = AdDomainFilter(DEFAULT_BLOCKED_DOMAINS)
        running.set(true)
        setServiceState("running", "Local DNS filter active; ${filter.ruleCount()} domain rules loaded")
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification("Local DNS protection is running"))
        worker = thread(name = "GameGuard-DNS", isDaemon = true) {
            processPackets(descriptor, filter)
        }
    }

    private fun processPackets(descriptor: ParcelFileDescriptor, filter: AdDomainFilter) {
        val buffer = ByteArray(32767)
        var readCount = 0L
        var zeroReadCount = 0L
        var readCpuNanos = 0L
        var readWallNanos = 0L
        try {
            // Keep stream creation inside the guarded block so descriptor errors are recorded.
            val input = FileInputStream(descriptor.fileDescriptor)
            val output = FileOutputStream(descriptor.fileDescriptor)
            while (running.get()) {
                val wallStart = SystemClock.elapsedRealtimeNanos()
                val cpuStart = Debug.threadCpuTimeNanos()
                val length = input.read(buffer)
                readWallNanos += SystemClock.elapsedRealtimeNanos() - wallStart
                readCpuNanos += (Debug.threadCpuTimeNanos() - cpuStart).coerceAtLeast(0L)
                readCount++
                if (length == 0) zeroReadCount++
                if (readCount % 64L == 0L) {
                    getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                        .putLong("worker_read_count", readCount)
                        .putLong("worker_zero_reads", zeroReadCount)
                        .putLong("worker_read_cpu_ms", readCpuNanos / 1_000_000L)
                        .putLong("worker_read_wall_ms", readWallNanos / 1_000_000L)
                        .apply()
                }
                // A closed TUN descriptor returns -1. Continuing on EOF would spin the
                // worker continuously and can account for hours of background CPU.
                if (length < 0) {
                    if (running.get()) setServiceState("error", "DNS tunnel closed unexpectedly")
                    break
                }
                if (length == 0) {
                    // A zero-length read should be rare for a non-empty TUN buffer.
                    // Yield briefly rather than allowing a pathological driver response to spin.
                    try { Thread.sleep(10) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
                    continue
                }
                val response = DnsPacketProcessor.process(
                    buffer.copyOf(length), filter, { query -> forwardDns(query) },
                    { host, blocked -> recordDnsLookup(host, blocked) }
                ) ?: continue
                output.write(response)
            }
        } catch (error: Exception) {
            // An exception during an intentional stop is expected; otherwise preserve it for diagnosis.
            if (running.get()) {
                setServiceState("error", "DNS worker stopped: " + (error.message ?: error.javaClass.simpleName))
            }
        } finally {
            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                .putLong("worker_read_count", readCount)
                .putLong("worker_zero_reads", zeroReadCount)
                .putLong("worker_read_cpu_ms", readCpuNanos / 1_000_000L)
                .putLong("worker_read_wall_ms", readWallNanos / 1_000_000L)
                .apply()
            running.set(false)
            try { descriptor.close() } catch (_: Exception) { }
            if (tun === descriptor) tun = null
            stopSelf()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Dismissing the launcher task must not stop the foreground VPN service.
        if (running.get() && tun != null) {
            setServiceState("running", "Protection remains active after GameGuard is dismissed")
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification("Protection is running in the background"))
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun recordDnsLookup(host: String, blocked: Boolean) {
        // DNS history and counters stay in private app storage; nothing is uploaded.
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val blockedCount = prefs.getInt("blocked_count", 0) + if (blocked) 1 else 0
        val allowedCount = prefs.getInt("allowed_count", 0) + if (blocked) 0 else 1
        val editor = prefs.edit()
            .putInt("blocked_count", blockedCount)
            .putInt("allowed_count", allowedCount)
            .putLong("last_dns_at", System.currentTimeMillis())

        // Detailed per-query history is useful while the user is viewing GameGuard,
        // but repeatedly rebuilding and writing the 100-line log in the background
        // adds avoidable work. DNS filtering and counters continue while the screen sleeps.
        val screenInteractive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        if (screenInteractive) {
            val previous = prefs.getString("recent_dns", "").orEmpty()
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            val line = "$time  " + (if (blocked) "BLOCKED " else "ALLOWED ") + host
            val entries = (listOf(line) + previous.lines().filter { it.isNotBlank() }).take(100)
            editor.putString("recent_dns", entries.joinToString("\n"))
        }
        editor.apply()
    }

    private fun setServiceState(state: String, detail: String) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putString("service_status", state)
            .putString("service_detail", detail)
            .apply()
    }

    private fun forwardDns(query: ByteArray): ByteArray? = try {
        DatagramSocket().use { socket ->
            if (!protect(socket)) return null
            socket.soTimeout = 2500
            val server = InetAddress.getByName(UPSTREAM_DNS)
            socket.send(DatagramPacket(query, query.size, server, 53))
            val data = ByteArray(4096)
            val response = DatagramPacket(data, data.size)
            socket.receive(response)
            data.copyOf(response.length)
        }
    } catch (_: Exception) {
        null
    }

    private fun stopFiltering() {
        val wasActive = running.get() || tun != null
        running.set(false)
        try { tun?.close() } catch (_: Exception) { }
        tun = null
        worker = null
        // Preserve a startup error so the screen can explain why the VPN did not start.
        if (wasActive) setServiceState("stopped", "Local DNS protection is stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        stopFiltering()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopFiltering()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "GameGuard protection", NotificationManager.IMPORTANCE_LOW)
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

    companion object {
        const val ACTION_START = "org.gameguard.android.vpn.START"
        const val ACTION_STOP = "org.gameguard.android.vpn.STOP"
        const val PREFERENCES = "gameguard_local"
        private const val CHANNEL_ID = "gameguard_protection"
        private const val NOTIFICATION_ID = 4201
        private const val VPN_ADDRESS = "10.111.0.1"
        private const val DNS_ADDRESS = "10.111.0.2"
        private const val UPSTREAM_DNS = "1.1.1.1"
        private val DEFAULT_BLOCKED_DOMAINS = setOf(
            // Google ad delivery and measurement
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "app-measurement.com",
            // Common third-party ad exchanges and in-app ad networks
            "amazon-adsystem.com", "adnxs.com", "adsrvr.org", "adform.net",
            "advertising.com", "bidswitch.net", "casalemedia.com", "contextweb.com",
            "criteo.com", "criteo.net", "media.net", "moatads.com", "openx.net",
            "pubmatic.com", "rubiconproject.com", "smaato.net", "smartadserver.com",
            "taboola.com", "teads.tv", "outbrain.com",
            // Mobile-game advertising networks; these may affect ad-supported features
            "applovin.com", "applvn.com", "prod-e.axon.ai", "vungle.com", "adcolony.com", "unityads.unity3d.com",
            "chartboost.com", "inmobi.com", "ironsrc.com", "supersonicads.com",
            "startappservice.com", "mintegral.com", "mbridge.com", "fyber.com"
        )
    }
}
