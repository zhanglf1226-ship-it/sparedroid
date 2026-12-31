package io.github.tonieeie.sparedroid

/** 标题被截短后，剩下的开头至少这么多个字才认；太短的开头容易认错同前缀的群。 */
const val MIN_TITLE_PREFIX = 8

private val MEMBER_COUNT = Regex("""\s*[(（](\d+)[)）]$""")
private val TRAILING_ELLIPSIS = Regex("""[….。\s]+$""")
private val AVATAR_SUFFIXES = listOf("头像", "'s profile photo", " profile photo")
private val FIXED_NAVIGATION_LABELS = setOf("返回", "更多信息", "聊天信息", "更多", "Back", "More", "Chat info", "Chat Info")
private val UNREAD_BADGE = Regex("^\\d{1,4}\\+?$")

fun normalizeUiText(raw: String?): String = raw.orEmpty()
    .replace("\u200B", "")
    .replace("\u200C", "")
    .replace("\u200D", "")
    .replace("\uFEFF", "")
    .replace('\u00A0', ' ')
    .replace('\u3000', ' ')
    .trim()

fun isFixedNavigationLabel(raw: String?): Boolean = normalizeUiText(raw) in FIXED_NAVIGATION_LABELS

fun isNavigationOrUnreadBadge(raw: String?): Boolean {
    val text = normalizeUiText(raw)
    return text in FIXED_NAVIGATION_LABELS || UNREAD_BADGE.matches(text)
}

/** 标题末尾是否带有群人数后缀（如 "(8)" 或 "（12）"，且人数 >= 2）。 */
fun hasGroupMemberCount(title: String): Boolean {
    val count = MEMBER_COUNT.find(normalizeUiText(title))?.groupValues?.get(1)?.toIntOrNull() ?: return false
    return count >= 2
}

/**
 * 群聊顶栏硬核验：必须存在与 [chat] 匹配的顶栏标题，且在微信群聊下必须带群人数后缀 "(N)"，
 * 绝不退化为 1:1 单聊的左侧头像匹配，防止同名私聊误收群聊回复。
 */
fun groupHeaderMatches(
    headerTexts: List<String>,
    chat: String,
    requireMemberCount: Boolean = true,
): Boolean {
    if (chat.isBlank() || headerTexts.isEmpty()) return false
    val cleaned = headerTexts.map(::normalizeUiText).filter { it.isNotEmpty() && !isFixedNavigationLabel(it) }
    val hasTitle = cleaned.any { titleNameMatches(it, chat) }
    if (!hasTitle) return false
    return !requireMemberCount || cleaned.any { hasGroupMemberCount(it) }
}

/** 顶栏出现群人数后缀 "(N)"（N >= 2）说明当前页是群聊，不得按 1:1 私聊放行。 */
fun dmHeaderRejectsGroup(headerTexts: List<String>): Boolean =
    headerTexts.any { hasGroupMemberCount(normalizeUiText(it)) }

private val GROUP_COUNT_ONLY = Regex("""^[(（](\d+)[)）]$""")

/**
 * 语音群聊定窗用的精确群标题：归一化后必须等于目标群名，并带 N>=2 的人数后缀。
 * 接受单节点「群名(12)」/「群名（12）」，或拆成「群名」+「(12)」。
 * 不接受截短前缀、无人数后缀的同名私聊、其他群名，也不走头像兜底。
 */
fun exactGroupHeaderMatches(headerTexts: List<String>, chat: String): Boolean {
    val cleanChat = normalizeUiText(chat)
    if (cleanChat.isEmpty()) return false
    val cleaned = headerTexts.map(::normalizeUiText).filter { it.isNotEmpty() && !isNavigationOrUnreadBadge(it) }
    if (cleaned.isEmpty()) return false
    var sawExactName = false
    var sawExactCounted = false
    var sawSplitCount = false
    for (title in cleaned) {
        if (title == cleanChat) {
            sawExactName = true
            continue
        }
        val countOnly = GROUP_COUNT_ONLY.matchEntire(title)
        if (countOnly != null) {
            val count = countOnly.groupValues[1].toIntOrNull() ?: return false
            if (count < 2) return false
            sawSplitCount = true
            continue
        }
        val attached = MEMBER_COUNT.find(title)
        if (attached != null && attached.range.last == title.lastIndex) {
            val stem = normalizeUiText(title.substring(0, attached.range.first))
            val count = attached.groupValues[1].toIntOrNull() ?: return false
            if (stem == cleanChat && count >= 2) {
                sawExactCounted = true
                continue
            }
        }
        return false
    }
    return sawExactCounted || (sawExactName && sawSplitCount)
}

/**
 * 聊天界面标题栏的一行字是不是会话 [chat]。纯函数，不碰界面，方便单独测。
 *
 * - 完全相同，或 "会话名(8)" / "会话名（8）" 这种带成员数的，直接算对上。
 * - 企业微信会把太长的群名截短再显示，例如群「示例城市周末徒步活动报名群」
 *   标题只显示「示例城市周末徒步活动报(21)」。去掉末尾成员数和省略号后，
 *   剩下的若至少 [MIN_TITLE_PREFIX] 个字、比会话名短、且是会话名的开头，也算对上。
 *
 * 分享面板里挑聊天时不用这个，仍然要求完全一致：发错群比发不出去更糟。
 */
fun titleNameMatches(title: String, chat: String): Boolean {
    val t = normalizeUiText(title)
    val c = normalizeUiText(chat)
    if (c.isEmpty() || t.isEmpty()) return false
    if (t == c || t.startsWith("$c(") || t.startsWith("$c（")) return true
    val stem = t.replace(MEMBER_COUNT, "").replace(TRAILING_ELLIPSIS, "")
    return stem.length >= MIN_TITLE_PREFIX && stem.length < c.length && c.startsWith(stem)
}

/**
 * 从微信聊天页头像控件的 contentDescription 提取发送者名字（如 "0xFehling头像" → "0xFehling"）。
 * 非头像节点返回 null。
 */
fun extractAvatarOwner(desc: String?): String? {
    val d = normalizeUiText(desc)
    if (d.isEmpty()) return null
    for (suffix in AVATAR_SUFFIXES) {
        if (d.endsWith(suffix) && d.length > suffix.length) {
            return d.dropLast(suffix.length).trim().ifEmpty { null }
        }
    }
    return null
}

/**
 * 微信 8.0.52+ 在 1:1 单聊页常不把顶栏联系人名暴露成无障碍 TextView，
 * 但左侧收到的消息头像（contentDescription = "<联系人>头像"）仍会完整保留。
 *
 * 严格兜底条件（全部满足才放行，防止群聊或串人误发）：
 *  1. 顶栏操作条内没有不匹配的标题文字（有标题必须走常规标题匹配）；
 *  2. 左侧来信区至少出现 1 个头像，且全部左侧头像均精确属于 [chat]。
 */
fun dmAvatarsMatchChat(
    headerTexts: List<String>,
    leftAvatarOwners: List<String>,
    chat: String,
): Boolean {
    val cleanChat = normalizeUiText(chat)
    if (cleanChat.isEmpty() || leftAvatarOwners.isEmpty()) return false
    if (headerTexts.any { normalizeUiText(it).isNotEmpty() && !isNavigationOrUnreadBadge(it) }) return false
    return leftAvatarOwners.map(::normalizeUiText).all { it == cleanChat }
}
