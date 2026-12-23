package org.gameguard.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import org.gameguard.android.vpn.GameGuardVpnService

/**
 * Restarts protection only when the user previously chose Start protection.
 * If Android requires VPN approval again, it leaves a clear status for the
 * user to resolve by opening GameGuard rather than trying to bypass consent.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences(GameGuardVpnService.PREFERENCES, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_AUTO_START_ENABLED, false)) return

        if (VpnService.prepare(context) != null) {
            prefs.edit()
                .putString("service_status", "needs_attention")
                .putString("service_detail", "Open GameGuard and approve VPN access to resume protection after restart")
                .apply()
            return
        }

        val serviceIntent = Intent(context, GameGuardVpnService::class.java)
            .setAction(GameGuardVpnService.ACTION_START)
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (error: Exception) {
            prefs.edit()
                .putString("service_status", "error")
                .putString("service_detail", "Could not restart protection after reboot: ${error.javaClass.simpleName}")
                .apply()
        }
    }

    companion object {
        const val KEY_AUTO_START_ENABLED = "auto_start_enabled"
    }
}
