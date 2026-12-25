package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class TrialReceiptTest {
    private val a = java.util.UUID.randomUUID().toString()
    private val b = java.util.UUID.randomUUID().toString()
    private val request = ReceiptChallenge()
    private val line = "qa20 ${request.nonce} task_abcdef012345 $a $b"
    @Test fun singleUse() {
        assertTrue(request.accept(line))
        assertFalse(request.accept(line))
    }
    @Test fun badReceiptIsTerminal() {
        for (change in listOf(line.replace(a,b), line + " extra", line.replace("task_", "msg_"),
                line.replace(request.nonce, "wrong"), line.dropLast(1))) {
            val fresh = ReceiptChallenge()
            assertFalse(fresh.accept(change.replace(request.nonce, fresh.nonce)))
            assertFalse(fresh.accept(line.replace(request.nonce, fresh.nonce)))
        }
    }
    @Test fun externalWindow() {
        fun sample(delay: Long): Boolean {
            val r = OwnerReplay(0)
            r.post(100,"com.tencent.mm",true,false,null,10,false)
            check(r.begin(100))
            val key = checkNotNull(r.issue(100))
            return r.returned(key, 100+delay, true) && r.complete(100+delay) && r.reason.contains("Orca")
        }
        assertTrue(sample(20))
        assertTrue(sample(12000))
        assertFalse(sample(12001))
    }
}
