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
        maybeShowDisclosure()
        if (intent?.getBooleanExtra(EXTRA_AUTO_START, false) == true) {
            handler.postDelayed({ if (!Stats.running) enableProtection() }, 600)
        }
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

        val pauseRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pauseBtn = Button(this).apply { text = "Pause 1h"; setOnClickListener { pauseProtection(60) } }
        val resumeBtn = Button(this).apply { text = "Resume"; setOnClickListener { resumeProtection() } }
        pauseRow.addView(pauseBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8); topMargin = dp(8) })
        pauseRow.addView(resumeBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(8); topMargin = dp(8) })
        root.addView(pauseRow)

        val toolsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun toolBtn(label: String, cb: () -> Unit) = Button(this).apply { text = label; textSize = 12f; setOnClickListener { cb() } }
        toolsRow.addView(toolBtn("Apps") { showAppsDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6); topMargin = dp(8) })
        toolsRow.addView(toolBtn("Rules") { showRulesDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6); topMargin = dp(8) })
        toolsRow.addView(toolBtn("Fix breakage") { showFixBreakageDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { topMargin = dp(8) })
        root.addView(toolsRow)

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
            text = "Limitations: DNS lookups only. Apps can bypass via DNS-over-HTTPS, " +
                "hardcoded IPs, or Private DNS hostname (strict) mode. Strict Private DNS " +
                "is incompatible with this DNS-only mode (use Automatic/Off). " +
                "Per-app bypass/allow rules apply to new DNS lookups."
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
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_DISCLOSURE_ACCEPTED, false)) {
            maybeShowDisclosure(force = true)
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            startActivityForResult(prepareIntent, REQUEST_VPN)
        } else {
            startVpn()
        }
    }

    private fun maybeShowDisclosure(force: Boolean = false) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!force && prefs.getBoolean(KEY_DISCLOSURE_ACCEPTED, false)) return
        val message = "Protect uses Android's local VPN to see DNS names that apps try to contact.\n\n" +
            "• It runs on this device only. No remote server, no account, no telemetry.\n" +
            "• It blocks known tracker domains and lets other traffic continue.\n" +
            "• It cannot read encrypted HTTPS content.\n" +
            "• Private DNS provider hostname (strict) is incompatible with this DNS-only mode. Use Automatic or Off.\n" +
            "• DNS-only mode cannot block trackers that use hardcoded IPs/DoH inside apps.\n\n" +
            "Enable only if you understand and consent."
        val root = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = message
                setPadding(dp(24), dp(20), dp(24), dp(8))
                textSize = 14f
            })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Before enabling protection")
            .setView(root)
            .setCancelable(!force)
            .setNegativeButton("Not now") { d, _ -> d.dismiss() }
            .setPositiveButton("I understand") { d, _ ->
                prefs.edit().putBoolean(KEY_DISCLOSURE_ACCEPTED, true).apply()
                d.dismiss()
            }
            .show()
    }

    private fun startVpn() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, true).apply()
        val intent = Intent(this, ProtectVpnService::class.java)
        startForegroundService(intent)
        status.postDelayed({ render() }, 500)
    }

    private fun disableProtection() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, false).apply()
        val intent = Intent(this, ProtectVpnService::class.java)
            .setAction(ProtectVpnService.ACTION_STOP)
        startService(intent)
        Stats.resume()
        status.postDelayed({ render() }, 500)
    }

    private fun pauseProtection(minutes: Int) {
        if (!Stats.running) return
        Stats.pauseMinutes(minutes)
        startService(Intent(this, ProtectVpnService::class.java).setAction(ProtectVpnService.ACTION_PAUSE))
        render()
    }

    private fun resumeProtection() {
        if (!Stats.running) return
        Stats.resume()
        startService(Intent(this, ProtectVpnService::class.java).setAction(ProtectVpnService.ACTION_RESUME))
        render()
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
        val paused = Stats.isPaused()
        status.text = when {
            !running -> "OFF"
            paused -> "PAUSED — traffic allowed"
            else -> "ON — blocking locally"
        }
        status.setTextColor(
            when {
                !running -> Color.rgb(170, 40, 40)
                paused -> Color.rgb(180, 120, 0)
                else -> Color.rgb(0, 130, 70)
            }
        )
        rules.text = "Blocklist: ${Stats.rules} domains · allow ${TrackerMatcher.lastAllowCount} FCM/platform exceptions"
        counts.text = "Blocked ${Stats.blocked.get()}   ·   Allowed ${Stats.allowed.get()}"

        val message = Stats.lastError
        if (message.isNullOrBlank()) {
            error.visibility = View.GONE
        } else {
            error.visibility = View.VISIBLE
            error.text = message
        }

        val top = Stats.topBlockedApps(5)
        val topText = if (top.isEmpty()) "" else {
            "\n\nTop blocked apps:\n" + top.joinToString("\n") { (pkg, n) -> "  $n  ${pkg.substringAfterLast('.')}" }
        }
        val lines = Stats.snapshot()
        events.text = if (lines.isEmpty()) {
            "No DNS activity yet. Enable protection, then open another app.$topText"
        } else {
            lines.joinToString("\n") + topText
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

    private fun showAppsDialog() {
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null || (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
            .sortedBy { (pm.getApplicationLabel(it) ?: it.packageName).toString().lowercase() }
            .take(120)
        val labels = apps.map {
            val name = pm.getApplicationLabel(it).toString()
            val bypass = RulesStore.isAppBypassed(this, it.packageName)
            (if (bypass) "[BYPASS] " else "") + name + "\n" + it.packageName
        }.toTypedArray()
        val checked = apps.map { RulesStore.isAppBypassed(this, it.packageName) }.toBooleanArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Apps (checked = bypass Protect)")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val pkg = apps[which].packageName
                if (isChecked) RulesStore.addBypassApp(this, pkg) else RulesStore.removeBypassApp(this, pkg)
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showRulesDialog() {
        val allow = RulesStore.allowDomains(this).sorted()
        val bypass = RulesStore.bypassedApps(this).sorted()
        val msg = buildString {
            append("Allowed domains (user):\n")
            append(if (allow.isEmpty()) "(none)" else allow.joinToString("\n"))
            append("\n\nBypassed apps:\n")
            append(if (bypass.isEmpty()) "(none)" else bypass.joinToString("\n"))
            append("\n\nBlocklist: ${Stats.rules} bundled domains; allowlist exceptions: ${TrackerMatcher.lastAllowCount}")
        }
        val root = ScrollView(this).apply { addView(TextView(this@MainActivity).apply { text = msg; setPadding(dp(20), dp(16), dp(20), dp(8)); textSize = 12f; typeface = Typeface.MONOSPACE }) }
        android.app.AlertDialog.Builder(this)
            .setTitle("Rules / allowlist")
            .setView(root)
            .setNeutralButton("Export") { _, _ -> exportRules() }
            .setNegativeButton("Import") { _, _ -> promptImportRules() }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun exportRules() {
        try {
            val f = java.io.File(getExternalFilesDir(null), "protect-rules.json")
            f.writeText(RulesStore.exportJson(this))
            Stats.lastError = "Exported rules to ${f.absolutePath}"
            render()
        } catch (e: Exception) {
            Stats.lastError = "Export failed: ${e.message}"; render()
        }
    }

    private fun promptImportRules() {
        val input = android.widget.EditText(this).apply { hint = "Paste JSON export here" }
        android.app.AlertDialog.Builder(this)
            .setTitle("Import rules JSON")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Import") { _, _ ->
                val res = RulesStore.importJson(this, input.text.toString())
                Stats.lastError = res.fold(onSuccess = { "Rules imported" }, onFailure = { "Import failed: ${it.message}" })
                render()
            }
            .show()
    }

    private fun showFixBreakageDialog() {
        val recentBlocked = Stats.snapshot().filter { it.contains(" BLOCK ") }.take(20)
        if (recentBlocked.isEmpty()) {
            Stats.lastError = "No recent blocked domains to allow."
            render(); return
        }
        val domains = recentBlocked.map { line -> line.substringAfterLast("  ").trim() }.distinct().take(15)
        val items = domains.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Allow a recently blocked domain")
            .setItems(items) { _, which ->
                val d = domains[which]
                RulesStore.addAllowDomain(this, d)
                Stats.lastError = "Allowed $d (applies to new lookups)."
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_VPN = 1
        private const val PREFS = "protect_prefs"
        private const val KEY_DISCLOSURE_ACCEPTED = "disclosure_accepted_v1"
        private const val KEY_ENABLED = "protection_enabled"
        const val EXTRA_AUTO_START = "auto_start"
    }
}
