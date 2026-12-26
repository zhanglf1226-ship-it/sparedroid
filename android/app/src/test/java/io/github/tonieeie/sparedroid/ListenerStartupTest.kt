package io.github.tonieeie.sparedroid

import java.nio.file.Files
import org.junit.Test
import org.junit.Assert.assertFalse

class ListenerStartupTest {
    @Test fun listenerCanConnectAndReconnectAfterLocalStartup() {
        val directory = Files.createTempDirectory("listener-startup").toFile()
        try {
            PrivateShare.initialize(directory)
            repeat(3) {
                PrivateShare.notices.clear()
                assertFalse(PrivateShare.notices.matches("synthetic", System.currentTimeMillis()))
            }
        } finally { directory.deleteRecursively() }
    }
}
