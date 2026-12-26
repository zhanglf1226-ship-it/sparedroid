package io.github.tonieeie.sparedroid

/**
 * Pure, JVM-testable selector for choosing a single unambiguous WeChat/WeCom
 * conversation row from either the main chat list or the in-app search results.
 *
 * Fail-closed invariants:
 * - Never matches editable search boxes or top chrome above [minTop].
 * - When [expectedGroup] is true and a "群聊" / "Group Chats" section header is
 *   present on screen, ONLY rows strictly inside that section are eligible
 *   (excluding "联系人", "聊天记录", "公众号", etc.).
 * - Returns [PickOutcome.Unique] ONLY when exactly one eligible row matches;
 *   0 matches -> [PickOutcome.NotFound], >=2 matches -> [PickOutcome.Ambiguous].
 */
internal object ChatSearchMatch {
    data class RowItem(
        val index: Int,
        val text: String,
        val top: Int,
        val bottom: Int,
    )

    sealed class PickOutcome {
        data class Unique(val index: Int) : PickOutcome()
        object NotFound : PickOutcome()
        data class Ambiguous(val count: Int) : PickOutcome()
    }

    private val GROUP_SECTION_HEADERS = setOf("群聊", "Group Chats", "Group chats")
    private val CONTACT_SECTION_HEADERS = setOf("联系人", "Contacts")
    private val OTHER_SECTION_HEADERS = setOf(
        "最常使用",
        "联系人",
        "Contacts",
        "群聊",
        "Group Chats",
        "Group chats",
        "聊天记录",
        "Chat History",
        "Chat history",
        "公众号",
        "Official Accounts",
        "小程序",
        "Mini Programs",
        "功能",
        "Features",
        "服务",
        "文章",
        "朋友圈",
        "搜一搜",
        "微信客服",
        "企业微信联系人",
        "更多群聊",
        "更多联系人",
    )

    private fun exactChatTextMatches(text: String, chat: String, allowMemberSuffix: Boolean): Boolean {
        val t = text.trim()
        val c = chat.trim()
        if (t.isEmpty() || c.isEmpty()) return false
        if (t == c) return true
        if (!allowMemberSuffix) return false
        return Regex("^" + Regex.escape(c) + "[(（]\\d+[)）]$").matches(t)
    }

    /**
     * Pick the single unambiguous row matching [chat] from visible non-editable [rows].
     */
    fun pick(
        rows: List<RowItem>,
        chat: String,
        expectedGroup: Boolean?,
        minTop: Int = 0,
    ): PickOutcome {
        val target = chat.trim()
        if (target.isEmpty()) return PickOutcome.NotFound

        val visible = rows.filter { it.top >= minTop && it.text.trim().isNotEmpty() }
        if (visible.isEmpty()) return PickOutcome.NotFound

        val allowMemberSuffix = expectedGroup != false

        // Detect section boundaries on search results pages.
        val targetHeaders = when (expectedGroup) {
            true -> GROUP_SECTION_HEADERS
            false -> CONTACT_SECTION_HEADERS
            null -> emptySet()
        }
        val sectionHeader = if (targetHeaders.isNotEmpty()) {
            visible
                .filter { it.text.trim() in targetHeaders }
                .minByOrNull { it.top }
        } else null

        val pool: List<RowItem> = if (sectionHeader != null) {
            val nextHeaderTop = visible
                .filter {
                    it.top > sectionHeader.top &&
                        it.text.trim() in OTHER_SECTION_HEADERS &&
                        it.text.trim() !in targetHeaders
                }
                .minOfOrNull { it.top }
                ?: Int.MAX_VALUE
            visible.filter { it.top >= sectionHeader.bottom - 4 && it.top < nextHeaderTop }
        } else {
            // If we are on a search results screen with explicit "聊天记录"/"联系人" headers
            // when expecting a group, exclude rows strictly under non-group sections.
            if (expectedGroup == true) {
                val forbiddenHeaders = visible
                    .filter { it.text.trim() in OTHER_SECTION_HEADERS && it.text.trim() !in GROUP_SECTION_HEADERS }
                    .sortedBy { it.top }
                if (forbiddenHeaders.isNotEmpty()) {
                    // On a search screen without a "群聊" section at all, no group was returned.
                    return PickOutcome.NotFound
                }
            }
            visible
        }

        val matched = pool.filter { row ->
            val t = row.text.trim()
            if (t in OTHER_SECTION_HEADERS && t != target) return@filter false
            if (expectedGroup == false && hasGroupMemberCount(t)) return@filter false
            exactChatTextMatches(t, target, allowMemberSuffix = allowMemberSuffix)
        }

        // Collapse duplicate text nodes from the same visual row (within 28px vertically).
        val deduped = mutableListOf<RowItem>()
        for (item in matched.sortedBy { it.top }) {
            if (deduped.none { kotlin.math.abs(it.top - item.top) <= 28 }) {
                deduped.add(item)
            }
        }

        return when (deduped.size) {
            0 -> PickOutcome.NotFound
            1 -> PickOutcome.Unique(deduped[0].index)
            else -> PickOutcome.Ambiguous(deduped.size)
        }
    }
}
