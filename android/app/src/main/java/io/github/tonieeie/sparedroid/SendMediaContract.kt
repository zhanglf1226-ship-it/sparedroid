package io.github.tonieeie.sparedroid

import java.io.File

/**
 * Pure, JVM-testable contract validator and durable single-send claim helper
 * for in-chat ``send_media`` commands (Phase C).
 */
internal object SendMediaContract {
    const val MAX_BYTES = 16 * 1024 * 1024
    private val PATH_RE = Regex("""^files/[0-9a-f]{32}$""")
    private val SHA_RE = Regex("""^[0-9a-f]{64}$""")
    private val ALLOWED_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
    private val ALLOWED_FILE_EXTS = setOf("pdf", "doc", "docx", "xlsx", "txt", "md")
    private val SAFE_CHAR_RE = Regex("""[^A-Za-z0-9._\u4e00-\u9fff-]""")

    data class Spec(
        val chat: String,
        val kind: String,
        val path: String,
        val filename: String,
        val ext: String,
        val sha256: String,
        val caption: String,
    )

    fun validate(
        chat: String,
        kind: String,
        path: String,
        filename: String,
        sha256: String,
        caption: String = "",
        expiresAtMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ): Spec {
        val cleanChat = chat.trim()
        if (cleanChat.isEmpty()) throw IllegalArgumentException("empty_chat")
        val cleanKind = kind.trim().lowercase()
        if (cleanKind != "image" && cleanKind != "file") {
            throw IllegalArgumentException("invalid_kind")
        }
        val cleanPath = path.trim().removePrefix("/")
        if (!PATH_RE.matches(cleanPath)) {
            throw IllegalArgumentException("invalid_path")
        }
        val cleanSha = sha256.trim().lowercase()
        if (!SHA_RE.matches(cleanSha)) {
            throw IllegalArgumentException("invalid_sha256")
        }
        if (expiresAtMs > 0L && nowMs > expiresAtMs) {
            throw IllegalArgumentException("expired")
        }
        val safeName = sanitizeFilename(filename)
        val ext = safeName.substringAfterLast('.', "").lowercase()
        val allowed = if (cleanKind == "image") ALLOWED_IMAGE_EXTS else ALLOWED_FILE_EXTS
        if (ext !in allowed) {
            throw IllegalArgumentException("unsupported_ext:$ext")
        }
        return Spec(
            chat = cleanChat,
            kind = cleanKind,
            path = cleanPath,
            filename = safeName,
            ext = ext,
            sha256 = cleanSha,
            caption = caption.trim().take(300),
        )
    }

    fun sanitizeFilename(raw: String): String {
        val base = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = SAFE_CHAR_RE.replace(base, "_").trim('.')
        if (cleaned.isEmpty() || !cleaned.contains('.')) {
            throw IllegalArgumentException("bad_filename")
        }
        return cleaned.take(96)
    }

    /**
     * Return the clean, sanitized filename for MediaStore staging.
     * [CommandRunner] prunes any leftover entries in ``Download/SpareDroid`` /
     * ``Pictures/SpareDroid`` before staging so WeChat shows the clean original
     * filename instead of a synthetic ``sd_<id>_`` prefix.
     */
    @Suppress("UNUSED_PARAMETER")
    fun stagedDisplayName(commandId: String, safeFilename: String): String {
        return sanitizeFilename(safeFilename)
    }

    /**
     * Atomically reserve a durable single-send claim for [commandId].
     * Returns true ONLY once; any retry or post-crash replay returns false.
     */
    fun claim(filesDir: File, commandId: String): Boolean {
        val cleanId = commandId.trim()
        if (cleanId.isEmpty() || !cleanId.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            return false
        }
        val dir = File(filesDir, "send_media_claims").apply { mkdirs() }
        // Prune claims older than 7 days to keep storage bounded.
        val cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        return runCatching { File(dir, "$cleanId.claim").createNewFile() }.getOrDefault(false)
    }
}
