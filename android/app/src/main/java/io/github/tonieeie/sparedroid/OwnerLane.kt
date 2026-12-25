package io.github.tonieeie.sparedroid

/**
 * Local-only, single-process exclusion. A caller must hold its own lease to
 * release it. Notification callbacks run on main, command execution off main.
 */
internal class OwnerLane(private val clock: () -> Long = { 0L }) {
    @Volatile private var holder: Any? = null
    private var started = 0L
    val active: Boolean
        @Synchronized get() {
            if (holder != null && clock() - started !in 0L until MAX_MS) holder = null
            return holder != null
        }

    @Synchronized fun owns(key: Any?) = key != null && active && holder === key

    @Synchronized fun acquire(key: Any, busy: () -> Boolean): Boolean {
        if (active) return false
        started = clock()
        holder = key
        if (!runCatching(busy).getOrDefault(true)) return true
        holder = null
        return false
    }

    @Synchronized fun release(key: Any) {
        if (holder === key) holder = null
    }

    /** Once claimed, even an exception or late duplicate cannot enter legacy routing. */
    fun consume(wechat: Boolean, local: () -> Unit, rejected: () -> Unit): Boolean {
        if (!wechat || !active) return false
        try {
            local()
        } catch (_: Exception) {
            rejected()
        }
        return true
    }

    companion object {
        const val MAX_MS = 240000L
        val local = OwnerLane { android.os.SystemClock.elapsedRealtime() }
    }
}
