package io.github.tonieeie.sparedroid.routeprobe

// No field here authorizes a send. Only counters are serialized.
internal class Counts {
    private val totals = sortedMapOf<String,Int>()
    private val seen = mutableSetOf<String>()
    private val prior = mutableMapOf<Pair<String,String>,String>()
    private val conflicts = mutableSetOf<Pair<String,String>>()
    fun add(name: String) { totals[name] = (totals[name] ?: 0) + 1 }
    fun count(name: String) = totals[name] ?: 0
    fun summary() = totals.entries.joinToString(" ") { "${it.key}=${it.value}" }
    fun clear() { seen.clear(); prior.clear(); conflicts.clear() }
    private fun compare(kind: String, a: String, b: String) {
        val key = kind to a
        val old = prior.putIfAbsent(key,b) ?: return
        if (old != b) conflicts.add(key)
        add(kind + if (key in conflicts) "_conflict" else "_repeat")
    }
    fun record(event: String, group: Any?, creator: Boolean, self: String?, sender: String?,
               shortcut: String?, ranked: String?, channel: String?, locus: String?,
               replies: Int, images: Boolean, files: Boolean) {
        add("events")
        val fresh = seen.add(event)
        add(if (fresh) "new_key" else "update")
        add(when (group) { true -> "group"; false -> "group_flag_false"; else -> "unknown" })
        if (creator) add("creator")
        if (replies==1) add("one_reply") else if (replies>1) add("ambiguous_reply")
        if (images) add("image_input")
        if (files) add("doc_input")
        val routes = listOf("shortcut" to shortcut,"ranked" to ranked,
                            "channel" to channel,"locus" to locus)
        for ((name,id) in routes + listOf("self" to self,"sender" to sender))
            if (!id.isNullOrBlank()) add(name)
        if (!shortcut.isNullOrBlank() && !ranked.isNullOrBlank() && shortcut!=ranked) {
            add("shortcut_conflict")
            return
        }
        for ((name,id) in routes) {
            if (id.isNullOrBlank()) continue
            compare(name+"_kind",id,when(group){true->"g";false->"p";else->"u"})
            if (group != false || !creator || self.isNullOrBlank() || sender.isNullOrBlank()
                || self==sender) continue
            val pair = self.length.toString()+":"+self+sender
            add(name+"_complete")
            compare(name+"_route",id,pair)
            compare(name+"_pair",pair,id)
            if (fresh && replies==1) add(name+"_reply_candidate")
        }
    }
}
