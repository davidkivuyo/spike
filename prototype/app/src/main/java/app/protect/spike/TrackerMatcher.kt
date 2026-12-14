package app.protect.spike

import android.content.Context
import android.util.Log

/**
 * Suffix matcher for tracker hostnames.
 *
 * Precedence (highest first):
 *  - user allow (domain)  -> allow
 *  - user block (domain)  -> block
 *  - built-in allowlist   -> allow (platform exceptions, e.g. FCM)
 *  - built-in blocklist   -> block (suffix walk)
 *  - default              -> allow
 */
class TrackerMatcher private constructor(
    private val blocked: Set<String>,
    private val allow: Set<String> = emptySet(),
) {

    fun isBlocked(host: String, userAllow: Set<String> = emptySet(), userBlock: Set<String> = emptySet()): Boolean {
        val normalized = host.lowercase().trim().trimEnd('.')
        if (normalized.isEmpty()) return false

        var candidate = normalized
        while (true) {
            if (candidate in userAllow) return false
            val dot = candidate.indexOf('.')
            if (dot < 0) break
            candidate = candidate.substring(dot + 1)
        }

        candidate = normalized
        while (true) {
            if (candidate in userBlock) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) break
            candidate = candidate.substring(dot + 1)
        }

        // Built-in allowlist first: a specific allow entry must override a blocked parent.
        candidate = normalized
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

        private fun readDomainList(context: Context, name: String, capacity: Int): Set<String> {
            val domains = HashSet<String>(capacity)
            val local = java.io.File(context.filesDir, name)
            try {
                val reader = if (local.exists()) local.bufferedReader() else context.assets.open(name).bufferedReader()
                reader.useLines { lines ->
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
