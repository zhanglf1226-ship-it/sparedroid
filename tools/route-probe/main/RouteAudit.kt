package io.github.tonieeie.sparedroid.routeprobe

/** Anonymous observations only. No button, raw identifier or authorization is stored. */
internal class RouteAudit(private val stats: Counts) {
    private val active = mutableSetOf<String>()
    private val seen = mutableSetOf<String>()
    private val scopes = mutableMapOf<Pair<String, String>, String>()
    private val collisions = mutableSetOf<Pair<String, String>>()
    private val seenEvents = mutableMapOf<String, String>()
    private val batch = mutableMapOf<String, String>()

    fun clear() {
        active.clear()
        seen.clear()
        scopes.clear()
        collisions.clear()
        seenEvents.clear()
        batch.clear()
    }

    fun removed(event: String) {
        if (active.remove(event)) stats.add("observed_removal")
    }

    private fun overlap(kind: String, id: String, pair: String): Boolean {
        val key = kind to id
        val previous = scopes.putIfAbsent(key, pair)
        if (previous != null && previous != pair) collisions.add(key)
        if (key in collisions) {
            stats.add(kind + "_collision")
            return true
        }
        return false
    }

    fun observe(
        event: String, scope: String, group: Any?, self: String?, peer: String?,
        shortcut: String?, ranked: String?, conversation: Boolean,
        freeActions: Int, inputCount: Int, creator: Boolean, semantic: Boolean,
        immutable: Boolean, auth: Boolean, actionBucket: String?
    ) {
        val fresh = seen.add(event)
        if (active.add(event) && !fresh) stats.add("key_reappeared")
        if (freeActions == 0) stats.add("no_text_action")
        if (freeActions > 1 || inputCount > 1) stats.add("multiple_inputs_or_actions")
        if (freeActions == 1) {
            if (!creator) stats.add("creator_unverified")
            if (!semantic) stats.add("not_semantic_reply")
            if (immutable) stats.add("immutable_action")
            if (auth) stats.add("requires_unlock")
        }
        val action = freeActions == 1 && inputCount == 1 && creator && semantic &&
            !immutable && !auth && actionBucket != null
        if (action) stats.add("text_shape")
        if (group != false || self.isNullOrBlank() || peer.isNullOrBlank() || self == peer ||
            shortcut.isNullOrBlank() || ranked != shortcut || !conversation) {
            stats.add("missing_or_inconsistent_fields")
            // A group or unknown update must not silently restore an earlier association.
            if (!shortcut.isNullOrBlank()) overlap("shortcut_scope", "$scope:$shortcut", "unknown")
            if (!ranked.isNullOrBlank() && ranked != shortcut)
                overlap("shortcut_scope", "$scope:$ranked", "unknown")
            if (actionBucket != null) overlap("action_bucket", actionBucket, "unknown")
            overlap("event_scope", event, "unknown")
            return
        }
        val pair = "$scope:$self:$peer"
        val route = "$scope:$shortcut"
        val binding = "$pair:$shortcut"
        val conflicts = listOf(
            overlap("shortcut_scope", route, pair),
            overlap("peer_scope", pair, route),
            overlap("event_scope", event, binding),
            actionBucket != null && overlap("action_bucket", actionBucket, binding)
        )
        if (conflicts.any { it }) return
        stats.add("joint_fields")
        if (!action) return
        val previous = seenEvents.put(event, checkNotNull(actionBucket))
        if (previous != null && previous != actionBucket) stats.add("action_changed")
        if (!fresh) return
        stats.add("joint_fresh")
        val first = batch.putIfAbsent(binding, event)
        if (first != null && first != event) stats.add("repeat_across_keys")
    }
}
