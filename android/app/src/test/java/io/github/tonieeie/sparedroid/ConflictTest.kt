package io.github.tonieeie.sparedroid

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class ConflictTest {
    @Test fun groupThenNewerPrivate() {
        val gate = PrivateShare.NoticeGate()
        gate.record("owner", "owner", PrivateShare.WECHAT, true, 900)
        gate.record("owner", "owner", PrivateShare.WECHAT, false, 901)
        assertFalse(gate.matches("owner", 1000))
    }

    private val day = PrivateShare.WINDOW_MS
    private val wx = PrivateShare.WECHAT

    private fun withDirectory(test: (File) -> Unit) {
        val dir = Files.createTempDirectory("fake-notices").toFile()
        try { test(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun outOfOrderAndSameTime() {
        for (stamp in listOf(899L, 900L, 901L)) {
            val gate = PrivateShare.NoticeGate()
            gate.record("a", "a", wx, false, 900)
            assertTrue(gate.matches("a", 902))
            gate.record("a", "a", wx, true, stamp)
            gate.record("a", "a", wx, false, 902)
            assertFalse(gate.matches("a", 902))
        }
    }

    @Test fun newestConflictDeterminesExpiryAndCleanup() = withDirectory { dir ->
        var now = 2000L
        val gate = PrivateShare.NoticeGate(dir) { now }
        gate.record("a", "a", wx, true, 901)
        gate.record("a", "a", wx, true, 910)
        gate.record("a", "a", wx, true, 900)
        gate.record("a", "a", wx, false, 920)
        assertEquals(1, dir.listFiles()!!.size)
        now = day + 910
        assertFalse(gate.matches("a", now))
        now++
        assertTrue(gate.matches("a", now))
        assertTrue(dir.listFiles()!!.isEmpty())
        gate.record("a", "a", wx, true, 901)
        assertTrue(gate.matches("a", now))
        assertFalse(gate.matches("a", day + 921))
    }

    @Test fun restartSwitchAndListenerReset() = withDirectory { dir ->
        val gate = PrivateShare.NoticeGate(dir) { 1000L }
        gate.record("a", "a", wx, true, 900)
        gate.clear()
        gate.record("b", "b", wx, false, 901)
        assertTrue(gate.matches("b", 1000))
        gate.record("b", "a", wx, true, 902)
        gate.clear()
        gate.record("a", "a", wx, false, 903)
        assertFalse(gate.matches("a", 1000))
        val restarted = PrivateShare.NoticeGate(dir) { 1000L }
        assertFalse(restarted.matches("b", 1000))
        restarted.record("a", "a", wx, false, 904)
        assertFalse(restarted.matches("a", 1000))
        restarted.record("b", "b", wx, false, 905)
        assertTrue(restarted.matches("b", 1000))
        restarted.clear()
        assertFalse(restarted.matches("b", 1000))
        assertTrue(dir.listFiles()!!.single().name.matches(Regex("[a-f0-9]{64}")))
        assertEquals("902", dir.listFiles()!!.single().readText())
    }

    @Test fun uncertainEvidenceDoesNotGrant() {
        for ((creator, group, time) in listOf(
            Triple(wx, null, 900L), Triple(null, false, 900L), Triple("fake", false, 900L),
            Triple(wx, false, 0L), Triple(wx, false, 1001L)
        )) {
            val gate = PrivateShare.NoticeGate(clock = { 1000L })
            gate.record("a", "a", wx, false, 899)
            gate.record("a", "a", creator, group, time)
            gate.record("a", "a", wx, false, 999)
            assertFalse(gate.matches("a", 1000))
        }
    }

    @Test fun incompleteOrCorruptStorageDenies() = withDirectory { dir ->
        for (name in listOf("writing", "0".repeat(64))) {
            val damaged = File(dir, name)
            damaged.writeText("invalid")
            val gate = PrivateShare.NoticeGate(dir) { 1000L }
            gate.record("a", "a", wx, false, 901)
            assertFalse(gate.matches("a", 1000))
            damaged.delete()
        }
    }

    @Test fun concurrentNoticesCannotEraseConflict() = withDirectory { dir ->
        val pool = Executors.newFixedThreadPool(4)
        try {
            val start = CountDownLatch(1)
            val gate = PrivateShare.NoticeGate(dir) { 2000L }
            val jobs = List(64) { i -> pool.submit {
                start.await()
                gate.record("a", "a", wx, i % 8 == 0, 900L + i)
            } }
            start.countDown()
            jobs.forEach { it.get() }
            assertFalse(gate.matches("a", 2000))
            assertEquals("956", dir.listFiles()!!.single().readText())
            val next = PrivateShare.NoticeGate(dir) { 2000L }
            next.record("a", "a", wx, false, 1999)
            assertFalse(next.matches("a", 2000))
        } finally { pool.shutdownNow() }
    }

    @Test fun switchingTargetsNeverTransfersGrants() = withDirectory { dir ->
        val gate = PrivateShare.NoticeGate(dir) { 1000L }
        gate.record("", "unrelated", wx, true, 898)
        assertTrue(dir.listFiles()!!.isEmpty())
        gate.record("a", "a", wx, false, 899)
        assertTrue(gate.matches("a", 1000))
        gate.record("b", "c", wx, true, 900)
        assertFalse(gate.matches("a", 1000))
        gate.record("c", "c", wx, false, 901)
        assertFalse(gate.matches("c", 1000))
        gate.record("b", "b", wx, false, 902)
        assertTrue(gate.matches("b", 1000))
        assertFalse(PrivateShare.NoticeGate(dir) { 1000L }.matches("b", 1000))
    }

    @Test fun writeFailureAndRestartRemainBlocked() = withDirectory { dir ->
        val gate = PrivateShare.NoticeGate(dir) { 1000L }
        gate.record("a", "a", wx, false, 900)
        assertTrue(File(dir, "writing").mkdir())
        gate.record("a", "a", wx, true, 901)
        assertFalse(gate.matches("a", 1000))
        val next = PrivateShare.NoticeGate(dir) { 1000L }
        next.record("a", "a", wx, false, 902)
        assertFalse(next.matches("a", 1000))
    }
}
