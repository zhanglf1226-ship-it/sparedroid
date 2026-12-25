package io.github.tonieeie.sparedroid

/** All times use elapsedRealtime. Never serialize observations or expose a data-class toString. */
internal object OwnerIdentity {
    // Repeated events from views in a single activity are not activity changes.
    // Never merge samples from different windows, packages or activity classes.
    fun sameSurface(window: Int, previous: String, current: Int, page: String, wechat: Boolean): Boolean {
        if (!wechat || window < 0 || current != window) return false
        return page == previous || page in setOf("android.widget.FrameLayout",
            "android.widget.LinearLayout", "android.widget.RelativeLayout",
            "android.view.View", "android.view.ViewGroup", "android.widget.TextView",
            "android.widget.ListView", "android.widget.ScrollView")
    }

    private val value = Regex("[A-Za-z][A-Za-z0-9_-]{5,31}")
    private val label = Regex("""(?i)(微信号|微信ID|WeChat ID|ID)\s*[:：]?""")
    private val prefix = Regex("""(?i)(微信号|微信ID|WeChat ID|ID)\s*[:：].*""")
    private val inline = Regex("""(?i)(微信号|微信ID|WeChat ID|ID)\s*[:：]\s*(\S+)""")
    class Field(val text: String, val left: Int, val right: Int, val y: Int)

    fun issue(fields: List<Field>): String = when (fields.count { label.matches(it.text) || prefix.matches(it.text) }) {
        0 -> "D1 找不到 ID 标签"
        1 -> "D2 ID 行不唯一或格式不符"
        else -> "D3 多个 ID 标签"
    }

    fun extract(fields: List<Field>): String? {
        val row = fields.singleOrNull { label.matches(it.text) || prefix.matches(it.text) } ?: return null
        val adjacent = fields.filter { it !== row && it.left >= row.right && kotlin.math.abs(it.y - row.y) < 22 }
        val embedded = inline.matchEntire(row.text)
        if (embedded == null && !label.matches(row.text)) return null
        val id = if (embedded != null) {
            if (adjacent.isNotEmpty()) return null
            embedded.groupValues[2]
        } else adjacent.singleOrNull()?.text ?: return null
        return id.takeIf(value::matches)
    }

    class Observation private constructor(val id: String, val start: Long, val end: Long) {
        class Reader(private val window: Int) {
            private var first = -1L
            private var last = -1L
            private var expected: String? = null
            private var count = 0
            var rejected = false
                private set

            fun sample(current: Int, id: String?, now: Long): Observation? {
                if (rejected || count >= 3 || window < 0 || current != window || now < 0 ||
                    id == null || !value.matches(id) ||
                    count > 0 && (id != expected || now - last !in 200L..1500L)) {
                    rejected = true
                    return null
                }
                if (count == 0) { first = now; expected = id }
                last = now
                return if (++count == 3) Observation(id, first, last) else null
            }
        }
    }

    /** One exact candidate, one foreground decision. A failure consumes the attempt. */
    class Confirmation(private var selected: Observation?) {
        @Synchronized fun decide(current: Observation?, now: Long, focused: Boolean,
                                 empty: () -> Boolean, persist: (String) -> Unit): Boolean {
            val expected = selected ?: return false
            selected = null
            if (!focused || current !== expected || now - expected.end !in 0L..30000L || !empty()) return false
            persist(expected.id)
            return true
        }
    }

    /** Offline contract only. A future trusted local adapter must establish these facts
     * independently of command JSON, display names and notification defaults. */
    class Route(val account: String, val task: String, val operation: String,
                val conversation: String, val privateChat: Boolean?, val uniqueOwner: Boolean,
                val generation: Long) {
        fun valid() = privateChat == true && uniqueOwner && generation >= 0 &&
            listOf(account, task, operation, conversation).all { it.isNotBlank() }
    }

    class Recheck(private val matches: (String) -> Boolean) {
        private var pending: Route? = null
        private var started = -1L
        private var used = false

        @Synchronized fun begin(route: Route, seen: Observation, now: Long): Boolean {
            pending = null
            if (used) return false
            used = true
            if (!route.valid() || now - seen.end !in 0L..2000L || !matches(seen.id)) return false
            pending = route
            started = now
            return true
        }

        @Synchronized fun invalidate() { pending = null; used = true }

        // This result only measures consistency. It cannot authorize a send.
        @Synchronized fun consistent(route: Route, fresh: Observation, now: Long): Boolean {
            val original = pending ?: return false
            pending = null
            return route.valid() && original.account == route.account && original.task == route.task &&
                original.operation == route.operation && original.conversation == route.conversation &&
                original.generation == route.generation && fresh.start > started &&
                now - started in 1L..30000L && now - fresh.end in 0L..2000L && matches(fresh.id)
        }
    }
}
