package app.protect.spike

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Spike UI. A production build would use Compose and a ViewModel; this screen is
 * deliberately dependency-free so the prototype builds fast and is easy to audit.
 */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var counts: TextView
    private lateinit var rules: TextView
    private lateinit var error: TextView
    private lateinit var events: TextView
    private lateinit var enableButton: Button
    private lateinit var disableButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        askForNotifications()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }

        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            contentDescription = "Protect logo"
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(88), dp(88)).apply {
            bottomMargin = dp(12)
        })

        root.addView(TextView(this).apply {
            text = "Protect"
            textSize = 32f
            setTypeface(typeface, Typeface.BOLD)
        })

        root.addView(TextView(this).apply {
            text = "Local DNS tracker blocker — no remote server, no account, no telemetry."
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(6), 0, dp(20))
        })

        status = TextView(this).apply {
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(status)

        rules = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(6), 0, 0)
        }
        root.addView(rules)

        counts = TextView(this).apply {
            textSize = 16f
            setPadding(0, dp(12), 0, dp(16))
        }
        root.addView(counts)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        enableButton = Button(this).apply {
            text = "Enable protection"
            setOnClickListener { enableProtection() }
        }
        buttons.addView(enableButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(8)
        })

        disableButton = Button(this).apply {
            text = "Disable"
            setOnClickListener { disableProtection() }
        }
        buttons.addView(disableButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(8)
        })
        root.addView(buttons)

        error = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(180, 0, 0))
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        root.addView(error)

        root.addView(TextView(this).apply {
            text = "Recent DNS activity"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(24), 0, dp(8))
        })

        events = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(40, 40, 40))
            setLineSpacing(0f, 1.25f)
        }
        root.addView(events)

        root.addView(Button(this).apply {
            text = "Reset counters"
            setOnClickListener {
                Stats.reset()
                render()
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(20)
        })

        root.addView(TextView(this).apply {
            text = "Spike limitations: DNS lookups only. Apps that use DNS-over-HTTPS, " +
                "hardcoded IPs or a private DNS server can bypass this. A private DNS " +
                "setting may also prevent blocking. See docs/PLAN.md for the full design."
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, dp(24), 0, 0)
        })

        return ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
    }

    private fun enableProtection() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            startActivityForResult(prepareIntent, REQUEST_VPN)
        } else {
            startVpn()
        }
    }

    private fun startVpn() {
        val intent = Intent(this, ProtectVpnService::class.java)
        startForegroundService(intent)
        status.postDelayed({ render() }, 500)
    }

    private fun disableProtection() {
        val intent = Intent(this, ProtectVpnService::class.java)
            .setAction(ProtectVpnService.ACTION_STOP)
        startService(intent)
        status.postDelayed({ render() }, 500)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VPN && resultCode == RESULT_OK) {
            startVpn()
        } else if (requestCode == REQUEST_VPN) {
            Stats.lastError = "VPN permission was denied"
            render()
        }
    }

    private fun render() {
        val running = Stats.running
        status.text = if (running) "ON — blocking locally" else "OFF"
        status.setTextColor(if (running) Color.rgb(0, 130, 70) else Color.rgb(170, 40, 40))
        rules.text = "Blocklist: ${Stats.rules} domains"
        counts.text = "Blocked ${Stats.blocked.get()}   ·   Allowed ${Stats.allowed.get()}"

        val message = Stats.lastError
        if (message.isNullOrBlank()) {
            error.visibility = View.GONE
        } else {
            error.visibility = View.VISIBLE
            error.text = message
        }

        val lines = Stats.snapshot()
        events.text = if (lines.isEmpty()) {
            "No DNS activity yet. Enable protection, then open another app."
        } else {
            lines.joinToString("\n")
        }

        enableButton.isEnabled = !running
        disableButton.isEnabled = running
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_VPN = 1
    }
}
