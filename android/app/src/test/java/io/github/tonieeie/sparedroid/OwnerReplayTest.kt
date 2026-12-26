package io.github.tonieeie.sparedroid

import org.junit.Test
import org.junit.Assert.*

class OwnerReplayTest {
    private val run = OwnerReplay(100)
    private fun post(group: Boolean? = null, summary: Boolean = false, age: Long = 1) =
        run.post(200, "com.tencent.mm", true, summary, group, age, false)

    @Test fun unknownOriginRemainsDeniedAfterSimulation() {
        post()
        assertTrue(run.begin(300))
        val ticket = checkNotNull(run.issue(400))
        assertTrue(run.returned(ticket, 2400))
        assertTrue(run.complete(3000))
        assertTrue(run.reason.contains("禁止发送"))
        assertFalse(run.ready(3001))
    }
    @Test fun replacementCancels() {
        post(); assertTrue(run.begin(200)); val ticket = checkNotNull(run.issue(200))
        post()
        assertFalse(run.returned(ticket, 2200))
    }
    @Test fun wrongTaskCancels() {
        post(); run.begin(200); val ticket = checkNotNull(run.issue(200))
        assertFalse(run.returned(Any(), 2200))
        assertFalse(run.returned(ticket, 2201))
    }
    @Test fun group() { post(true); assertFalse(run.ready(300)) }
    @Test fun summary() { post(summary = true); assertFalse(run.ready(300)) }
    @Test fun historical() { post(age = 150); assertFalse(run.ready(300)) }
    @Test fun expired() { post(); assertFalse(run.begin(190000)) }
    @Test fun duplicateReceipt() {
        post(); run.begin(200); val ticket = checkNotNull(run.issue(200))
        assertTrue(run.returned(ticket, 2200))
        assertFalse(run.returned(ticket, 2201))
        assertFalse(run.complete(3000))
    }
}
