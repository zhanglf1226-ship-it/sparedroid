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

    // Never turn missing/malformed evidence into a private grant. A group
    // indication is always a veto, even if the action creator is untrusted.
    fun groupEvidence(raw: Any?, pkg: String, creator: String?): Boolean? = when {
        raw !is Boolean -> null
        raw -> true
        pkg == WECHAT && creator != WECHAT -> null
        else -> false
    }

    const val WINDOW_MS = 86_400_000L

    // One application process. Only negative evidence survives listener/target changes.
    // Files are in noBackupFilesDir. No chat text, command IDs or positive grants on disk.
    class NoticeGate(private val directory: File? = null,
                     private val clock: (() -> Long)? = null) {
        private val blocked = mutableMapOf<String, Long>()
        private var lastChat = ""
        private var lastTime = 0L
        private var failed = false

        init {
            directory?.let { dir ->
                runCatching {
                    check(dir.isDirectory || dir.mkdirs())
                    for (file in checkNotNull(dir.listFiles())) {
                        check(checksum.matches(file.name) && file.isFile && file.length() in 1..19)
                        val stamp = file.readText().toLong()
                        check(stamp > 0)
                        blocked[file.name] = stamp
                    }
                    clock?.invoke()?.let { prune(it) }
                }.onFailure { failed = true }
            }
        }

        private fun key(chat: String) = java.security.MessageDigest.getInstance("SHA-256")
            .digest(chat.trim().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        private fun prune(now: Long) {
            val entries = blocked.iterator()
            while (entries.hasNext()) {
                val (name, stamp) = entries.next()
                if (stamp < now - WINDOW_MS) {
                    if (directory != null && !File(directory, name).delete()) {
                        failed = true
                        return
                    }
                    entries.remove()
                }
            }
        }

        @Synchronized fun record(owner: String, chat: String, creator: String?,
                                 isGroup: Boolean?, posted: Long) {
            if (lastChat != owner) clear()
            if (failed || chat.isBlank()) return
            if (owner.isBlank() && blocked.isEmpty()) return
            val now = clock?.invoke()
            if (now != null) {
                prune(now)
                if (posted > 0 && posted < now - WINDOW_MS) return
            }
            // A conflicting notice can arrive late or while another target is selected.
            // Never turn unknown type, creator or timestamp into a private grant.
            val badTime = posted <= 0 || (now != null && posted > now)
            if (isGroup != false || creator != WECHAT || badTime) {
                val name = key(chat)
                if (owner.isBlank() && name !in blocked) return
                val stamp = if (badTime) now ?: Long.MAX_VALUE else posted
                if (stamp <= (blocked[name] ?: 0L)) return
                blocked[name] = stamp
                if (directory != null) {
                    runCatching {
                        // Interrupted writes must not expose a partially parsed timestamp.
                        val tmp = File(directory, "writing")
                        FileOutputStream(tmp).use {
                            it.write(stamp.toString().toByteArray())
                            it.fd.sync()
                        }
                        check(tmp.renameTo(File(directory, name)))
                    }.onFailure { failed = true }
                }
                return
            }
            if (owner.isBlank() || chat != owner) return
            if (lastChat != chat || posted > lastTime) {
                lastChat = chat
                lastTime = posted
            }
        }

        @Synchronized fun matches(chat: String, now: Long): Boolean {
            if (failed || now <= 0) return false
            prune(now)
            return !failed && chat == lastChat && lastTime > 0 &&
                lastTime in (now - WINDOW_MS)..now && key(chat) !in blocked
        }

        @Synchronized fun clear() {
            lastChat = ""
            lastTime = 0L
        }
    }

    lateinit var notices: NoticeGate
        private set

    fun initialize(parent: File) {
        notices = NoticeGate(File(parent, "private-share-conflicts"), System::currentTimeMillis)
    }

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
