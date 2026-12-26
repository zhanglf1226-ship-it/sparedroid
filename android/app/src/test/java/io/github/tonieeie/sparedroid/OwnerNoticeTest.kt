package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class OwnerNoticeTest {
    private val notice = OwnerNotice()
    private val wx = "com.tencent.mm"
    private fun route(direct: Boolean? = true, account: String = "A", chat: String = "C",
                      generation: Long = 1) =
        OwnerIdentity.Route(account, "task", "op", chat, direct, true, generation)
    private fun post() = checkNotNull(notice.posted(wx, wx, true, false, route(), 10))

    @Test fun oneShot() {
        val event = post()
        assertTrue(notice.correlate(event, route(), 11))
        assertFalse(notice.correlate(event, route(), 12))
    }

    @Test fun replacementAndRemoval() {
        val event = post()
        post()
        assertFalse(notice.correlate(event, route(), 11))
        val other = post()
        notice.invalidate()
        assertFalse(notice.correlate(other, route(), 12))
    }

    @Test fun unprovenOrGroup() {
        for (r in listOf(null, route(null), route(false), route(chat = ""))) {
            assertNull(notice.posted(wx, wx, true, false, r, 10))
        }
        assertNull(notice.posted(wx, null, true, false, route(), 10))
        assertNull(notice.posted(wx, wx, false, false, route(), 10))
        assertNull(notice.posted(wx, wx, true, true, route(), 10))
    }

    @Test fun retargetOrExpiry() {
        for (r in listOf(null, route(null), route(account = "B"), route(chat = "D"), route(generation = 2)))
            assertFalse(notice.correlate(post(), r, 11))
        assertFalse(notice.correlate(post(), route(), 10011))
    }
}
