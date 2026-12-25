package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class OnceTest {
    private var attempts = 0
    private fun start() = Once { ++attempts == 1 }.apply {
        assertTrue(notice(arm()))
        first(3)
    }
    private fun reject(block: () -> Unit) {
        assertTrue(runCatching(block).isFailure)
    }
    @Test fun noSecondClick() {
        val o = start()
        o.stage(3,true,true)
        o.consume(3,Once.TEXT)
        reject { o.consume(3,Once.TEXT) }
        reject { start().stage(3,true,true) }
    }
    @Test fun exactNotification() {
        val o = Once { true }
        val value = o.arm()
        assertFalse(o.notice(" " + value))
        assertFalse(o.notice(value))
        reject { o.first(3) }
    }
    @Test fun abortBeforeWriting() {
        reject { start().stage(4,true,true) }
        reject { start().stage(3,false,true) }
        reject { start().stage(3,true,false) }
        assertEquals(0,attempts)
    }
    @Test fun changedTarget() {
        val o = start()
        o.stage(3,true,true)
        reject { o.consume(4,Once.TEXT) }
        reject { o.consume(3,Once.TEXT) }
    }
    @Test fun wrongDraft() {
        val o = start()
        o.stage(3,true,true)
        reject { o.consume(3,Once.TEXT + " ") }
        reject { o.consume(3,Once.TEXT) }
    }
}
