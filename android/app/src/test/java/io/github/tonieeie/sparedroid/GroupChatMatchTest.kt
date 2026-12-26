package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class GroupChatMatchTest {
    @Test fun groupHeaderMatchesRequiresMemberCountForWeChatGroups() {
        assertTrue(hasGroupMemberCount("周末徒步群(8)"))
        assertTrue(hasGroupMemberCount("周末徒步群（12）"))
        assertFalse(hasGroupMemberCount("周末徒步群"))
        assertFalse(hasGroupMemberCount("单人备注(1)"))

        assertTrue(groupHeaderMatches(listOf("周末徒步群(8)"), "周末徒步群", requireMemberCount = true))
        assertTrue(groupHeaderMatches(listOf("周末徒步群（12）"), "周末徒步群", requireMemberCount = true))
        assertTrue(groupHeaderMatches(listOf("周末徒步群", "(8)"), "周末徒步群", requireMemberCount = true))
        assertTrue(
            groupHeaderMatches(
                listOf("示例城市周末徒步活动报(21)"),
                "示例城市周末徒步活动报名群",
                requireMemberCount = true,
            )
        )
        // A 1:1 DM header (no member count) or hidden header must NEVER match as a WeChat group.
        assertFalse(groupHeaderMatches(listOf("Felix"), "Felix", requireMemberCount = true))
        assertFalse(groupHeaderMatches(emptyList(), "Felix", requireMemberCount = true))
        assertFalse(groupHeaderMatches(listOf("别的群(8)"), "周末徒步群", requireMemberCount = true))
    }

    @Test fun dmHeaderRejectsGroupMemberCountSuffix() {
        assertTrue(dmHeaderRejectsGroup(listOf("Felix(3)")))
        assertTrue(dmHeaderRejectsGroup(listOf("Felix（5）")))
        assertFalse(dmHeaderRejectsGroup(listOf("Felix")))
        assertFalse(dmHeaderRejectsGroup(emptyList()))
    }

    @Test fun chatRegistryRejectsContradictoryGroupAndDmTypes() {
        assertTrue(ChatRegistry.entryMatches(true, true))
        assertTrue(ChatRegistry.entryMatches(false, false))
        assertTrue(ChatRegistry.entryMatches(null, true))
        assertTrue(ChatRegistry.entryMatches(null, false))
        assertTrue(ChatRegistry.entryMatches(true, null))
        assertTrue(ChatRegistry.entryMatches(false, null))
        assertFalse(ChatRegistry.entryMatches(false, true))
        assertFalse(ChatRegistry.entryMatches(true, false))
    }
}
