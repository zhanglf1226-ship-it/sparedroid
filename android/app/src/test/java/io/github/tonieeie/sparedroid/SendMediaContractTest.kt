package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SendMediaContractTest {
    private val validSha = "a".repeat(64)
    private val validPath = "files/" + "0123456789abcdef".repeat(2)

    @Test fun validatesValidImageAndFileSpecs() {
        val img = SendMediaContract.validate(
            chat = "投研群",
            kind = "image",
            path = validPath,
            filename = "chart.png",
            sha256 = validSha,
            caption = "Q1 趋势",
            expiresAtMs = 2000L,
            nowMs = 1000L,
        )
        assertEquals("image", img.kind)
        assertEquals("png", img.ext)
        assertEquals("chart.png", img.filename)

        val doc = SendMediaContract.validate(
            chat = "Felix",
            kind = "file",
            path = validPath,
            filename = "研报.pdf",
            sha256 = validSha,
        )
        assertEquals("file", doc.kind)
        assertEquals("pdf", doc.ext)
    }

    @Test fun rejectsPathTraversalBadHashMismatchKindAndExpired() {
        assertThrows(IllegalArgumentException::class.java) {
            SendMediaContract.validate("Felix", "image", "../etc/passwd", "a.png", validSha)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SendMediaContract.validate("Felix", "image", validPath, "a.png", "short")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SendMediaContract.validate("Felix", "image", validPath, "report.pdf", validSha)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SendMediaContract.validate("Felix", "file", validPath, "evil.apk", validSha)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SendMediaContract.validate("Felix", "file", validPath, "a.pdf", validSha, expiresAtMs = 500L, nowMs = 1000L)
        }
    }

    @Test fun durableClaimAllowsSingleSendAndBlocksReplay() {
        val tmp = Files.createTempDirectory("sd-claim").toFile()
        try {
            assertTrue(SendMediaContract.claim(tmp, "cmd_12345678"))
            assertFalse(SendMediaContract.claim(tmp, "cmd_12345678"))
            assertFalse(SendMediaContract.claim(tmp, "../escape"))
            assertTrue(SendMediaContract.claim(tmp, "cmd_87654321"))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test fun preservesCleanStagedDisplayName() {
        assertEquals("chart.png", SendMediaContract.stagedDisplayName("ab12cd349999", "chart.png"))
        assertEquals("创新药清单.txt", SendMediaContract.stagedDisplayName("3f869f02aaaa", "创新药清单.txt"))
    }
}
