package app.protect.spike

import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide, in-memory counters for the spike.
 *
 * A production app would persist this in Room and expose it as a Flow. The spike
 * deliberately keeps it tiny so the VPN core stays easy to audit.
 */
object Stats {
    val blocked = AtomicLong()
    val allowed = AtomicLong()

    @Volatile
    var running: Boolean = false

    @Volatile
    var lastError: String? = null

    @Volatile
    var rules: Int = 0

    private val lock = Any()
    private val events = ArrayDeque<String>()

    fun record(domain: String, wasBlocked: Boolean) {
        if (wasBlocked) blocked.incrementAndGet() else allowed.incrementAndGet()
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        val line = "$stamp  ${if (wasBlocked) "BLOCK" else "allow"}  $domain"
        synchronized(lock) {
            events.addFirst(line)
            while (events.size > 25) events.removeLast()
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { events.toList() }

    fun reset() {
        blocked.set(0)
        allowed.set(0)
        synchronized(lock) { events.clear() }
    }
}
