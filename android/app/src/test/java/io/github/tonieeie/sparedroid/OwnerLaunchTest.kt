package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class OwnerLaunchTest {
    @Test fun eventsDoNotProveForegroundOrIdentity() {
        val frames = LaunchFrames()
        frames.windowEvent(90)
        frames.windowEvent(140)
        repeat(29) {
            frames.primary(false)
            frames.nonWechatRoot(it < 10, it >= 10)
        }
        assertEquals("微信事件2 首次事件90毫秒 验收页10 原机器人19", frames.transitions())
        assertEquals("采样29 空根0 非微信29 备用0 聚焦0 聊天结构0", frames.summary())
    }
    @Test fun windowFallbackIsStrict() {
        val frames = LaunchFrames()
        frames.primary(null)
        frames.primary(false)
        frames.primary(true)
        assertFalse(frames.allowFallback(2, true, true, true))
        assertFalse(frames.allowFallback(1, false, true, true))
        assertFalse(frames.allowFallback(1, true, false, true))
        assertFalse(frames.allowFallback(1, true, true, false))
        assertTrue(frames.allowFallback(1, true, true, true))
        frames.focused()
        frames.chat()
        assertEquals("采样3 空根1 非微信1 备用1 聚焦1 聊天结构1", frames.summary())
    }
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
        assertNull(launch.failure(500, 4))
        assertTrue(launch.failure(600, 5)!!.startsWith("L3"))
        assertTrue(launch.failure(6011, 4)!!.startsWith("L4"))
    }
    @Test fun scanCrossingDeadlineAndWindowChange() {
        assertNull(launch.claim(100, "A", "A", null, true, true))
        assertTrue(launch.failure(99)!!.startsWith("L1"))
        assertTrue(launch.failure(150, -1)!!.startsWith("L2"))
        assertNull(launch.failure(6100))
        assertNull(launch.failure(6100, 3))
        assertTrue(launch.failure(6101, 3)!!.startsWith("L4"))
        assertTrue(launch.failure(6101, 4)!!.startsWith("L3"))
    }
    @Test fun conflictingHintsClosed() {
        for (hint in listOf(null, "", "ALICE", "Alice 2")) {
            val l = OwnerLaunch()
            assertNotNull(l.claim(0, "Alice", hint, null, true, true))
            assertNotNull(l.failure(1, 2))
        }
        assertNotNull(launch.claim(1, "Alice", "Alice", "Other", true, true))
    }
    @Test fun missingOrUnsafeEntry() {
        assertNotNull(OwnerLaunch().claim(0, null, null, null, true, true))
        assertNotNull(OwnerLaunch().claim(0, "A", "A", null, false, true))
        assertNotNull(OwnerLaunch().claim(0, "A", "A", null, true, false))
        assertNotNull(OwnerLaunch().failure(1, 1))
    }
}
