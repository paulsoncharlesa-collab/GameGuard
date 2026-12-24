package org.gameguard.android

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.gameguard.android.vpn.GameGuardVpnService

class MainActivity : ComponentActivity() {
    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startProtection()
        } else {
            getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
                .putString("service_status", "permission_denied")
                .putString("service_detail", "VPN permission was not approved")
                .apply()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            GameGuardApp(
                onStart = {
                    val prepareIntent = VpnService.prepare(this)
                    if (prepareIntent == null) startProtection() else vpnPermission.launch(prepareIntent)
                },
                onStop = { stopProtection() },
                clearDnsLog = {
                    getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
                        .remove("recent_dns")
                        .putInt("blocked_count", 0)
                        .putInt("allowed_count", 0)
                        .remove("last_dns_at")
                        .apply()
                },
                readDnsLog = { getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).getString("recent_dns", "").orEmpty() },
                readStatus = {
                    val prefs = getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE)
                    val status = prefs.getString("service_status", "not_started").orEmpty()
                    val detail = prefs.getString("service_detail", "Protection has not been started").orEmpty()
                    val blocked = prefs.getInt("blocked_count", 0)
                    val allowed = prefs.getInt("allowed_count", 0)
                    val reads = prefs.getLong("worker_read_count", 0)
                    val zeroReads = prefs.getLong("worker_zero_reads", 0)
                    val readCpuMs = prefs.getLong("worker_read_cpu_ms", 0)
                    val readWallMs = prefs.getLong("worker_read_wall_ms", 0)
                    "$status|$detail|DNS lookups: $blocked blocked, $allowed allowed|VPN worker diagnostics: $reads reads, $zeroReads zero-length reads, $readCpuMs ms CPU during $readWallMs ms spent inside reads"
                }
            )
        }
    }

    private fun startProtection() {
        getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
            .putString("service_status", "starting")
            .putString("service_detail", "Starting the local DNS filter")
            .apply()
        val intent = Intent(this, GameGuardVpnService::class.java).setAction(GameGuardVpnService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopProtection() {
        val intent = Intent(this, GameGuardVpnService::class.java).setAction(GameGuardVpnService.ACTION_STOP)
        startService(intent)
    }
}

@Composable
private fun GameGuardApp(
    onStart: () -> Unit,
    onStop: () -> Unit,
    clearDnsLog: () -> Unit,
    readDnsLog: () -> String,
    readStatus: () -> String
) {
    var dnsLog by remember { mutableStateOf("") }
    var serviceStatus by remember { mutableStateOf(readStatus()) }
    val state = serviceStatus.substringBefore("|")
    val isStartingOrRunning = state == "starting" || state == "running"
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.Top,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("GameGuard", style = MaterialTheme.typography.headlineLarge)
                Text("Local DNS ad-domain filtering", modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge)
                Text(
                    "VPN status: $serviceStatus".replace("|", "\n"),
                    modifier = Modifier.padding(top = 20.dp), style = MaterialTheme.typography.bodyMedium
                )
                Button(onClick = {
                    if (isStartingOrRunning) {
                        onStop()
                        serviceStatus = "stopping|Stopping local DNS protection"
                    } else {
                        onStart()
                        serviceStatus = "starting|Waiting for Android VPN approval or service startup"
                    }
                }, modifier = Modifier.padding(top = 20.dp)) {
                    Text(if (isStartingOrRunning) "Stop protection" else "Start protection")
                }
                OutlinedButton(onClick = {
                    dnsLog = readDnsLog()
                    serviceStatus = readStatus()
                }, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Refresh status & DNS activity")
                }
                OutlinedButton(onClick = {
                    clearDnsLog()
                    dnsLog = ""
                    serviceStatus = readStatus()
                }, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Clear local DNS history")
                }
                Text(
                    if (dnsLog.isBlank()) "No DNS activity recorded yet. Start protection, use another app, then refresh. DNS history stays on this phone."
                    else "Recent DNS activity (stored only on this phone):\n$dnsLog",
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Only DNS requests are routed through GameGuard. Other app traffic stays on its normal network path. Some ad-supported app features may be affected by broader blocking rules; disable protection if an app stops working.",
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
