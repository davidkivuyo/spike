package app.protect.spike

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small local-only rule store backed by SharedPreferences.
 * Keeps MVP/Phase 2 hardening dependency-free (no Room/DataStore).
 */
object RulesStore {
    private const val PREFS = "protect_rules"
    private const val KEY_ALLOW_DOMAINS = "allow_domains"
    private const val KEY_BLOCK_DOMAINS = "block_domains"
    private const val KEY_BYPASS_APPS = "bypass_apps"

    data class Snapshot(val allow: Set<String>, val block: Set<String>, val bypass: Set<String>)

    @Volatile private var cache: Snapshot? = null

    fun snapshot(context: Context): Snapshot {
        val c = cache
        if (c != null) return c
        return synchronized(this) {
            cache ?: Snapshot(readSet(context, KEY_ALLOW_DOMAINS), readSet(context, KEY_BLOCK_DOMAINS), readSet(context, KEY_BYPASS_APPS)).also { cache = it }
        }
    }

    fun invalidate() { cache = null }

    fun allowDomains(context: Context): Set<String> = snapshot(context).allow
    fun blockDomains(context: Context): Set<String> = snapshot(context).block
    fun bypassedApps(context: Context): Set<String> = snapshot(context).bypass

    fun isDomainAllowed(context: Context, host: String): Boolean = norm(host) in allowDomains(context)
    fun isDomainBlocked(context: Context, host: String): Boolean = norm(host) in blockDomains(context)
    fun isAppBypassed(context: Context, packageName: String): Boolean = packageName in bypassedApps(context)

    fun addAllowDomain(context: Context, domain: String) { add(context, KEY_ALLOW_DOMAINS, norm(domain)); invalidate() }
    fun removeAllowDomain(context: Context, domain: String) { remove(context, KEY_ALLOW_DOMAINS, norm(domain)); invalidate() }

    fun addBlockDomain(context: Context, domain: String) { add(context, KEY_BLOCK_DOMAINS, norm(domain)); invalidate() }
    fun removeBlockDomain(context: Context, domain: String) { remove(context, KEY_BLOCK_DOMAINS, norm(domain)); invalidate() }

    fun addBypassApp(context: Context, pkg: String) { add(context, KEY_BYPASS_APPS, pkg.trim()); invalidate() }
    fun removeBypassApp(context: Context, pkg: String) { remove(context, KEY_BYPASS_APPS, pkg.trim()); invalidate() }

    fun exportJson(context: Context): String {
        val o = JSONObject()
        o.put("allowDomains", JSONArray(allowDomains(context).toList().sorted()))
        o.put("blockDomains", JSONArray(blockDomains(context).toList().sorted()))
        o.put("bypassedApps", JSONArray(bypassedApps(context).toList().sorted()))
        return o.toString(2)
    }

    fun importJson(context: Context, json: String): Result<Unit> = runCatching {
        val o = JSONObject(json)
        writeSet(context, KEY_ALLOW_DOMAINS, readArray(o, "allowDomains").map { norm(it) }.filter { it.isNotEmpty() }.toSet())
        writeSet(context, KEY_BLOCK_DOMAINS, readArray(o, "blockDomains").map { norm(it) }.filter { it.isNotEmpty() }.toSet())
        writeSet(context, KEY_BYPASS_APPS, readArray(o, "bypassedApps").map { it.trim() }.filter { it.isNotEmpty() }.toSet())
    }

    private fun readArray(o: JSONObject, key: String): List<String> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, null) }
    }

    private fun norm(host: String): String {
        var h = host.trim().lowercase()
        h = h.substringAfter("://", h)
        h = h.substringBefore('/').substringBefore('?').substringBefore('#')
        h = h.substringBefore(':')
        return h.trim().trimEnd('.').removePrefix("*.").removePrefix(".")
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readSet(context: Context, key: String): Set<String> =
        prefs(context).getStringSet(key, emptySet())?.toSet() ?: emptySet()

    private fun writeSet(context: Context, key: String, values: Set<String>) {
        prefs(context).edit().putStringSet(key, values.toSet()).apply()
    }

    private fun add(context: Context, key: String, value: String) {
        if (value.isBlank()) return
        val next = readSet(context, key).toMutableSet()
        next.add(value)
        writeSet(context, key, next)
    }

    private fun remove(context: Context, key: String, value: String) {
        val next = readSet(context, key).toMutableSet()
        next.remove(value)
        writeSet(context, key, next)
    }
}
