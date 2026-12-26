package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class OwnerLaneTest {
    private val lane = OwnerLane()
    private val key = Any()
    private fun consume(wx: Boolean = true) = lane.consume(wx, {}, { fail() })

    @Test fun disabledAndUnrelatedRemainLegacy() {
        assertFalse(consume())
        assertTrue(lane.acquire(key) { false })
        assertFalse(consume(false))
        assertTrue(consume())
        lane.release(key)
        assertFalse(consume())
    }

    @Test fun busyCannotStartAndStaleReleaseCannotCancel() {
        assertFalse(lane.acquire(key) { true })
        assertFalse(lane.active)
        val next = Any()
        assertTrue(lane.acquire(next) { false })
        assertFalse(lane.acquire(key) { false })
        lane.release(key)
        assertTrue(lane.active)
    }

    @Test fun malformedAndRepeatedPostsNeverFallThrough() {
        assertTrue(lane.acquire(key) { false })
        var failures = 0
        assertTrue(lane.consume(true, { error("malformed") }, { failures++ }))
        assertEquals(1, failures)
        assertTrue(consume())
    }

    @Test fun timeoutWithoutMainThreadCallback() {
        var now = 100L
        val gate = OwnerLane { now }
        assertTrue(gate.acquire(key) { false })
        now += OwnerLane.MAX_MS - 1
        assertTrue(gate.owns(key))
        now++
        assertFalse(gate.active)
        val fresh = Any()
        assertTrue(gate.acquire(fresh) { false })
        gate.release(key)
        assertFalse(gate.owns(key))
        assertTrue(gate.owns(fresh))
    }

    @Test fun brokenBusyCheckCannotLeaveLaneArmed() {
        assertFalse(lane.acquire(key) { error("unavailable") })
        assertFalse(lane.active)
    }

    @Test fun exactlyOneConcurrentOwner() {
        val start = CountDownLatch(1)
        val winners = AtomicInteger()
        val threads = List(10) {
            Thread {
                start.await()
                if (lane.acquire(Any()) { false }) winners.incrementAndGet()
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, winners.get())
    }

    @Test fun sameNotificationCannotRunBothPathsOrAuthorizeDelivery() {
        assertTrue(lane.acquire(key) { false })
        val run = OwnerReplay(0)
        var legacy = 0
        fun post() {
            if (!lane.consume(true, {
                    run.post(100, "com.tencent.mm", true, false, null, 10, false)
                }, { fail() })) legacy++
        }
        post()
        assertTrue(run.begin(100))
        val receipt = checkNotNull(run.issue(200))
        post()
        assertFalse(run.returned(receipt, 2200))
        assertEquals(0, legacy)
    }
}
