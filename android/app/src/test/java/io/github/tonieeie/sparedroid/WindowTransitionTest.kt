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

    @Test fun sameWindowChatEventAfterMenuClickDoesNotTriggerW7() {
        assertTrue(sameStructuralChat(Page.INFO, Page.CHAT, 7, 7, "structure", false))
        assertTrue(sameStructuralChat(Page.INFO, Page.CHAT, 7, 7, "structure", true))
        assertFalse(sameStructuralChat(Page.INFO, Page.CHAT, 7, 8, "structure", false))
        assertFalse(sameStructuralChat(Page.INFO, Page.PROFILE, 7, 7, "structure", false))
        assertFalse(sameStructuralChat(Page.INFO, Page.INFO, 7, 7, "structure", false))
        assertFalse(sameStructuralChat(Page.PROFILE, Page.CHAT, 7, 7, "structure", false))
        assertFalse(sameStructuralChat(Page.INFO, Page.CHAT, 7, 7, "com.tencent.mm.ui.SingleChatInfoUI", false))
        assertFalse(sameStructuralChat(Page.INFO, Page.CHAT, -1, -1, "structure", false))
    }

    @Test fun backgroundWechatEventIgnoredOnlyWhileTrackedChatRemainsActiveAndEventInactive() {
        assertTrue(backgroundWechatEvent(Page.INFO, null, 7, 6, false, true, false))
        assertTrue(backgroundWechatEvent(Page.INFO, Page.CHAT, 7, 6, false, true, false))
        // Never ignore when the expected INFO page arrives.
        assertFalse(backgroundWechatEvent(Page.INFO, Page.INFO, 7, 8, false, true, false))
        // Never ignore if tracked chat lost focus/changed root, or if event window is active/focused.
        assertFalse(backgroundWechatEvent(Page.INFO, null, 7, 6, false, false, false))
        assertFalse(backgroundWechatEvent(Page.INFO, null, 7, 6, false, true, true))
        // Never ignore while waiting for receipt or during send stage (expected == null).
        assertFalse(backgroundWechatEvent(Page.INFO, null, 7, 6, true, true, false))
        assertFalse(backgroundWechatEvent(null, null, 7, 6, false, true, false))
        assertFalse(backgroundWechatEvent(Page.PROFILE, null, 7, 6, false, true, false))
        // Never ignore invalid or same window IDs.
        assertFalse(backgroundWechatEvent(Page.INFO, null, 7, -1, false, true, false))
        assertFalse(backgroundWechatEvent(Page.INFO, null, 7, 7, false, true, false))
    }
}
