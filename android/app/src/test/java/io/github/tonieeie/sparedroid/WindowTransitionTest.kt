package io.github.tonieeie.sparedroid

import io.github.tonieeie.sparedroid.OwnerWalk.Page
import org.junit.Assert.*
import org.junit.Test

class WindowTransitionTest {
    @Test fun pendingFirstMenuNeverAcceptsAnUnexpectedEvent() {
        for (page in listOf(null, Page.CHAT, Page.INFO, Page.PROFILE)) {
            for (id in listOf(-1, 7, 8)) {
                assertNotNull(transitionFault(Page.INFO, page, 7, id, true, false, false))
            }
        }
    }

    @Test fun classifyWithoutExposingWindowDetails() {
        fun checkCode(code: String, id: Int, page: Page?, pending: Boolean = true,
                      waiting: Boolean = false, widget: Boolean = false) {
            val result = transitionFault(Page.INFO, page, 7, id, pending, waiting, widget)
            assertEquals(code, result?.substringBefore(" "))
        }
        checkCode("W1", -1, null)
        checkCode("W2", 8, Page.INFO)
        checkCode("W3", 7, null, waiting = true)
        checkCode("W4", 7, null, widget = true)
        checkCode("W5", 7, null)
        checkCode("W6", 7, Page.INFO)
        checkCode("W7", 8, Page.PROFILE, pending = false)
        assertNull(transitionFault(Page.INFO, Page.INFO, 7, 8, false, false, false))
    }

    @Test fun unexpectedPageCannotBeUsedAfterStop() {
        val walk = OwnerWalk(0)
        assertEquals(OwnerWalk.Action.MENU, walk.observe(Page.CHAT, 7, 400))
        assertNotNull(transitionFault(walk.expected, Page.INFO, 7, 8, true, false, false))
        walk.stop()
        assertEquals(OwnerWalk.Action.STOP, walk.observe(Page.INFO, 8, 900))
    }
}
