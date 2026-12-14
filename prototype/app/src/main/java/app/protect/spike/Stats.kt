package app.protect.spike

import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide, in-memory counters for the spike/Phase 1 MVP core.
 *
 * A production app would persist this in Room and expose it as a Flow. We keep
 * it small and auditable for now; persistence/export comes next.
 */
object Stats {
    val blocked = AtomicLong()
    val allowed = AtomicLong()

    @Volatile
    var running: Boolean = false

    @Volatile
    var pausedUntilMs: Long = 0L

    @Volatile
    var lastError: String? = null

    @Volatile
    var rules: Int = 0

    private val lock = Any()
    private val events = ArrayDeque<String>(64)
    private val blockedByApp = LinkedHashMap<String, Long>()
    @Volatile private var storeFile: java.io.File? = null
    @Volatile private var lastPersistMs: Long = 0L

    data class Event(val line: String, val packageName: String?)

    @Volatile
    var lastEventPackage: String? = null

    fun init(context: android.content.Context) {
        if (storeFile != null) return
        synchronized(lock) {
            if (storeFile != null) return
            storeFile = java.io.File(context.applicationContext.filesDir, "stats.json")
            loadLocked()
        }
    }

    fun isPaused(): Boolean = pausedUntilMs > System.currentTimeMillis()

    fun pauseMinutes(minutes: Int) {
        pausedUntilMs = System.currentTimeMillis() + minutes * 60_000L
        persistAsync()
    }

    fun resume() {
        pausedUntilMs = 0L
        persistAsync()
    }

    private val fmt = ThreadLocal.withInitial { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US) }

    fun record(domain: String, wasBlocked: Boolean, packageName: String? = null) {
        if (wasBlocked) blocked.incrementAndGet() else allowed.incrementAndGet()
        val stamp = fmt.get().format(java.util.Date())
        val who = packageName?.substringAfterLast('.') ?: "app"
        val line = "$stamp  ${if (wasBlocked) "BLOCK" else "allow"}  $who  $domain"
        val shouldPersist: Boolean
        synchronized(lock) {
            events.addFirst(line)
            while (events.size > 60) events.removeLast()
            if (wasBlocked && packageName != null) {
                blockedByApp[packageName] = (blockedByApp[packageName] ?: 0L) + 1
            }
            val now = System.currentTimeMillis()
            shouldPersist = now - lastPersistMs > 5000
            if (shouldPersist) lastPersistMs = now
        }
        lastEventPackage = packageName
        if (shouldPersist) persistAsync()
    }

    fun snapshot(): List<String> = synchronized(lock) { events.toList() }

    fun topBlockedApps(limit: Int = 8): List<Pair<String, Long>> = synchronized(lock) {
        blockedByApp.entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }
    }

    fun reset() {
        blocked.set(0)
        allowed.set(0)
        pausedUntilMs = 0L
        synchronized(lock) {
            events.clear()
            blockedByApp.clear()
        }
        persistAsync()
    }

    private fun persistAsync() {
        val f = storeFile ?: return
        val snap = synchronized(lock) {
            org.json.JSONObject().apply {
                put("blocked", blocked.get())
                put("allowed", allowed.get())
                put("pausedUntilMs", pausedUntilMs)
                put("events", org.json.JSONArray(events.toList()))
                val apps = org.json.JSONObject()
                for ((k, v) in blockedByApp) apps.put(k, v)
                put("blockedByApp", apps)
            }.toString()
        }
        try {
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(snap)
            if (!tmp.renameTo(f)) { f.writeText(snap); tmp.delete() }
        } catch (_: Exception) {}
    }

    private fun loadLocked() {
        val f = storeFile ?: return
        try {
            if (!f.exists()) return
            val o = org.json.JSONObject(f.readText())
            blocked.set(o.optLong("blocked", 0L))
            allowed.set(o.optLong("allowed", 0L))
            pausedUntilMs = o.optLong("pausedUntilMs", 0L)
            val arr = o.optJSONArray("events") ?: org.json.JSONArray()
            events.clear()
            for (i in 0 until arr.length()) {
                val line = arr.optString(i, null) ?: continue
                events.addLast(line)
            }
            val apps = o.optJSONObject("blockedByApp")
            blockedByApp.clear()
            if (apps != null) {
                val keys = apps.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    blockedByApp[k] = apps.optLong(k, 0L)
                }
            }
        } catch (_: Exception) {}
    }
}
