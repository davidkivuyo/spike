package app.protect.spike

import android.content.Context
import android.util.Log

/**
 * Suffix matcher for tracker hostnames.
 *
 * `ads.example.tracker.com` is checked as:
 *   ads.example.tracker.com -> example.tracker.com -> tracker.com
 *
 * The allowlist is checked first and wins over a blocked parent. This is
 * required for platform infrastructure such as `mtalk.google.com` (FCM push),
 * which lives under the broadly-listed `google.com` tracking domain.
 *
 * The real app adds the Public Suffix List, first-party owner comparison,
 * per-app exceptions and user overrides. The spike keeps only the core suffix
 * walk.
 */
class TrackerMatcher private constructor(
    private val blocked: Set<String>,
    private val allow: Set<String> = emptySet(),
) {

    fun isBlocked(host: String): Boolean {
        val normalized = host.lowercase().trim().trimEnd('.')
        if (normalized.isEmpty()) return false

        // Allowlist first: a specific allow entry must override a blocked parent.
        var candidate = normalized
        while (true) {
            if (candidate in allow) return false
            val dot = candidate.indexOf('.')
            if (dot < 0) break
            candidate = candidate.substring(dot + 1)
        }

        candidate = normalized
        while (true) {
            if (candidate in blocked) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    val size: Int get() = blocked.size
    val allowSize: Int get() = allow.size

    companion object {
        @Volatile var lastAllowCount: Int = 0
            private set
        private const val TAG = "TrackerMatcher"

        fun from(context: Context): TrackerMatcher {
            val domains = readDomainList(context, "blocklist.txt", 2048)
            val allow = readDomainList(context, "allowlist.txt", 32)
            lastAllowCount = allow.size
            Log.i(TAG, "Loaded ${domains.size} blocked domains, ${allow.size} allowlist exceptions")
            return TrackerMatcher(domains, allow)
        }

        private fun readDomainList(context: Context, asset: String, capacity: Int): Set<String> {
            val domains = HashSet<String>(capacity)
            try {
                context.assets.open(asset).bufferedReader().useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.substringBefore('#').trim()
                        if (line.isNotEmpty()) domains.add(line.lowercase())
                    }
                }
            } catch (_: Exception) {
                // Allowlist is optional in older builds.
            }
            return domains
        }
    }
}
