package app.protect.spike

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.SystemClock
import android.util.Log

/**
 * Lightweight periodic update check (no WorkManager dependency).
 * Opt-in only; runs a signed manifest check and applies only if signature+hash are valid.
 */
class UpdateScheduler : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_CHECK -> {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (!prefs.getBoolean(KEY_AUTO_UPDATE, false)) return
                val url = manifestUrl(context)
                if (!url.startsWith("https://")) return
                Thread {
                    val res = BlocklistUpdater.checkAndApply(context, url)
                    Log.i(TAG, "Periodic update: ${res.fold({ it }, { it.message })}")
                }.start()
                schedule(context)
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED -> schedule(context)
        }
    }

    companion object {
        private const val TAG = "UpdateScheduler"
        private const val ACTION_CHECK = "app.protect.spike.CHECK_UPDATE"
        const val PREFS = "protect_prefs"
        const val KEY_AUTO_UPDATE = "auto_update_enabled"
        const val KEY_UPDATE_MANIFEST_URL = "blocklist_manifest_url"
        private const val DEFAULT_MANIFEST_URL = "https://spike.larason.space/manifest.json"
        private const val LEGACY_MANIFEST_URL = "https://example.invalid/protect-blocklist-manifest.json"
        private const val INTERVAL_MS = 24L * 60L * 60L * 1000L

        fun manifestUrl(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_UPDATE_MANIFEST_URL, DEFAULT_MANIFEST_URL)
            return if (saved.isNullOrBlank() || saved == LEGACY_MANIFEST_URL) DEFAULT_MANIFEST_URL else saved
        }

        fun schedule(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(KEY_AUTO_UPDATE, false)
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = pending(context)
            am.cancel(pi)
            if (!enabled) return
            val trigger = SystemClock.elapsedRealtime() + INTERVAL_MS
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
        }

        private fun pending(context: Context): PendingIntent {
            val i = Intent(context, UpdateScheduler::class.java).setAction(ACTION_CHECK)
            return PendingIntent.getBroadcast(context, 42, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
