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

    data class Event(val line: String, val packageName: String?)

    @Volatile
    var lastEventPackage: String? = null

    fun isPaused(): Boolean = pausedUntilMs > System.currentTimeMillis()

    fun pauseMinutes(minutes: Int) {
        pausedUntilMs = System.currentTimeMillis() + minutes * 60_000L
    }

    fun resume() {
        pausedUntilMs = 0L
    }

    fun record(domain: String, wasBlocked: Boolean, packageName: String? = null) {
        if (wasBlocked) blocked.incrementAndGet() else allowed.incrementAndGet()
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        val who = packageName?.substringAfterLast('.') ?: "app"
        val line = "$stamp  ${if (wasBlocked) "BLOCK" else "allow"}  $who  $domain"
        synchronized(lock) {
            events.addFirst(line)
            while (events.size > 60) events.removeLast()
            if (wasBlocked && packageName != null) {
                blockedByApp[packageName] = (blockedByApp[packageName] ?: 0L) + 1
            }
        }
        lastEventPackage = packageName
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
    }
}
