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

    @Test fun chatInfoControlLabelRecognizesAllWeChatTopRightVariants() {
        assertTrue(isChatInfoControlLabel("更多信息"))
        assertTrue(isChatInfoControlLabel("聊天信息"))
        assertTrue(isChatInfoControlLabel("Chat info"))
        assertTrue(isChatInfoControlLabel("Chat Info"))
        assertTrue(isChatInfoControlLabel(" \u200B聊天信息 "))
        assertFalse(isChatInfoControlLabel("聊天信息(6)"))
        assertFalse(isChatInfoControlLabel("群聊名称"))
        assertFalse(isChatInfoControlLabel("返回"))
    }

    @Test fun dmChatInfoButtonBoundsIsolatesScrolledBubbleAndUnblocksSendMediaConfirm() {
        // Real Seeker device layout (1080x2520) from 2026-12-31 21:12 CST 0xFehling DM:
        // top-right button has contentDescription="聊天信息" (bottom=254); sending an image pushes
        // an earlier text bubble to y=248..299 (centerY=273 < default 0.11*2520=277).
        val chatInfoBtn = TopBarCandidateNode(
            text = null,
            contentDescription = "聊天信息",
            left = 936,
            top = 126,
            right = 1080,
            bottom = 254,
        )
        val backBtn = TopBarCandidateNode(
            text = null,
            contentDescription = "返回",
            left = 0,
            top = 126,
            right = 144,
            bottom = 254,
        )
        val unreadBadge = TopBarCandidateNode(
            text = "38",
            contentDescription = null,
            left = 144,
            top = 160,
            right = 210,
            bottom = 220,
        )
        val scrolledBubble = TopBarCandidateNode(
            text = "刚才那段总结文字",
            contentDescription = null,
            left = 180,
            top = 248,
            right = 900,
            bottom = 299,
        )
        val timeSeparator = TopBarCandidateNode(
            text = "21:12",
            contentDescription = null,
            left = 460,
            top = 246,
            right = 620,
            bottom = 270,
        )
        val sentImageBubble = TopBarCandidateNode(
            text = null,
            contentDescription = "图片",
            left = 420,
            top = 1120,
            right = 940,
            bottom = 1860,
        )
        val peerAvatar = TopBarCandidateNode(
            text = null,
            contentDescription = "0xFehling头像",
            left = 36,
            top = 310,
            right = 156,
            bottom = 430,
        )

        val nodes = listOf(backBtn, unreadBadge, chatInfoBtn, scrolledBubble, timeSeparator, sentImageBubble, peerAvatar)
        assertEquals(254, locateChatInfoControlBottom(nodes, screenWidth = 1080, screenHeight = 2520))
        assertEquals(254, VoiceChatPrepare.computeHeaderBottom(2520, locateChatInfoControlBottom(nodes, 1080, 2520)))
        assertFalse(isInHeaderBand(scrolledBubble.centerY, scrolledBubble.bottom, headerBottom = 254))

        // Both openChat (chat_not_opened) and post-send sendChatMedia (send_unconfirmed) rely on titleMatches ->
        // evaluateTitleMatchTier; with "聊天信息" bounding headerBottom to 254, the DM verifies cleanly.
        assertTrue(
            evaluateTitleMatchTier(
                nodes = nodes,
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )

        // Even a taller scrolled bubble whose centerY sits above 254 (y=200..299, centerY=249) stays isolated
        // because its bottom (299) exceeds headerBottom + 12 (266).
        val straddlingBubble = TopBarCandidateNode("跨顶栏气泡", null, 180, 200, 900, 299)
        assertTrue(
            evaluateTitleMatchTier(
                nodes = listOf(backBtn, chatInfoBtn, straddlingBubble, peerAvatar),
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )
    }

    @Test fun dmChatInfoHeaderBoundPreservesAllFailClosedAndGroupRedLines() {
        val chatInfoBtn = TopBarCandidateNode(null, "聊天信息", 936, 126, 1080, 254)
        val peerAvatar = TopBarCandidateNode(null, "0xFehling头像", 36, 310, 156, 430)

        // 1. Conflicting real top-bar title inside headerBottom=254 MUST still hard-reject DM.
        val otherContactTitle = TopBarCandidateNode("Alice", null, 240, 150, 520, 220)
        assertFalse(
            evaluateTitleMatchTier(
                nodes = listOf(chatInfoBtn, otherContactTitle, peerAvatar),
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )

        // 2. Wrong, mixed, or missing left avatars MUST still hard-reject DM when title is hidden.
        assertFalse(
            evaluateTitleMatchTier(
                nodes = listOf(chatInfoBtn, TopBarCandidateNode(null, "Alice头像", 36, 310, 156, 430)),
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )
        assertFalse(
            evaluateTitleMatchTier(
                nodes = listOf(chatInfoBtn, peerAvatar, TopBarCandidateNode(null, "Alice头像", 36, 520, 156, 640)),
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )
        assertFalse(
            evaluateTitleMatchTier(
                nodes = listOf(chatInfoBtn),
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )

        // 3. Group member count in top bar MUST still reject DM even with "聊天信息" button & matching avatar.
        val groupTitle = TopBarCandidateNode("0xFehling(6)", null, 240, 150, 620, 220)
        assertFalse(
            evaluateTitleMatchTier(
                nodes = listOf(chatInfoBtn, groupTitle, peerAvatar),
                chat = "0xFehling",
                expectedGroup = false,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )

        // 4. Group chat (expectedGroup=true) with hidden header MUST NOT fall back to avatars;
        // it must still fail titleMatches so verifyOpenedGroupViaChatInfo runs.
        assertFalse(
            evaluateTitleMatchTier(
                nodes = listOf(chatInfoBtn, peerAvatar),
                chat = "0xFehling",
                expectedGroup = true,
                isWechat = true,
                screenWidth = 1080,
                screenHeight = 2520,
            )
        )

        // 5. Chat message bubble or centered chat-info title containing literal "聊天信息" MUST NOT hijack headerBottom.
        val leftMsgBubble = TopBarCandidateNode("聊天信息", null, 180, 260, 420, 320)
        val centeredPageTitle = TopBarCandidateNode("聊天信息", null, 360, 140, 720, 210)
        assertNull(locateChatInfoControlBottom(listOf(leftMsgBubble, centeredPageTitle), 1080, 2520))
        // Right-side contentDescription button beats any right-side literal "聊天信息" message bubble.
        val rightMsgBubble = TopBarCandidateNode("聊天信息", null, 820, 270, 1020, 330)
        assertEquals(254, locateChatInfoControlBottom(listOf(rightMsgBubble, chatInfoBtn), 1080, 2520))
    }
}
