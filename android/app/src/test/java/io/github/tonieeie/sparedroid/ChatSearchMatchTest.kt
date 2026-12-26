package io.github.tonieeie.sparedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSearchMatchTest {

    @Test fun picksUniqueGroupInsideGroupSectionAndIgnoresContactsAndHistory() {
        val rows = listOf(
            ChatSearchMatch.RowItem(0, "联系人", 220, 270),
            ChatSearchMatch.RowItem(1, "Mangrove项目群", 280, 360),
            ChatSearchMatch.RowItem(2, "群聊", 400, 450),
            ChatSearchMatch.RowItem(3, "Mangrove项目群(12)", 460, 540),
            ChatSearchMatch.RowItem(4, "聊天记录", 600, 650),
            ChatSearchMatch.RowItem(5, "Mangrove项目群", 660, 740),
        )
        val out = ChatSearchMatch.pick(rows, "Mangrove项目群", expectedGroup = true, minTop = 180)
        assertEquals(ChatSearchMatch.PickOutcome.Unique(3), out)
    }

    @Test fun rejectsWhenSearchHasOnlyContactsAndNoGroupSection() {
        val rows = listOf(
            ChatSearchMatch.RowItem(0, "联系人", 220, 270),
            ChatSearchMatch.RowItem(1, "Mangrove项目群", 280, 360),
        )
        val out = ChatSearchMatch.pick(rows, "Mangrove项目群", expectedGroup = true, minTop = 180)
        assertTrue(out is ChatSearchMatch.PickOutcome.NotFound)
    }

    @Test fun rejectsAmbiguousDuplicateGroups() {
        val rows = listOf(
            ChatSearchMatch.RowItem(0, "群聊", 220, 270),
            ChatSearchMatch.RowItem(1, "投研群(8)", 290, 360),
            ChatSearchMatch.RowItem(2, "投研群(15)", 420, 490),
        )
        val out = ChatSearchMatch.pick(rows, "投研群", expectedGroup = true, minTop = 180)
        assertEquals(ChatSearchMatch.PickOutcome.Ambiguous(2), out)
    }

    @Test fun picksUniqueChatOnMainListAndRejectsPrefixOnlyMatches() {
        val rows = listOf(
            ChatSearchMatch.RowItem(0, "微信(3)", 80, 140),
            ChatSearchMatch.RowItem(1, "Mangrove项目群测试", 240, 310),
            ChatSearchMatch.RowItem(2, "Mangrove项目群", 380, 450),
        )
        val out = ChatSearchMatch.pick(rows, "Mangrove项目群", expectedGroup = true, minTop = 180)
        assertEquals(ChatSearchMatch.PickOutcome.Unique(2), out)
    }

    @Test fun dmSearchExcludesGroupWithMemberCount() {
        val rows = listOf(
            ChatSearchMatch.RowItem(0, "0xFehling(5)", 260, 330),
        )
        val out = ChatSearchMatch.pick(rows, "0xFehling", expectedGroup = false, minTop = 180)
        assertTrue(out is ChatSearchMatch.PickOutcome.NotFound)
    }
}
