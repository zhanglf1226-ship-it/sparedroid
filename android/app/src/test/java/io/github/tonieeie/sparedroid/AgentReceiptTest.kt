package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class AgentReceiptTest {
    private fun valid(r: ReceiptChallenge) =
        "qa21 ${r.nonce} task_0123456789ab ctx_0123456789ab ${java.util.UUID.randomUUID()} 870"

    @Test fun requireAgentAndAnswer() {
        val r = ReceiptChallenge(true)
        assertTrue(r.accept(valid(r)))
        assertFalse(r.accept(valid(r)))
        for ((from, to) in listOf(" 870" to " 871", "ctx_" to "task_", "qa21" to "qa20",
            "task_" to "msg_", " 870" to " 870 extra")) {
            val bad = ReceiptChallenge(true)
            assertFalse(bad.accept(valid(bad).replace(from,to)))
        }
        val fresh = ReceiptChallenge(true)
        assertFalse(fresh.accept(valid(r)))
    }

    @Test fun onlyAgentMayWaitLonger() {
        fun result(ms: Long, agent: Boolean): Boolean {
            val replay = OwnerReplay(0)
            replay.post(100, "com.tencent.mm", true, false, null, 10, false)
            assertTrue(replay.begin(101))
            val ticket = checkNotNull(replay.issue(200))
            return replay.returned(ticket, 200 + ms, true, agent) && replay.complete(200 + ms)
        }
        assertFalse(result(20000,false))
        assertTrue(result(90000,true))
        assertFalse(result(90001,true))
    }
}
