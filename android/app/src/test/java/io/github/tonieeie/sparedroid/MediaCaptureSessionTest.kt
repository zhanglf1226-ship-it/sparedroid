package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class MediaCaptureSessionTest {
    @Test fun acceptsExactlyOnceWithinWindowAndBlocksReplay() {
        val now = 1_000_000L
        val ticket = MediaCaptureSession.begin("研报群", isGroup = true, expectedFilename = "report.pdf", ttlMs = 10_000L, nowMs = now)
        try {
            assertTrue(MediaCaptureSession.isActive(now + 100))
            val payload = "%PDF-1.4\nhello\n%%EOF".toByteArray()
            assertTrue(MediaCaptureSession.deliver("pdf", "report.pdf", payload, nowMs = now + 500))
            // Second delivery must be rejected (single-use).
            assertFalse(MediaCaptureSession.deliver("pdf", "other.pdf", payload, nowMs = now + 600))
            assertFalse(MediaCaptureSession.isActive(now + 700))

            val captured = ticket.await(500)
            assertNotNull(captured)
            assertEquals("pdf", captured!!.ext)
            assertEquals("report.pdf", captured.filename)
            assertEquals("application/pdf", captured.mime)
            assertEquals(64, captured.sha256.length)
            assertArrayEquals(payload, captured.bytes)
        } finally {
            MediaCaptureSession.cancel(ticket)
        }
    }

    @Test fun rejectsExpiredOversizedOrUnsupportedDocuments() {
        val now = 2_000_000L
        val t1 = MediaCaptureSession.begin("Felix", isGroup = false, expectedFilename = "a.pdf", ttlMs = 2_000L, nowMs = now)
        try {
            // Expired ticket must fail.
            assertFalse(MediaCaptureSession.deliver("pdf", "a.pdf", "%PDF-1.4".toByteArray(), nowMs = now + 3_000L))
            assertFalse(MediaCaptureSession.isActive(now + 3_000L))
        } finally {
            MediaCaptureSession.cancel(t1)
        }

        val t2 = MediaCaptureSession.begin("Felix", isGroup = false, expectedFilename = "bad.exe", ttlMs = 5_000L, nowMs = now)
        try {
            assertFalse(MediaCaptureSession.deliver("exe", "bad.exe", byteArrayOf(1, 2, 3), nowMs = now + 100L))
            assertFalse(MediaCaptureSession.deliver("pdf", "empty.pdf", ByteArray(0), nowMs = now + 100L))
        } finally {
            MediaCaptureSession.cancel(t2)
        }
    }

    @Test fun resolvesContextDocumentExtensionsByMimeOrFilename() {
        assertEquals("pdf", AttachmentTypes.contextDocumentExtension("application/pdf", null))
        assertEquals("xlsx", AttachmentTypes.contextDocumentExtension("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", null))
        assertEquals("docx", AttachmentTypes.contextDocumentExtension("application/octet-stream", "纪要.docx"))
        assertEquals("md", AttachmentTypes.contextDocumentExtension("text/markdown", "README.md"))
        assertNull(AttachmentTypes.contextDocumentExtension("application/x-msdownload", "evil.exe"))
    }
}
