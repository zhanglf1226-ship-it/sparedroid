package io.github.tonieeie.sparedroid

import java.nio.file.Files
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class PrivateShareTest {
    private val id = "a".repeat(32)
    private fun allowed(owner: String = "owner", pkg: String = PrivateShare.WECHAT,
                        path: String = "media-files/$id", digest: String = "b".repeat(64),
                        endpoint: String = "https://example.invalid", expires: Long = 2000) =
        PrivateShare.authorized(owner, "owner", pkg, path, id, digest, endpoint, expires, 1000)

    @Test fun preserveUnknownConversationType() {
        val wx = PrivateShare.WECHAT
        for (bad in listOf(null, 0, 1, "false", "true")) {
            assertNull(PrivateShare.groupEvidence(bad, wx, wx))
        }
        assertNull(PrivateShare.groupEvidence(false, wx, null))
        assertNull(PrivateShare.groupEvidence(false, wx, "other"))
        assertEquals(true, PrivateShare.groupEvidence(true, wx, null))
        assertEquals(false, PrivateShare.groupEvidence(false, wx, wx))
    }

    @Test fun attachmentMimeRoundTrip() {
        val expected = mapOf(
            "jpg" to "image/jpeg", "png" to "image/png", "pdf" to "application/pdf",
            "doc" to "application/msword",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
        for ((ext, mime) in expected) {
            assertEquals(ext, AttachmentTypes.uploadExtension(mime))
            assertEquals(mime, AttachmentTypes.mimeOf("file.$ext"))
        }
        assertEquals("image/jpeg", AttachmentTypes.mimeOf("file.JPEG"))
        assertNull(AttachmentTypes.uploadExtension("application/octet-stream"))
        assertNull(AttachmentTypes.uploadExtension(null))
    }

    @Test fun requirePinnedPrivateRoute() {
        assertTrue(allowed())
        for (bad in listOf("", "other", "*", "Owner", "owner ")) assertFalse(allowed(owner = bad))
        assertFalse(allowed(pkg = "com.tencent.wework"))
        assertFalse(allowed(path = "files/$id"))
        assertFalse(allowed(path = "media-files/other"))
        assertFalse(allowed(digest = ""))
        assertFalse(allowed(endpoint = "http://example.invalid"))
        for (bad in listOf("https://", "https://a@b", "https://a/b?c", "https://a/b#c",
                           "https://a/b/../c")) assertFalse(allowed(endpoint = bad))
        assertFalse(allowed(expires = 1000))
        assertFalse(allowed(expires = Long.MAX_VALUE))
    }

    @Test fun requireRecentExplicitPrivateNotification() {
        val gate = PrivateShare.NoticeGate()
        assertFalse(gate.matches("owner", 1000))
        gate.record("owner", "owner", PrivateShare.WECHAT, null, 900)
        assertFalse(gate.matches("owner", 1000))
        gate.record("owner", "owner", "other", false, 901)
        assertFalse(gate.matches("owner", 1000))
        gate.record("owner", "owner", PrivateShare.WECHAT, false, 902)
        assertFalse(gate.matches("owner", 1000))
    }

    @Test fun explicitPrivateWithoutConflict() {
        val gate = PrivateShare.NoticeGate()
        gate.record("owner", "owner", PrivateShare.WECHAT, false, 902)
        assertTrue(gate.matches("owner", 1000))
        assertFalse(gate.matches("owner", 901))
        assertFalse(gate.matches("owner", 90_000_000))
        assertFalse(gate.matches("other", 1000))
        gate.record("owner", "owner", PrivateShare.WECHAT, true, 903)
        gate.record("owner", "owner", PrivateShare.WECHAT, false, 903)
        assertFalse(gate.matches("owner", 1000))
        gate.record("owner", "owner", PrivateShare.WECHAT, false, 904)
        gate.clear()
        assertFalse(gate.matches("owner", 1000))
    }

    @Test fun concurrentReservationAndRestart() {
        val parent = Files.createTempDirectory("private-claims").toFile()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val claims = List(10) { pool.submit<Boolean> { PrivateShare.reserve(parent, id) } }
            assertEquals(1, claims.count { it.get() })
            assertFalse(PrivateShare.reserve(java.io.File(parent.path), id))
        } finally {
            pool.shutdown()
            parent.deleteRecursively()
        }
    }
}
