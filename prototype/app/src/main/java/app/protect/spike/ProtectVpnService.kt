package app.protect.spike

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log

/**
 * Foreground VpnService that owns the DNS-only tunnel.
 *
 * This is intentionally a spike, not the production service: it has no per-app
 * controls, no boot receiver and no watchdog. It exists to prove that a local VPN can
 * block tracker DNS lookups without routing any traffic off the device.
 */
class ProtectVpnService : VpnService() {

    private var tun: ParcelFileDescriptor? = null
    private var proxy: DnsProxy? = null
    private var thread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }

        if (tun != null) return START_STICKY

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

            val descriptor = builder.establish()
            if (descriptor == null) {
                Stats.lastError = "VPN permission was not granted"
                stopSelf()
                return START_NOT_STICKY
            }

            val matcher = TrackerMatcher.from(this)
            Stats.rules = matcher.size

            tun = descriptor
            proxy = DnsProxy(this, descriptor, matcher).also { dnsProxy ->
                thread = Thread({ dnsProxy.run() }, "protect-dns").also { it.start() }
            }

            Stats.running = true
            Stats.lastError = null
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
        tun?.close()
        tun = null
        thread?.let { worker ->
            worker.join(500)
        }
        thread = null
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Protection status",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows whether local tracker blocking is running"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startInForeground() {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val largeIcon = BitmapFactory.decodeResource(resources, R.drawable.logo)

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Protect is on")
            .setContentText("Blocking known tracker domains on this device")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setLargeIcon(largeIcon)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP = "app.protect.spike.STOP"

        private const val TAG = "ProtectVpnService"
        private const val CHANNEL_ID = "protect_status"
        private const val NOTIFICATION_ID = 41
    }
}
