package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class OwnerLaunchTest {
    @Test fun hintLifetime() {
        assertTrue(freshHint(1,600000,3,3))
        assertFalse(freshHint(1,600001,3,3))
        assertFalse(freshHint(2,1,3,3))
        assertFalse(freshHint(1,2,3,4))
        assertFalse(freshHint(1,2,-1,-1))
    }
    private val launch = OwnerLaunch()
    @Test fun acceptsOnlyOnce() {
        assertNull(launch.claim(10, "Alice", "Alice", null, true, true))
        assertNotNull(launch.claim(11, "Alice", "Alice", null, true, true))
        assertTrue(launch.arrived(500, 4))
        assertFalse(launch.arrived(600, 5))
        assertFalse(launch.arrived(6011, 4))
    }
    @Test fun conflictingHintsClosed() {
        for (hint in listOf(null, "", "ALICE", "Alice 2")) {
            val l = OwnerLaunch()
            assertNotNull(l.claim(0, "Alice", hint, null, true, true))
            assertFalse(l.arrived(1, 2))
        }
        assertNotNull(launch.claim(1, "Alice", "Alice", "Other", true, true))
    }
    @Test fun missingOrUnsafeEntry() {
        assertNotNull(OwnerLaunch().claim(0, null, null, null, true, true))
        assertNotNull(OwnerLaunch().claim(0, "A", "A", null, false, true))
        assertNotNull(OwnerLaunch().claim(0, "A", "A", null, true, false))
        assertFalse(OwnerLaunch().arrived(1, 1))
    }
}
