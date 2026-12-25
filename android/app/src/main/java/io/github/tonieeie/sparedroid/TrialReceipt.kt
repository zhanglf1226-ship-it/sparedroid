package io.github.tonieeie.sparedroid

/** Implemented only by the isolated, non-sending test application. */
internal interface TrialReceipt {
    fun beginCheck()
    fun readCheck(): Boolean
    fun clearCheck()
}

internal class ReceiptChallenge {
    val nonce = java.util.UUID.randomUUID().toString().replace("-", "")
    private var consumed = false

    fun accept(line: String): Boolean {
        if (consumed) return false
        consumed = true
        val fields = line.split(' ')
        if (fields.size != 5 || fields[0] != "qa20" || fields[1] != nonce ||
            !fields[2].matches(Regex("task_[0-9a-f]{12}")) || fields[3] == fields[4]) return false
        return fields.drop(3).all { runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false) }
    }
}
