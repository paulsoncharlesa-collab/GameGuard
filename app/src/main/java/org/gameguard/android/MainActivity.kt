package org.gameguard.android

import android.app.Activity
import android.app.AppOpsManager
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Process
import android.provider.Settings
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
            startAutomaticProtection()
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
                appVersion = run {
                    val info = packageManager.getPackageInfo(packageName, 0)
                    "v${info.versionName} (build ${info.longVersionCode})"
                },
                onStart = { requestAutomaticProtection() },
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
                    "$status|$detail|DNS lookups: $blocked blocked, $allowed allowed"
                }
            )
        }
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        return appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName
        ) == AppOpsManager.MODE_ALLOWED
    }

    private fun requestAutomaticProtection() {
        if (!hasUsageAccess()) {
            getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
                .putString("service_status", "needs_usage_access")
                .putString("service_detail", "Allow Usage Access for GameGuard in Android Settings, then tap Start again")
                .apply()
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent == null) startAutomaticProtection() else vpnPermission.launch(prepareIntent)
    }

    private fun startAutomaticProtection() {
        val prefs = getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE)
        prefs.edit()
            .putBoolean(ForegroundAppMonitorService.KEY_AUTO_ENABLED, true)
            .putString("service_status", "starting")
            .putString("service_detail", "Starting automatic foreground-app protection")
            .apply()
        val intent = Intent(this, ForegroundAppMonitorService::class.java)
            .setAction(ForegroundAppMonitorService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopProtection() {
        getSharedPreferences(GameGuardVpnService.PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(ForegroundAppMonitorService.KEY_AUTO_ENABLED, false)
            .putString("service_status", "stopped")
            .putString("service_detail", "Automatic protection is turned off")
            .apply()
        stopService(Intent(this, ForegroundAppMonitorService::class.java))
        stopService(Intent(this, GameGuardVpnService::class.java))
    }
}

@Composable
private fun GameGuardApp(
    appVersion: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    clearDnsLog: () -> Unit,
    readDnsLog: () -> String,
    readStatus: () -> String
) {
    var dnsLog by remember { mutableStateOf("") }
    var serviceStatus by remember { mutableStateOf(readStatus()) }
    val state = serviceStatus.substringBefore("|")
    val autoProtectionEnabled = state == "starting" || state == "running" ||
        state == "watching" || state == "screen_off"
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.Top,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("GameGuard", style = MaterialTheme.typography.headlineLarge)
                Text("Automatic local DNS ad-domain filtering", modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge)
                Text(
                    "VPN status: $serviceStatus".replace("|", "\n"),
                    modifier = Modifier.padding(top = 20.dp), style = MaterialTheme.typography.bodyMedium
                )
                Button(onClick = {
                    if (autoProtectionEnabled) {
                        onStop()
                        serviceStatus = "stopped|Automatic protection is turned off"
                    } else {
                        onStart()
                        serviceStatus = "starting|Setting up automatic protection"
                    }
                }, modifier = Modifier.padding(top = 20.dp)) {
                    Text(if (autoProtectionEnabled) "Turn off protection" else "Start automatic protection")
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
                    "First setup requires Android Usage Access and VPN approval. Usage Access lets GameGuard identify the foreground app name; it does not read screen contents. Protection pauses on the home screen and when the display turns off.",
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall
                )
                Text(
                    if (dnsLog.isBlank()) "No DNS activity recorded yet. Start automatic protection, use another app, then refresh. DNS history stays on this phone."
                    else "Recent DNS activity (stored only on this phone):\n$dnsLog",
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Only DNS requests are routed through GameGuard. Other app traffic stays on its normal network path. Some ad-supported app features may be affected by broader blocking rules; disable protection if an app stops working.",
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "GameGuard $appVersion",
                    modifier = Modifier.padding(top = 24.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
