package app.protect.spike

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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
        root.addView(monoLabel("PER-APP PROTECTION", 12f, R.color.text_secondary).apply { letterSpacing = 0.12f; setPadding(0,0,0,dp(10)) })
        root.addView(bodyText("Turn off to bypass Protect for an app. Bypassed apps are not filtered by local DNS blocking.", 14f, R.color.text_secondary).apply { setPadding(0,0,0,dp(16)) })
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
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) RulesStore.removeBypassApp(this@MainActivity, pkg) else RulesStore.addBypassApp(this@MainActivity, pkg)
                    // update counts without rebuilding whole list
                    val newProtected = (0 until appsListContainer.childCount).count { i ->
                        val child = appsListContainer.getChildAt(i) as? LinearLayout
                        val s = child?.getChildAt(1) as? Switch
                        s?.isChecked == true
                    }
                    appsCountLabel.text = "$newProtected OF ${apps.size} PROTECTED"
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
        view.setBackgroundColor(getColor(R.color.bg))
        // underline active with a bottom border effect via compound drawable not worth it; use prefix
        view.paint.isUnderlineText = active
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
