package io.github.tonieeie.sparedroid

import java.io.File
import java.io.FileOutputStream

/** Local policy for explicit bridge attachments. No display name proves a WeChat account. */
internal object PrivateShare {
    const val WECHAT = "com.tencent.mm"
    const val VERSION = "manual-v1"
    const val MAX_BYTES = 8 * 1024 * 1024
    private val command = Regex("[a-f0-9]{32}")
    private val checksum = Regex("[a-f0-9]{64}")

    // Never infer a private conversation from a missing group marker or UI text alone.
    class NoticeGate {
        private var lastChat = ""
        private var lastTime = 0L
        private var eligible = false

        @Synchronized fun record(owner: String, chat: String, creator: String?,
                                 isGroup: Boolean?, posted: Long) {
            if (owner.isBlank() || chat != owner || (chat == lastChat && posted < lastTime)) return
            val collision = chat == lastChat && posted == lastTime && !eligible
            lastChat = chat
            lastTime = posted
            eligible = !collision && creator == WECHAT && isGroup == false
        }

        @Synchronized fun matches(chat: String, now: Long): Boolean =
            eligible && chat == lastChat && lastTime > 0 && lastTime in (now - 86_400_000L)..now

        @Synchronized fun clear() {
            lastChat = ""
            lastTime = 0L
            eligible = false
        }
    }

    val notices = NoticeGate()

    private fun validEndpoint(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.normalize() == uri
    }.getOrDefault(false)

    fun authorized(
        owner: String, chat: String, pkg: String, path: String, id: String, digest: String,
        endpoint: String, expiresAt: Long, now: Long,
    ): Boolean = owner.isNotBlank() && owner != "*" && owner == chat && owner == owner.trim() &&
        pkg == WECHAT && command.matches(id) && path == "media-files/$id" &&
        checksum.matches(digest) && validEndpoint(endpoint) &&
        expiresAt > now && expiresAt <= now + 610_000L

    /** Reserve before UI, including when the previous process died without a receipt. */
    fun reserve(parent: File, id: String): Boolean {
        require(command.matches(id))
        val dir = File(parent, "private-share-claims")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        val marker = File(dir, id)
        if (!marker.createNewFile()) return false
        FileOutputStream(marker).use { it.fd.sync() }
        return true
    }
}
