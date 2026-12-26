package io.github.tonieeie.sparedroid

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Single-use, short-lived capture lease bridging CommandRunner/BotAccessibilityService
 * and ReceiveAttachmentActivity during on-demand WeChat document extraction (Phase B).
 *
 * Without an active, unexpired ticket, ReceiveAttachmentActivity NEVER auto-accepts
 * any external ACTION_VIEW/ACTION_SEND stream.
 */
internal object MediaCaptureSession {
    const val MAX_DOC_BYTES = 16 * 1024 * 1024

    data class CapturedDocument(
        val ext: String,
        val filename: String,
        val mime: String,
        val sha256: String,
        val bytes: ByteArray,
    )

    class Ticket internal constructor(
        val id: String,
        val chat: String,
        val isGroup: Boolean,
        val expectedFilename: String,
        val expiresAtMs: Long,
    ) {
        internal val latch = CountDownLatch(1)
        @Volatile internal var result: CapturedDocument? = null
        @Volatile internal var consumed = false

        fun await(timeoutMs: Long): CapturedDocument? {
            latch.await(timeoutMs.coerceIn(100L, 30_000L), TimeUnit.MILLISECONDS)
            return result
        }
    }

    private val lock = Any()
    @Volatile private var active: Ticket? = null

    fun isActive(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val t = active ?: return false
        if (t.consumed || nowMs > t.expiresAtMs) {
            active = null
            return false
        }
        true
    }

    fun begin(
        chat: String,
        isGroup: Boolean,
        expectedFilename: String,
        ttlMs: Long = 18_000L,
        nowMs: Long = System.currentTimeMillis(),
    ): Ticket = synchronized(lock) {
        active?.let {
            it.consumed = true
            it.latch.countDown()
        }
        val t = Ticket(
            id = UUID.randomUUID().toString(),
            chat = chat,
            isGroup = isGroup,
            expectedFilename = expectedFilename,
            expiresAtMs = nowMs + ttlMs.coerceIn(1_000L, 30_000L),
        )
        active = t
        t
    }

    fun cancel(ticket: Ticket) = synchronized(lock) {
        ticket.consumed = true
        ticket.latch.countDown()
        if (active === ticket) active = null
    }

    /**
     * Atomically consume the active single-use ticket and deliver captured bytes.
     * Returns true ONLY if an unexpired ticket was active and bytes passed validation.
     */
    fun deliver(
        ext: String,
        filename: String?,
        bytes: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val normExt = ext.trim().lowercase().removePrefix(".")
        if (normExt !in setOf("pdf", "doc", "docx", "xlsx", "txt", "md")) return false
        if (bytes.isEmpty() || bytes.size > MAX_DOC_BYTES) return false

        val ticket = synchronized(lock) {
            val t = active ?: return false
            if (t.consumed || nowMs > t.expiresAtMs) {
                active = null
                return false
            }
            t.consumed = true
            active = null
            t
        }

        val sha = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        val finalName = filename?.trim().orEmpty().ifEmpty {
            ticket.expectedFilename.ifBlank { "document.$normExt" }
        }
        ticket.result = CapturedDocument(
            ext = normExt,
            filename = finalName,
            mime = AttachmentTypes.mimeOf("file.$normExt"),
            sha256 = sha,
            bytes = bytes,
        )
        ticket.latch.countDown()
        return true
    }
}
