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
        assertTrue(groupHeaderMatches(listOf("周末徒步群 (8)"), "周末徒步群", requireMemberCount = true))
        assertTrue(groupHeaderMatches(listOf("周末徒步群(8) 消息免打扰"), "周末徒步群", requireMemberCount = true))
        assertTrue(groupHeaderMatches(listOf("周末徒步群", "(8) 消息免打扰"), "周末徒步群", requireMemberCount = true))
        assertFalse(groupHeaderMatches(listOf("周末徒步群(8) 二群"), "周末徒步群", requireMemberCount = true))
        assertFalse(groupHeaderMatches(listOf("周末徒步群(1) 消息免打扰"), "周末徒步群", requireMemberCount = true))
    }

    @Test fun exactGroupHeaderAcceptsSpaceAndFixedStatusSuffix() {
        assertTrue(exactGroupHeaderMatches(listOf("盈峰AI投研实习(6) 消息免打扰"), "盈峰AI投研实习"))
        assertTrue(exactGroupHeaderMatches(listOf("盈峰AI投研实习 (6), 已置顶"), "盈峰AI投研实习"))
        assertTrue(exactGroupHeaderMatches(listOf("盈峰AI投研实习", "(6) 消息免打扰"), "盈峰AI投研实习"))
        assertTrue(exactGroupHeaderMatches(listOf("盈峰AI投研实习(6) Muted"), "盈峰AI投研实习"))
    }

    @Test fun exactGroupHeaderRejectsUnsafeStatusAndCountForms() {
        assertFalse(exactGroupHeaderMatches(listOf("盈峰AI投研实习(6) 二群"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("盈峰AI投研实习(6) 测试"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("盈峰AI投研实习(1) 消息免打扰"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("盈峰AI投研实习 消息免打扰"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("其他群(6) 消息免打扰"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("盈峰AI(6) 消息免打扰"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("盈峰AI投研实习(6) 消息免打扰", "其他群(8)"), "盈峰AI投研实习"))
    }

    @Test fun nonConflictingExtraHeaderNeverWidensExactGroupFastPath() {
        val headers = listOf("某个七字界面文本", "盈峰AI投研实习(4)")
        assertFalse(exactGroupHeaderMatches(headers, "盈峰AI投研实习"))
        assertFalse(
            VoiceChatPrepare.hasConflictingGroupHeader(
                headerTexts = headers,
                topBarTexts = headers,
                expectedChat = "盈峰AI投研实习",
            )
        )
    }

    @Test fun otherCountedGroupRemainsAConflict() {
        val headers = listOf("其他群(5)", "盈峰AI投研实习(4)")
        assertTrue(
            VoiceChatPrepare.hasConflictingGroupHeader(
                headerTexts = headers,
                topBarTexts = headers,
                expectedChat = "盈峰AI投研实习",
            )
        )
    }

    @Test fun benignWechatTimeSeparatorsDoNotWidenOrBreakExactGroupMatch() {
        assertTrue(exactGroupHeaderMatches(listOf("16:37", "test666(3)"), "test666"))
        assertTrue(exactGroupHeaderMatches(listOf("昨天 14:40", "盈峰AI投研实习(4)"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("16:37"), "test666"))
        assertFalse(exactGroupHeaderMatches(listOf("其他联系人", "test666(3)"), "test666"))
        assertFalse(exactGroupHeaderMatches(listOf("其他群(5)", "test666(3)"), "test666"))
        assertTrue(
            VoiceChatPrepare.hasConflictingGroupHeader(
                listOf("其他群(5)", "test666(3)"), listOf("其他群(5)", "test666(3)"), "test666"
            )
        )
    }

    @Test fun privateTitleMatchersStayUnchangedForDirectChat() {
        assertTrue(titleNameMatches("盈峰AI投研实习", "盈峰AI投研实习"))
        assertTrue(titleNameMatches("盈峰AI投研实习(6)", "盈峰AI投研实习"))
        assertFalse(titleNameMatches("盈峰AI投研实习 (6)", "盈峰AI投研实习"))
        assertFalse(hasGroupMemberCount("盈峰AI投研实习(6) 消息免打扰"))
        assertFalse(dmHeaderRejectsGroup(listOf("盈峰AI投研实习(6) 消息免打扰")))
        assertTrue(dmAvatarsMatchChat(emptyList(), listOf("盈峰AI投研实习"), "盈峰AI投研实习"))
    }

    @Test fun floatWindowNavigationLabelIsIgnoredWithoutWideningGroupMatch() {
        assertTrue(isNavigationOrUnreadBadge("浮窗"))
        assertTrue(isNavigationOrUnreadBadge("30"))
        assertTrue(exactGroupHeaderMatches(listOf("盈峰AI投研实习(4)", "浮窗", "30"), "盈峰AI投研实习"))
        assertFalse(exactGroupHeaderMatches(listOf("其他群(5)", "浮窗"), "盈峰AI投研实习"))
        assertTrue(
            VoiceChatPrepare.hasConflictingGroupHeader(
                headerTexts = listOf("其他群(5)", "浮窗"),
                topBarTexts = listOf("其他群(5)", "浮窗"),
                expectedChat = "盈峰AI投研实习",
            )
        )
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
