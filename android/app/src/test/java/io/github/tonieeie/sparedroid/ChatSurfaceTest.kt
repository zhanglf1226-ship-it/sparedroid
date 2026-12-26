package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class ChatSurfaceTest {
    @Test fun requireUniqueInfoCard() {
        assertNull(infoBlock(true, 1, 0, 1))
        assertNotNull(infoBlock(false, 1, 0, 1))
        assertNotNull(infoBlock(true, 1, 1, 1))
        assertNotNull(infoBlock(true, 0, 0, 1))
        assertNotNull(infoBlock(true, 2, 0, 1))
        assertNotNull(infoBlock(true, 1, 0, 0))
        assertNotNull(infoBlock(true, 1, 0, 2))
    }
    private val surface = ChatSurface()
    @Test fun needsTwoStableFramesEvenWithEvent() {
        assertFalse(surface.observe(2, "a", 2, 100))
        assertFalse(surface.observe(2, "a", 2, 200))
        assertTrue(surface.observe(2, "a", 2, 500))
    }
    @Test fun repeatOfRecognizedChatClassKeepsFreshSample() {
        surface.event(5, "chat")
        assertFalse(surface.observe(5, "a", 5, 10))
        surface.event(5, "chat")
        assertTrue(surface.observe(5, "a", 5, 340))
    }
    @Test fun interruptionStillRequiresNewSamples() {
        for ((id, page) in listOf(5 to null, 5 to "other", 6 to "chat", -1 to "chat")) {
            surface.reset()
            surface.event(5, "chat")
            assertFalse(surface.observe(5, "a", 5, 10))
            surface.event(id, page)
            assertFalse(surface.observe(5, "a", 5, 340))
        }
    }
    @Test fun missingEventButStableStructure() {
        assertFalse(surface.observe(1, "a", null, 100))
        assertTrue(surface.observe(1, "a", null, 600))
    }
    @Test fun conflictingWindowAndStaleFrames() {
        assertFalse(surface.observe(2, "a", null, 100))
        assertFalse(surface.observe(2, "a", 1, 600))
        assertFalse(surface.observe(2, "a", null, 1100))
        assertFalse(surface.observe(2, "a", null, 3500))
        assertFalse(surface.observe(3, "a", null, 4000))
        assertFalse(surface.observe(3, "b", null, 4500))
        assertFalse(surface.observe(3, null, null, 5000))
        assertFalse(surface.observe(3, "b", null, 5500))
        surface.reset()
        assertFalse(surface.observe(3, "b", null, 6000))
    }
}
