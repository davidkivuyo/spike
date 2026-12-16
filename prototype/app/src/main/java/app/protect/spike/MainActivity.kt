package app.protect.spike

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Bugatti-styled main UI. Layout follows design_concept structure (header + tune sidebar,
 * home/live log/apps tabs) while preserving existing prototype functionality.
 */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var counts: TextView
    private lateinit var rules: TextView
    private lateinit var error: TextView
    private lateinit var events: TextView
    private lateinit var heroCount: TextView
    private lateinit var primaryButton: Button
    private lateinit var homeSection: View
    private lateinit var liveLogSection: View
    private lateinit var appsSection: View
    private lateinit var appsListContainer: LinearLayout
    private lateinit var appsCountLabel: TextView
    private lateinit var appsDashCounts: TextView
    private lateinit var appsDashTop: TextView
    private lateinit var appsDashLast: TextView
    private lateinit var navHome: TextView
    private lateinit var navLive: TextView
    private lateinit var navApps: TextView
    private lateinit var sidebar: View
    private lateinit var scrim: View

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val prefs = newBase.getSharedPreferences(PREFS, MODE_PRIVATE)
        val dark = prefs.getString(KEY_THEME_MODE, THEME_DARK) != THEME_LIGHT
        val config = Configuration(newBase.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Stats.init(this)
        window.statusBarColor = getColor(R.color.bg)
        window.navigationBarColor = getColor(R.color.bg)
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
        val root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.bg)) }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
        }

        content.addView(buildHeader())
        content.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.outline_variant))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })

        val body = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        homeSection = buildHome()
        liveLogSection = buildLiveLog()
        appsSection = buildApps()
        body.addView(homeSection)
        body.addView(liveLogSection)
        body.addView(appsSection)
        content.addView(body)

        content.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.outline_variant))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })
        content.addView(buildBottomNav())

        root.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        scrim = View(this).apply {
            setBackgroundColor(0x88000000.toInt())
            visibility = View.GONE
            setOnClickListener { closeSidebar() }
        }
        root.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        sidebar = buildSidebar()
        root.addView(sidebar, FrameLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.82f).toInt().coerceAtMost(dp(340)), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))

        showTab(Tab.HOME)
        return root
    }

    private fun buildHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(18), dp(16), dp(14))
            setBackgroundColor(getColor(R.color.bg))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            contentDescription = "Protect logo"
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        header.addView(TextView(this).apply {
            text = "PROTECT"
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.12f
            textSize = 14f
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val tune = TextView(this).apply {
            text = "TUNE"
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.10f
            textSize = 11f
            setTextColor(getColor(R.color.text_primary))
            background = getDrawable(R.drawable.bg_button_secondary)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            contentDescription = "Settings and controls"
            setOnClickListener { if (sidebar.visibility == View.VISIBLE) closeSidebar() else openSidebar() }
        }
        header.addView(tune)
        return header
    }

    private fun buildSidebar(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
            visibility = View.GONE
            isClickable = true
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        panel.addView(monoLabel("CONTROLS", 12f, R.color.text_secondary).apply { letterSpacing = 0.12f; setPadding(0,0,0,dp(8)) })
        panel.addView(bodyText("Rules, updates, and app controls.", 13f, R.color.text_secondary).apply { setPadding(0,0,0,dp(16)) })
        panel.addView(divider())

        // Theme toggle (light/dark)
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(6))
        }
        val themeLabel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        themeLabel.addView(TextView(this).apply {
            text = "DARK THEME"
            typeface = Typeface.MONOSPACE
            textSize = 11f
            letterSpacing = 0.10f
            setTextColor(getColor(R.color.text_primary))
        })
        themeLabel.addView(TextView(this).apply {
            text = "Switch between light and dark mode"
            typeface = Typeface.SANS_SERIF
            textSize = 12f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        })
        themeRow.addView(themeLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
        val themeSwitch = Switch(this).apply {
            isChecked = isDarkThemeEnabled()
            contentDescription = "Toggle dark theme"
            applySwitchTint(this)
            setOnCheckedChangeListener { _, checked -> setDarkTheme(checked) }
        }
        themeRow.addView(themeSwitch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(themeRow)
        panel.addView(divider())

        fun addAction(label: String, action: () -> Unit) {
            val b = secondaryButton(label) { closeSidebar(); action() }
            panel.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        }
        addAction(getString(R.string.disable)) { disableProtection() }
        addAction(getString(R.string.rules)) { showRulesDialog() }
        addAction(getString(R.string.fix_breakage)) { showFixBreakageDialog() }
        addAction(getString(R.string.check_updates)) { checkBlocklistUpdate() }
        addAction(getString(R.string.licences)) { showLicencesDialog() }
        addAction(getString(R.string.privacy)) { showPrivacyDialog() }
        panel.addView(View(this), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        panel.addView(bodyText("Protect runs locally on this device.", 12f, R.color.text_secondary))
        return panel
    }

    private fun openSidebar() { scrim.visibility = View.VISIBLE; sidebar.visibility = View.VISIBLE }
    private fun closeSidebar() { scrim.visibility = View.GONE; sidebar.visibility = View.GONE }

    private fun buildHome(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }

        root.addView(monoLabel("LOCAL DNS TRACKER BLOCKER", 12f, R.color.text_secondary).apply {
            setPadding(0, 0, 0, dp(10)); letterSpacing = 0.12f
        })
        heroCount = TextView(this).apply {
            text = "0 BLOCKED"
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textSize = 42f
            setTextColor(getColor(R.color.text_primary))
            letterSpacing = 0.02f
            setLineSpacing(0f, 1.0f)
        }
        root.addView(heroCount)
        root.addView(bodyText("Silent tracker DNS requests are blocked locally on this device before they leave. No account, no telemetry.", 14f, R.color.text_secondary).apply {
            setPadding(0, dp(10), 0, dp(16))
        })
        status = monoLabel(getString(R.string.status_off), 12f, R.color.status_off).apply { letterSpacing = 0.12f }
        root.addView(status)

        primaryButton = primaryPill(getString(R.string.enable_protection)) { onPrimaryAction() }
        root.addView(primaryButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(16) })

        root.addView(divider(dp(24)))
        root.addView(monoLabel("PROTECTION STATUS", 12f, R.color.text_secondary).apply { setPadding(0, dp(20), 0, dp(8)); letterSpacing = 0.12f })
        counts = bodyText("", 16f, R.color.text_primary)
        root.addView(counts)
        rules = bodyText("", 13f, R.color.text_secondary).apply { setPadding(0, dp(6), 0, 0) }
        root.addView(rules)
        error = bodyText("", 13f, R.color.danger).apply { setPadding(0, dp(10), 0, 0); visibility = View.GONE }
        root.addView(error)

        root.addView(divider(dp(20)))
        root.addView(bodyText(
            "Limitations: DNS lookups only. Apps can bypass via DNS-over-HTTPS, hardcoded IPs, or Private DNS hostname (strict) mode. Strict Private DNS is incompatible with this DNS-only mode (use Automatic/Off).",
            12f, R.color.text_secondary
        ).apply { setPadding(0, dp(16), 0, 0) })

        return ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(getColor(R.color.bg))
            addView(root)
        }
    }

    private fun buildLiveLog(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        root.addView(monoLabel("REAL-TIME DNS ACTIVITY", 12f, R.color.text_secondary).apply { letterSpacing = 0.12f; setPadding(0,0,0,dp(10)) })
        root.addView(bodyText("Recent DNS lookups handled by Protect on this device.", 14f, R.color.text_secondary).apply { setPadding(0,0,0,dp(16)) })
        root.addView(divider())
        root.addView(monoLabel(getString(R.string.recent_activity).uppercase(), 12f, R.color.text_secondary).apply { setPadding(0, dp(16), 0, dp(10)); letterSpacing = 0.12f })
        events = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(getColor(R.color.text_primary))
            setLineSpacing(0f, 1.3f)
            text = getString(R.string.no_activity)
        }
        root.addView(events)
        val reset = secondaryButton(getString(R.string.reset_counters)) { Stats.reset(); render() }.apply { setPadding(dp(16), 0, dp(16), 0) }
        root.addView(reset, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { topMargin = dp(20) })
        return ScrollView(this).apply { isFillViewport = true; setBackgroundColor(getColor(R.color.bg)); addView(root) }
    }

    private fun buildApps(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        // Dashboard (MVP): status/counts/top/last event — placed below the top app bar.
        root.addView(monoLabel("DASHBOARD", 12f, R.color.text_secondary).apply { letterSpacing = 0.12f; setPadding(0,0,0,dp(10)) })
        appsDashCounts = bodyText("", 16f, R.color.text_primary)
        root.addView(appsDashCounts)
        appsDashTop = bodyText("", 13f, R.color.text_secondary).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(appsDashTop)
        appsDashLast = bodyText("", 12f, R.color.text_secondary).apply { setPadding(0, dp(8), 0, dp(16)) }
        root.addView(appsDashLast)

        root.addView(divider())
        root.addView(monoLabel("PER-APP PROTECTION", 12f, R.color.text_secondary).apply { letterSpacing = 0.12f; setPadding(0,dp(16),0,dp(10)) })
        root.addView(bodyText("Turn off to bypass Protect for an app. Bypassed apps leave the VPN tunnel and are not DNS-filtered. Changes apply by restarting protection.", 14f, R.color.text_secondary).apply { setPadding(0,0,0,dp(16)) })
        appsCountLabel = monoLabel("", 11f, R.color.text_secondary).apply { letterSpacing = 0.10f; setPadding(0,0,0,dp(10)) }
        root.addView(appsCountLabel)
        root.addView(divider())
        appsListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(appsListContainer)
        return ScrollView(this).apply { isFillViewport = true; setBackgroundColor(getColor(R.color.bg)); addView(root) }
    }

    private fun refreshAppsList() {
        if (!::appsListContainer.isInitialized) return
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .sortedBy { (pm.getApplicationLabel(it) ?: it.packageName).toString().lowercase() }
            .take(120)
        appsListContainer.removeAllViews()
        var protectedCount = 0
        for (app in apps) {
            val pkg = app.packageName
            val name = pm.getApplicationLabel(app).toString()
            val bypassed = RulesStore.isAppBypassed(this, pkg)
            val protecting = !bypassed
            if (protecting) protectedCount++
            val blocked = Stats.topBlockedApps(200).firstOrNull { it.first == pkg }?.second ?: 0L

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(14), 0, dp(14))
            }
            val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(TextView(this).apply {
                text = name
                textSize = 16f
                setTextColor(getColor(R.color.text_primary))
                typeface = Typeface.SANS_SERIF
            })
            val meta = if (blocked > 0) "${blocked} BLOCKED · ${pkg}" else pkg
            textCol.addView(TextView(this).apply {
                text = meta.uppercase()
                textSize = 10f
                typeface = Typeface.MONOSPACE
                letterSpacing = 0.08f
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, dp(4), 0, 0)
            })
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })

            val sw = Switch(this).apply {
                isChecked = protecting
                contentDescription = "Protect $name"
                applySwitchTint(this)
                setOnCheckedChangeListener { _, isChecked ->
                    val wasBypassed = RulesStore.isAppBypassed(this@MainActivity, pkg)
                    val shouldBypass = !isChecked
                    if (wasBypassed == shouldBypass) return@setOnCheckedChangeListener
                    if (shouldBypass) RulesStore.addBypassApp(this@MainActivity, pkg) else RulesStore.removeBypassApp(this@MainActivity, pkg)
                    val newProtected = (0 until appsListContainer.childCount).count { i ->
                        val child = appsListContainer.getChildAt(i) as? LinearLayout
                        val s = child?.getChildAt(1) as? Switch
                        s?.isChecked == true
                    }
                    appsCountLabel.text = "$newProtected OF ${apps.size} PROTECTED"
                    if (Stats.running) {
                        val action = if (shouldBypass) "Bypassed" else "Protected"
                        val restarted = restartVpnForRuleChange()
                        Stats.lastError = if (restarted) {
                            "$action $name. Restarted protection to apply."
                        } else {
                            "$action $name. Restart protection to apply."
                        }
                        render()
                    }
                }
            }
            row.addView(sw, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            appsListContainer.addView(row)
            appsListContainer.addView(View(this).apply {
                setBackgroundColor(getColor(R.color.outline_variant))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
        }
        appsCountLabel.text = "$protectedCount OF ${apps.size} PROTECTED"
    }

    private fun buildBottomNav(): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(getColor(R.color.bg))
            setPadding(dp(8), dp(10), dp(8), dp(10))
            weightSum = 3f
        }
        navHome = navItem("SHIELD", Tab.HOME)
        navLive = navItem("LIVE LOG", Tab.LIVE)
        navApps = navItem("APPS", Tab.APPS)
        nav.addView(navHome, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        nav.addView(navLive, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        nav.addView(navApps, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return nav
    }

    private fun navItem(label: String, tab: Tab): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        typeface = Typeface.MONOSPACE
        textSize = 11f
        letterSpacing = 0.10f
        setPadding(dp(8), dp(12), dp(8), dp(12))
        setOnClickListener { showTab(tab) }
    }

    private fun showTab(tab: Tab) {
        homeSection.visibility = if (tab == Tab.HOME) View.VISIBLE else View.GONE
        liveLogSection.visibility = if (tab == Tab.LIVE) View.VISIBLE else View.GONE
        appsSection.visibility = if (tab == Tab.APPS) View.VISIBLE else View.GONE
        styleNav(navHome, tab == Tab.HOME)
        styleNav(navLive, tab == Tab.LIVE)
        styleNav(navApps, tab == Tab.APPS)
        if (tab == Tab.APPS) refreshAppsList()
        if (tab != Tab.HOME) closeSidebar()
    }

    private fun styleNav(view: TextView, active: Boolean) {
        view.setTextColor(getColor(if (active) R.color.text_primary else R.color.text_secondary))
        view.paint.isUnderlineText = active
    }

    private fun applySwitchTint(sw: Switch) {
        sw.thumbTintList = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(getColor(R.color.text_primary), getColor(R.color.text_secondary))
        )
        sw.trackTintList = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(getColor(R.color.outline), getColor(R.color.outline_variant))
        )
    }

    private fun divider(topMarginDp: Int = 0): View = View(this).apply {
        setBackgroundColor(getColor(R.color.outline_variant))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(topMarginDp) }
    }

    private fun monoLabel(textValue: String, sizeSp: Float, colorRes: Int): TextView = TextView(this).apply {
        text = textValue
        textSize = sizeSp
        typeface = Typeface.MONOSPACE
        setTextColor(getColor(colorRes))
    }

    private fun bodyText(textValue: String, sizeSp: Float, colorRes: Int): TextView = TextView(this).apply {
        text = textValue
        textSize = sizeSp
        typeface = Typeface.SANS_SERIF
        setTextColor(getColor(colorRes))
    }

    private fun primaryPill(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label.uppercase()
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.12f
        textSize = 12f
        isAllCaps = true
        setTextColor(getColor(R.color.primary))
        background = getDrawable(R.drawable.bg_pill_primary)
        backgroundTintList = null
        setPadding(dp(20), 0, dp(20), 0)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun secondaryButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label.uppercase()
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.08f
        textSize = 10f
        isAllCaps = true
        setTextColor(getColor(R.color.text_primary))
        background = getDrawable(R.drawable.bg_button_secondary)
        backgroundTintList = null
        setPadding(dp(10), 0, dp(10), 0)
        minWidth = 0
        minimumWidth = 0
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun onPrimaryAction() {
        when {
            !Stats.running -> enableProtection()
            Stats.isPaused() -> resumeProtection()
            else -> pauseProtection(60)
        }
    }

    private fun restartVpnForRuleChange(): Boolean {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) return false
        val intent = Intent(this, ProtectVpnService::class.java).setAction(ProtectVpnService.ACTION_RESTART)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        return true
    }

    private fun enableProtection() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_DISCLOSURE_ACCEPTED, false)) {
            maybeShowDisclosure(force = true)
            return
        }
        val conflict = detectVpnConflict()
        if (conflict != null) {
            Stats.lastError = conflict
            render()
            android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
                .setTitle("VPN conflict")
                .setMessage(conflict)
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            startActivityForResult(prepareIntent, REQUEST_VPN)
        } else {
            startVpn()
        }
    }

    private fun detectVpnConflict(): String? {
        if (Stats.running) return null
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return null
        val activeVpn = try {
            cm.allNetworks.any { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@any false
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
            }
        } catch (_: Exception) {
            false
        }
        return if (activeVpn) {
            "Another VPN is active. Android allows only one VPN at a time. Disconnect the other VPN, then enable Protect."
        } else null
    }

    private fun maybeShowDisclosure(force: Boolean = false) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!force && prefs.getBoolean(KEY_DISCLOSURE_ACCEPTED, false)) return
        val message = getString(R.string.disclosure_message)

        val root = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            addView(TextView(this@MainActivity).apply {
                text = message
                setPadding(dp(24), dp(20), dp(24), dp(8))
                textSize = 14f
                setTextColor(getColor(R.color.text_primary))
                typeface = Typeface.SANS_SERIF
            })
        }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle(getString(R.string.disclosure_title))
            .setView(root)
            .setCancelable(!force)
            .setNegativeButton(getString(R.string.disclosure_decline)) { d, _ -> d.dismiss() }
            .setPositiveButton(getString(R.string.disclosure_accept)) { d, _ ->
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
        val blockedCount = Stats.blocked.get()
        heroCount.text = "$blockedCount BLOCKED"
        status.text = when {
            !running -> getString(R.string.status_off).uppercase()
            paused -> getString(R.string.status_paused).uppercase()
            else -> getString(R.string.status_on).uppercase()
        }
        status.setTextColor(getColor(when {
            !running -> R.color.status_off
            paused -> R.color.status_paused
            else -> R.color.status_on
        }))
        rules.text = "Blocklist: ${Stats.rules} domains · allow ${TrackerMatcher.lastAllowCount} FCM/platform exceptions"
        counts.text = "Blocked $blockedCount   ·   Allowed ${Stats.allowed.get()}"

        val message = Stats.lastError
        if (message.isNullOrBlank()) {
            error.visibility = View.GONE
        } else {
            error.visibility = View.VISIBLE
            error.text = message
        }

        val top = Stats.topBlockedApps(5)
        val topText = if (top.isEmpty()) "" else {
            "\n\nTOP BLOCKED APPS\n" + top.joinToString("\n") { (pkg, n) -> "  $n  ${pkg.substringAfterLast('.')}" }
        }
        val lines = Stats.snapshot()
        events.text = if (lines.isEmpty()) {
            getString(R.string.no_activity) + topText
        } else {
            lines.joinToString("\n") + topText
        }

        if (::appsDashCounts.isInitialized) {
            val state = when { paused -> "PAUSED"; running -> "ON"; else -> "OFF" }
            appsDashCounts.text = "$state · Blocked $blockedCount · Allowed ${Stats.allowed.get()}"
            val top3 = Stats.topBlockedApps(3)
            appsDashTop.text = if (top3.isEmpty()) {
                "Top blocked apps: none yet"
            } else {
                val names = top3.joinToString("  ") { (pkg, n) -> "${appLabel(pkg)} ($n)" }
                "Top blocked apps: $names"
            }
            appsDashLast.text = "Last event: ${lines.firstOrNull() ?: "none"}"
        }

        val primaryLabel = when {
            !running -> getString(R.string.enable_protection)
            paused -> getString(R.string.resume)
            else -> getString(R.string.pause_1h)
        }.uppercase()
        primaryButton.text = primaryLabel
        primaryButton.alpha = 1.0f
    }

    private fun appLabel(pkg: String): String = try {
        val pm = packageManager
        val ai = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(ai).toString()
    } catch (_: Exception) {
        pkg.substringAfterLast('.')
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    private fun showRulesDialog() {
        val allow = RulesStore.allowDomains(this).sorted()
        val block = RulesStore.blockDomains(this).sorted()
        val bypass = RulesStore.bypassedApps(this).sorted()
        val msg = buildString {
            append("Allowed domains (user):\n")
            append(if (allow.isEmpty()) "(none)" else allow.joinToString("\n"))
            append("\n\nBlocked domains (user):\n")
            append(if (block.isEmpty()) "(none)" else block.joinToString("\n"))
            append("\n\nBypassed apps:\n")
            append(if (bypass.isEmpty()) "(none)" else bypass.joinToString("\n"))
            append("\n\nBundled blocklist: ${Stats.rules} domains; built-in allowlist: ${TrackerMatcher.lastAllowCount}")
            append("\n\nUser block wins over the bundled list and built-in allowlist. Add an apex domain (example.com) to block it and all subdomains. User allow wins over user block.")
        }
        val root = ScrollView(this).apply { setBackgroundColor(getColor(R.color.bg)); addView(TextView(this@MainActivity).apply { text = msg; setPadding(dp(20), dp(16), dp(20), dp(8)); textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(getColor(R.color.text_primary)) }) }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Rules / allowlist / blocklist")
            .setView(root)
            .setNeutralButton("Manage rules") { _, _ -> showManageRulesMenu() }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showManageRulesMenu() {
        val items = arrayOf(
            "Manage allowlist",
            "Manage blocklist",
            "Import JSON rules",
            "Export JSON rules",
        )
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Manage rules")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showAllowlistManager()
                    1 -> showBlocklistManager()
                    2 -> promptImportRules()
                    3 -> exportRules()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAllowlistManager() {
        val allow = RulesStore.allowDomains(this).sorted()
        val options = mutableListOf("Add allowed domain…")
        options.addAll(allow.map { "Remove: $it" })
        val items = options.toTypedArray()
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Manage allowlist")
            .setItems(items) { _, which ->
                if (which == 0) {
                    promptAddAllowedDomain()
                } else {
                    val domain = allow[which - 1]
                    RulesStore.removeAllowDomain(this, domain)
                    Stats.lastError = "Removed allow rule for $domain (blocking re-enabled for new lookups)."
                    render()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showBlocklistManager() {
        val block = RulesStore.blockDomains(this).sorted()
        val options = mutableListOf("Add blocked domain…")
        options.addAll(block.map { "Remove: $it" })
        val items = options.toTypedArray()
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Manage blocklist")
            .setItems(items) { _, which ->
                if (which == 0) {
                    promptAddBlockedDomain()
                } else {
                    val domain = block[which - 1]
                    RulesStore.removeBlockDomain(this, domain)
                    Stats.lastError = "Removed user block for $domain (bundled list applies again)."
                    render()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun promptAddAllowedDomain() {
        val input = android.widget.EditText(this).apply {
            hint = "example.com"
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Allow domain")
            .setMessage("Allows this domain and its subdomains, overriding the blocklist. Your allow rule wins over your block rule.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Allow") { _, _ ->
                val d = normalizeDomainInput(input.text.toString())
                if (d.isEmpty()) return@setPositiveButton
                RulesStore.removeBlockDomain(this, d)
                RulesStore.addAllowDomain(this, d)
                Stats.lastError = "Allowed $d (applies to new lookups)."
                render()
            }
            .show()
    }

    private fun promptAddBlockedDomain() {
        val input = android.widget.EditText(this).apply {
            hint = "example.com"
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Block domain")
            .setMessage("Blocks this domain and all subdomains on this device. Use the site apex (example.com) to cover www and other subdomains. Your block rule wins over the bundled list and built-in allowlist.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Block") { _, _ ->
                val d = normalizeDomainInput(input.text.toString())
                if (d.isEmpty()) return@setPositiveButton
                RulesStore.removeAllowDomain(this, d)
                RulesStore.addBlockDomain(this, d)
                Stats.lastError = "Blocked $d and its subdomains (applies to new lookups)."
                render()
            }
            .show()
    }

    private fun normalizeDomainInput(raw: String): String {
        var h = raw.trim().lowercase()
        h = h.substringAfter("://", h)
        h = h.substringBefore('/').substringBefore('?').substringBefore('#')
        h = h.substringBefore(':')
        return h.trim().trimEnd('.').removePrefix("*.").removePrefix(".")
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
        val input = android.widget.EditText(this).apply { hint = "Paste JSON export here"; setTextColor(getColor(R.color.text_primary)); setHintTextColor(getColor(R.color.text_secondary)) }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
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
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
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

    private fun checkBlocklistUpdate() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val current = UpdateScheduler.manifestUrl(this)
        val input = android.widget.EditText(this).apply {
            hint = "https://.../manifest.json"
            setText(current)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        val auto = android.widget.CheckBox(this).apply {
            text = "Auto-check daily (signed manifest only; no telemetry)"
            isChecked = prefs.getBoolean(UpdateScheduler.KEY_AUTO_UPDATE, false)
            setTextColor(getColor(R.color.text_primary))
        }
        val statusBl = BlocklistUpdater.status(this)
        val msg = "Current: ${statusBl.version} (${statusBl.source})\nLast check: ${if (statusBl.lastCheck == 0L) "never" else java.util.Date(statusBl.lastCheck)}\nLast error: ${statusBl.lastError ?: "none"}\n\nEnter signed manifest URL:"
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
            setBackgroundColor(getColor(R.color.bg))
            addView(TextView(this@MainActivity).apply { text = msg; textSize = 12f; setTextColor(getColor(R.color.text_secondary)); typeface = Typeface.MONOSPACE })
            addView(input)
            addView(auto)
        }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog))
            .setTitle("Blocklist update")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Check & apply") { _, _ ->
                val url = input.text.toString().trim()
                prefs.edit()
                    .putString(KEY_UPDATE_MANIFEST_URL, url)
                    .putBoolean(UpdateScheduler.KEY_AUTO_UPDATE, auto.isChecked)
                    .apply()
                UpdateScheduler.schedule(this)
                if (!url.startsWith("https://")) {
                    Stats.lastError = "Manifest URL must be HTTPS."; render(); return@setPositiveButton
                }
                Stats.lastError = "Checking for blocklist update..."
                render()
                Thread {
                    val result = BlocklistUpdater.checkAndApply(this, url)
                    runOnUiThread {
                        Stats.lastError = result.fold(onSuccess = { it }, onFailure = { "Update failed: ${it.message}" })
                        render()
                    }
                }.start()
            }
            .show()
    }

    private fun showLicencesDialog() {
        val body = """
Protect is open-source (GPL-3.0). No account, no telemetry, no remote VPN.

Blocklist data sources (bundled catalog):
- DuckDuckGo Tracker Radar / tracker-blocklists (CC BY-NC-SA 4.0) — domain ownership/categories.
- Exodus Privacy ETIP signatures (ODbL 1.0) — tracker SDK signatures.
- Local allowlist includes FCM/platform exceptions required for push delivery.

This build uses a local DNS-only VPN (VpnService). It does not inspect or decrypt HTTPS content.

Third-party Android/Gradle build tools are used under their respective licenses.
""".trimIndent()
        val root = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            addView(TextView(this@MainActivity).apply {
                this.text = body
                setPadding(dp(20), dp(16), dp(20), dp(16))
                textSize = 13f
                setTextColor(getColor(R.color.text_primary))
                setTextIsSelectable(true)
                typeface = Typeface.SANS_SERIF
            })
        }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog)).setTitle("Licences & attribution").setView(root).setPositiveButton("Close", null).show()
    }

    private fun showPrivacyDialog() {
        val statusBl = BlocklistUpdater.status(this)
        val body = """
Privacy
- Protect runs locally on your device. No account, no analytics, no telemetry.
- DNS queries handled by the local VPN are used only to decide block/allow and show local counters.
- Recent activity/counters are stored locally on-device (prototype JSON file) and can be reset.
- Rules/allowlist/bypass settings are stored locally on-device.
- Network access is used for DNS forwarding and only when you manually check a signed blocklist update.

Blocklist status
- Version: ${statusBl.version}
- Source: ${statusBl.source}
- Last check: ${if (statusBl.lastCheck == 0L) "never" else java.util.Date(statusBl.lastCheck)}
- Last error: ${statusBl.lastError ?: "none"}

Limitations
- DNS-only mode cannot see/block trackers using hardcoded IPs or app-internal DoH.
- Strict Private DNS (hostname mode) is incompatible with this DNS-only mode.
""".trimIndent()
        val root = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            addView(TextView(this@MainActivity).apply {
                this.text = body
                setPadding(dp(20), dp(16), dp(20), dp(16))
                textSize = 13f
                setTextColor(getColor(R.color.text_primary))
                setTextIsSelectable(true)
                typeface = Typeface.SANS_SERIF
            })
        }
        android.app.AlertDialog.Builder(android.view.ContextThemeWrapper(this, R.style.ProtectDialog)).setTitle("Privacy").setView(root).setPositiveButton("Close", null).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun isDarkThemeEnabled(): Boolean {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        return when (prefs.getString(KEY_THEME_MODE, THEME_DARK)) {
            THEME_LIGHT -> false
            else -> true
        }
    }

    private fun setDarkTheme(enabled: Boolean) {
        val mode = if (enabled) THEME_DARK else THEME_LIGHT
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_THEME_MODE, mode).apply()
        recreate()
    }

    private enum class Tab { HOME, LIVE, APPS }

    companion object {
        private const val REQUEST_VPN = 1
        private const val PREFS = "protect_prefs"
        private const val KEY_DISCLOSURE_ACCEPTED = "disclosure_accepted_v1"
        private const val KEY_ENABLED = "protection_enabled"
        private const val KEY_UPDATE_MANIFEST_URL = "blocklist_manifest_url"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val THEME_DARK = "dark"
        private const val THEME_LIGHT = "light"
        const val EXTRA_AUTO_START = "auto_start"
    }
}
