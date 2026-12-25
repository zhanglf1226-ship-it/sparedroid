package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class LaunchScheduleTest {
    private val schedule = LaunchSchedule()
    @Test fun eventAdvancesOnlyOneTimer() {
        assertEquals(200L, schedule.schedule(0, false))
        assertEquals(0L, schedule.schedule(50, true))
        assertNull(schedule.schedule(51, true))
        schedule.started(55)
        assertEquals(100L, schedule.schedule(55, false))
        assertNull(schedule.schedule(60, true))
        schedule.started(155)
        assertEquals(80L, schedule.schedule(175, true))
    }
    @Test fun noEventFocusBoostAndTimeOrigin() {
        schedule.focused(80000, 5400)
        schedule.focused(80100, 5500)
        schedule.chat(5620)
        schedule.chat(5920)
        assertEquals("首次聚焦5400 首次结构5620 毫秒", schedule.timing())
        assertEquals(100L, schedule.schedule(80100, false))
        schedule.started(81200)
        assertEquals(200L, schedule.schedule(81200, false))
    }
    @Test fun lateChatStillNeedsTwoStableFramesBeforeDeadline() {
        val launch = OwnerLaunch()
        val surface = ChatSurface()
        assertNull(launch.claim(0, "owner", "owner", null, true, true))
        assertFalse(surface.observe(1, "chat", 1, 5600))
        assertFalse(surface.observe(1, "chat", 1, 5800))
        assertTrue(surface.observe(1, "chat", 1, 5900))
        assertNull(launch.failure(5900, 1))
        assertNotNull(launch.failure(6063, 1))
    }
}
