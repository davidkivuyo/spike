package app.protect.spike

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Log

/**
 * Foreground VpnService that owns the DNS-only tunnel.
 *
 * DNS-only spike: blocks tracker domains via local DNS. Bypassed apps are excluded
 * from the VPN tunnel at establish() time (toggle requires VPN restart to apply).
 */
class ProtectVpnService : VpnService() {

    private var tun: ParcelFileDescriptor? = null
    private var proxy: DnsProxy? = null
    private var thread: Thread? = null
    private var inputCloseable: java.io.FileInputStream? = null

    override fun onCreate() {
        super.onCreate()
        Stats.init(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown(); stopSelf(); return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                Stats.pauseMinutes(60); updateNotification(); return START_STICKY
            }
            ACTION_RESUME -> {
                Stats.resume(); updateNotification(); return START_STICKY
            }
            ACTION_RESTART -> {
                // Re-establish to apply rule changes (e.g. per-app bypass list).
                shutdown()
                // fall through to normal start
            }
        }

        if (tun != null) return START_STICKY

        if (isStrictPrivateDns()) {
            Stats.lastError = STRICT_PRIVATE_DNS_ERROR
            Stats.running = false
            // MainActivity starts this service with startForegroundService() (O+),
            // so we must call startForeground() even when refusing to start.
            startInForeground(
                title = "Protect can't start",
                text = "Strict Private DNS is on. Set Private DNS to Automatic or Off.",
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        startInForeground()

        return try {
            val builder = Builder()
                .setSession("Protect spike")
                .addAddress("10.111.222.1", 24)
                .addDnsServer("10.111.222.2")
                .addRoute("10.111.222.2", 32)
                .setMtu(1500)
                .setBlocking(true)

            // Do not capture our own DNS forwarding traffic.
            builder.addDisallowedApplication(packageName)
            // Bypassed apps are excluded from the VPN tunnel (their DNS is not filtered).
            for (pkg in RulesStore.bypassedApps(this)) {
                if (pkg == packageName) continue
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not bypass package $pkg", e)
                }
            }

            val descriptor = builder.establish()
            if (descriptor == null) {
                Stats.lastError = "VPN permission was not granted"
                stopSelf()
                return START_NOT_STICKY
            }

            val matcher = TrackerMatcher.from(this)
            Stats.rules = matcher.size

            tun = descriptor
            proxy = DnsProxy(this, descriptor, matcher, bypass = { Stats.isPaused() }).also { dnsProxy ->
                inputCloseable = dnsProxy.inputStream
                thread = Thread({ dnsProxy.run() }, "protect-dns").also { it.start() }
            }

            Stats.running = true
            Stats.lastError = null
            updateNotification()
            START_STICKY
        } catch (e: Exception) {
            Stats.lastError = e.message
            Stats.running = false
            Log.e(TAG, "Failed to start VPN", e)
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onRevoke() {
        Log.i(TAG, "VPN permission revoked")
        Stats.lastError = "VPN permission was revoked by the system or another VPN."
        // Do not clear the user's "enabled" preference here; revocation can come
        // from another VPN or the system. BootReceiver will only restart if VPN
        // consent is still granted.
        shutdown()
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        Stats.running = false
        proxy?.stop()
        proxy = null
        try { inputCloseable?.close() } catch (_: Exception) {}
        inputCloseable = null
        tun?.close()
        tun = null
        thread?.let { worker ->
            worker.join(800)
            if (worker.isAlive) worker.interrupt()
        }
        thread = null
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows whether local tracker blocking is running"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startInForeground(
        title: String = "",
        text: String = "",
    ) {
        val t = title.ifEmpty { getString(R.string.notif_running_title) }
        val x = text.ifEmpty { getString(R.string.notif_running_text) }
        val notification = buildNotification(t, x)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        val paused = Stats.isPaused()
        val title = if (paused) getString(R.string.notif_paused_title) else getString(R.string.notif_running_title)
        val text = if (paused) {
            getString(R.string.notif_paused_text)
        } else {
            "Blocked ${Stats.blocked.get()} · Allowed ${Stats.allowed.get()}"
        }
        nm.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun buildNotification(title: String, text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ProtectVpnService::class.java).setAction(if (Stats.isPaused()) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val largeIcon = BitmapFactory.decodeResource(resources, R.drawable.logo)
        val actionLabel = if (Stats.isPaused()) getString(R.string.notif_action_resume) else getString(R.string.notif_action_pause)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setLargeIcon(largeIcon)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .addAction(Notification.Action.Builder(null, actionLabel, pauseIntent).build())
            .build()
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

    private fun isStrictPrivateDns(): Boolean {
        // Android 9+ "Private DNS" has three modes:
        //   off          - use network DNS (cleartext)
        //   opportunistic- use DoT if the network's DNS supports it, else cleartext
        //   hostname     - strict DoT to a specific provider (e.g. one.one.one.one)
        //
        // This spike is DNS-only: it routes a single /32 to a local DNS stub. In
        // strict/hostname mode Android's resolver tries to validate a private DNS
        // provider and marks DNS broken instead of using our local resolver. We fail
        // closed with an explicit message rather than silently breaking connectivity.
        val mode = (Settings.Global.getString(contentResolver, "private_dns_mode") ?: "off")
            .lowercase()
        return mode == "hostname" || mode == "strict"
    }

    companion object {
        const val ACTION_STOP = "app.protect.spike.STOP"
        const val ACTION_PAUSE = "app.protect.spike.PAUSE"
        const val ACTION_RESUME = "app.protect.spike.RESUME"
        const val ACTION_RESTART = "app.protect.spike.RESTART"

        private const val STRICT_PRIVATE_DNS_ERROR =
            "Private DNS is set to a specific provider (strict mode). " +
                "Protect's DNS-only blocker can't run with strict Private DNS because Android " +
                "will bypass or break the local DNS tunnel. " +
                "Set Private DNS to Automatic (opportunistic) or Off, then enable Protect. " +
                "Settings > Network & internet/Connections > Private DNS."

        private const val TAG = "ProtectVpnService"
        private const val CHANNEL_ID = "protect_status"
        private const val NOTIFICATION_ID = 41
    }
}
