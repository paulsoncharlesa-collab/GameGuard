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
        if (result.resultCode == Activity.RESULT_OK) startProtection()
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
                readDnsLog = { getSharedPreferences("gameguard_local", MODE_PRIVATE).getString("recent_dns", "").orEmpty() }
            )
        }
    }

    private fun startProtection() {
        val intent = Intent(this, GameGuardVpnService::class.java).setAction(GameGuardVpnService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopProtection() {
        val intent = Intent(this, GameGuardVpnService::class.java).setAction(GameGuardVpnService.ACTION_STOP)
        startService(intent)
    }
}

@Composable
private fun GameGuardApp(onStart: () -> Unit, onStop: () -> Unit, readDnsLog: () -> String) {
    var enabled by remember { mutableStateOf(false) }
    var dnsLog by remember { mutableStateOf("") }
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
                    if (enabled) "Protection requested. Check the Android VPN indicator."
                    else "Tap Start protection to activate the local DNS filter. Android may show a VPN approval screen the first time. If permission was already granted, Android may start without showing it again.",
                    modifier = Modifier.padding(top = 24.dp), style = MaterialTheme.typography.bodyMedium
                )
                Button(onClick = {
                    if (enabled) onStop() else onStart()
                    enabled = !enabled
                }, modifier = Modifier.padding(top = 20.dp)) {
                    Text(if (enabled) "Stop protection" else "Start protection")
                }
                OutlinedButton(onClick = { dnsLog = readDnsLog() }, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Refresh DNS activity")
                }
                Text(
                    if (dnsLog.isBlank()) "No DNS activity recorded yet. After starting protection, use another app and return here to refresh. This history stays on this phone."
                    else "Recent DNS activity (stored only on this phone):\n$dnsLog",
                    modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Only DNS requests are routed through GameGuard. Other app traffic stays on its normal network path. The blocklist is conservative; some ads may still appear.",
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
