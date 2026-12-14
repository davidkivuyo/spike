package app.protect.spike

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log

/**
 * Restarts protection after boot only when the user had it enabled and VPN
 * consent is already granted. Never starts without prior explicit consent.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON") {
            return
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ENABLED, false)) return
        if (!prefs.getBoolean(KEY_DISCLOSURE_ACCEPTED, false)) return
        // If VPN permission is not granted, do not prompt from background.
        if (VpnService.prepare(context) != null) {
            Log.i(TAG, "Boot: VPN consent missing, not auto-starting")
            return
        }
        val svc = Intent(context, ProtectVpnService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc)
            } else {
                context.startService(svc)
            }
            Log.i(TAG, "Boot: restarted protection")
        } catch (e: Exception) {
            Log.w(TAG, "Boot: failed to restart", e)
        }
        UpdateScheduler.schedule(context)
    }

    companion object {
        private const val TAG = "BootReceiver"
        const val PREFS = "protect_prefs"
        const val KEY_ENABLED = "protection_enabled"
        const val KEY_DISCLOSURE_ACCEPTED = "disclosure_accepted_v1"
    }
}
