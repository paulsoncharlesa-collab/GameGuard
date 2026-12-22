package org.gameguard.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import org.gameguard.android.filter.AdDomainFilter
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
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
        val descriptor = Builder()
            .setSession("GameGuard local DNS filter")
            .setMtu(1500)
            .addAddress(VPN_ADDRESS, 32)
            .addDnsServer(DNS_ADDRESS)
            .addRoute(DNS_ADDRESS, 32)
            .establish()
        if (descriptor == null) {
            stopSelf()
            return
        }
        tun = descriptor
        running.set(true)
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification("Local DNS protection is running"))
        worker = thread(name = "GameGuard-DNS", isDaemon = true) {
            processPackets(descriptor)
        }
    }

    private fun processPackets(descriptor: ParcelFileDescriptor) {
        val input = FileInputStream(descriptor.fileDescriptor)
        val output = FileOutputStream(descriptor.fileDescriptor)
        val buffer = ByteArray(32767)
        val filter = AdDomainFilter(DEFAULT_BLOCKED_DOMAINS)
        try {
            while (running.get()) {
                val length = input.read(buffer)
                if (length <= 0) continue
                val response = DnsPacketProcessor.process(
                    buffer.copyOf(length), filter, { query -> forwardDns(query) },
                    { host, blocked -> recordDnsLookup(host, blocked) }
                ) ?: continue
                output.write(response)
            }
        } catch (_: Exception) {
            // Closing the TUN descriptor or stopping the service ends the loop.
        } finally {
            running.set(false)
            stopSelf()
        }
    }

    private fun recordDnsLookup(host: String, blocked: Boolean) {
        // Recent DNS activity is stored locally for troubleshooting; nothing is uploaded.
        val prefs = getSharedPreferences("gameguard_local", MODE_PRIVATE)
        val previous = prefs.getString("recent_dns", "").orEmpty()
        val line = (if (blocked) "BLOCKED " else "ALLOWED ") + host
        val entries = (listOf(line) + previous.lines().filter { it.isNotBlank() })
            .distinct().take(100)
        prefs.edit().putString("recent_dns", entries.joinToString("\n")).apply()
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
        running.set(false)
        try { tun?.close() } catch (_: Exception) { }
        tun = null
        worker = null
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
        private const val CHANNEL_ID = "gameguard_protection"
        private const val NOTIFICATION_ID = 4201
        private const val VPN_ADDRESS = "10.111.0.1"
        private const val DNS_ADDRESS = "10.111.0.2"
        private const val UPSTREAM_DNS = "1.1.1.1"
        private val DEFAULT_BLOCKED_DOMAINS = setOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "adnxs.com", "app-measurement.com"
        )
    }
}
