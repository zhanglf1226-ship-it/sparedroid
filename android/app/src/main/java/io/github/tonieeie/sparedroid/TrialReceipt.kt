package io.github.tonieeie.sparedroid

/** Implemented only by the isolated, non-sending test application. */
internal interface TrialReceipt {
    val agentCheck: Boolean get() = false
    fun beginCheck()
    fun readCheck(): Boolean
    fun clearCheck()
}

internal class ReceiptChallenge(private val agent: Boolean = false) {
    val nonce = java.util.UUID.randomUUID().toString().replace("-", "")
    private var consumed = false

    fun accept(line: String): Boolean {
        if (consumed) return false
        consumed = true
        val fields = line.split(' ')
        if (agent) return fields.size == 6 && fields[0] == "qa21" &&
            fields[1] == nonce && fields[2].matches(Regex("task_[0-9a-f]{12}")) &&
            fields[3].matches(Regex("ctx_[0-9a-f]{12}")) &&
            runCatching { java.util.UUID.fromString(fields[4]).toString() == fields[4] }.getOrDefault(false) &&
            fields[5] == (37 * 23 + 19).toString()
        if (fields.size != 5 || fields[0] != "qa20" || fields[1] != nonce ||
            !fields[2].matches(Regex("task_[0-9a-f]{12}")) || fields[3] == fields[4]) return false
        return fields.drop(3).all { runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false) }
    }
}

/** Only the explicitly armed one-shot QA package implements this. */
internal interface FixedTrial : TrialReceipt {
    fun armOnce(): String
    fun matchNotice(body: CharSequence?): Boolean
    fun verifyInbound(root: android.view.accessibility.AccessibilityNodeInfo)
    fun stage(root: android.view.accessibility.AccessibilityNodeInfo)
    fun clickOnce(root: android.view.accessibility.AccessibilityNodeInfo): Boolean
    fun discard()
}
