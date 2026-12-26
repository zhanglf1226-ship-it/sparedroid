package io.github.tonieeie.sparedroid

/**
 * Offline contract for a future notification adapter. The token is an in-process
 * callback instance, never a reusable notification key or a display name.
 * No permission, PendingIntent execution, routing table lookup or send API.
 */
internal class OwnerNotice {
    class Token internal constructor()
    private var current: Token? = null
    private var route: OwnerIdentity.Route? = null
    private var received = 0L

    @Synchronized fun invalidate() {
        current = null
        route = null
    }

    @Synchronized fun posted(pkg: String, creator: String?, sameUser: Boolean,
                            summary: Boolean, evidence: OwnerIdentity.Route?, now: Long): Token? {
        invalidate()
        if (pkg != "com.tencent.mm" || creator != pkg || !sameUser || summary ||
            evidence?.valid() != true || now < 0) return null
        received = now
        route = evidence
        return Token().also { current = it }
    }

    // A match only correlates two observations, never authorizes delivery.
    @Synchronized fun correlate(token: Token, live: OwnerIdentity.Route?, now: Long): Boolean {
        val expected = route
        val same = current === token
        invalidate()
        return same && expected != null && now - received in 0L..10000L &&
            live != null && live.valid() && expected.account == live.account &&
            expected.task == live.task && expected.operation == live.operation &&
            expected.conversation == live.conversation && expected.generation == live.generation
    }
}
