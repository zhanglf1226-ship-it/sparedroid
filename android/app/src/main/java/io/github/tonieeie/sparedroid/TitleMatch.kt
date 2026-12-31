package io.github.tonieeie.sparedroid

/** 标题被截短后，剩下的开头至少这么多个字才认；太短的开头容易认错同前缀的群。 */
const val MIN_TITLE_PREFIX = 8

private val MEMBER_COUNT = Regex("""\s*[(（](\d+)[)）]$""")
private val TRAILING_ELLIPSIS = Regex("""[….。\s]+$""")
private val AVATAR_SUFFIXES = listOf("头像", "'s profile photo", " profile photo")
private val CHAT_INFO_CONTROL_LABELS = setOf("更多信息", "聊天信息", "Chat info", "Chat Info")
private val FIXED_NAVIGATION_LABELS = setOf("返回", "更多信息", "聊天信息", "更多", "浮窗", "Back", "More", "Chat info", "Chat Info")
private val UNREAD_BADGE = Regex("^\\d{1,4}\\+?$")
private val WECHAT_TIME_SEPARATOR = Regex("""^(?:(?:昨天|前天|星期[一二三四五六日天]|周[一二三四五六日天]|\d{1,2}月\d{1,2}日|\d{4}年\d{1,2}月\d{1,2}日)(?:\s+(?:上午|下午|凌晨|晚上))?(?:\s*\d{1,2}:\d{2})?|(?:(?:上午|下午|凌晨|晚上)\s*)?\d{1,2}:\d{2})$""")

fun normalizeUiText(raw: String?): String = raw.orEmpty()
    .replace("\u200B", "")
    .replace("\u200C", "")
    .replace("\u200D", "")
    .replace("\uFEFF", "")
    .replace('\u00A0', ' ')
    .replace('\u3000', ' ')
    .trim()

/** 微信聊天页右上角「更多信息 / 聊天信息 / Chat info」入口按钮文案（单聊与群聊顶栏定界共用）。 */
fun isChatInfoControlLabel(raw: String?): Boolean = normalizeUiText(raw) in CHAT_INFO_CONTROL_LABELS

/** 节点纵坐标是否真正落入顶栏标题带，防止紧贴顶栏的上滚消息气泡被吸入 `headerTexts`。 */
fun isInHeaderBand(centerY: Int, bottom: Int, headerBottom: Int): Boolean =
    centerY < headerBottom && bottom <= headerBottom + 12

/** 供顶栏定界与聊天标题/头像核验复用的轻量节点投影（纯 JVM 可测）。 */
data class TopBarCandidateNode(
    val text: String?,
    val contentDescription: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * 在顶栏带（`top < 0.15 * screenHeight`）定位右上角「更多信息 / 聊天信息 / Chat info」按钮的底边 `bottom`。
 * 仅采纳位于顶栏右侧（`centerX > 0.72 * screenWidth`）且 `bottom` 落在有效顶栏纵带内的控件，
 * 且优先取 `contentDescription` 命中项，避免聊天气泡或信息页居中标题干扰顶栏下界。
 */
fun locateChatInfoControlBottom(
    nodes: List<TopBarCandidateNode>,
    screenWidth: Int,
    screenHeight: Int,
): Int? {
    if (screenHeight <= 0) return null
    val topBarLimit = (screenHeight * 0.15).toInt()
    val minButtonBottom = (screenHeight * 0.05).toInt()
    val maxBottom = (screenHeight * 0.14).toInt()
    val minRightCenterX = if (screenWidth > 0) (screenWidth * 0.72).toInt() else Int.MIN_VALUE

    var rightDescBottom: Int? = null
    var rightTextBottom: Int? = null
    for (node in nodes) {
        if (node.top >= topBarLimit || node.bottom <= 0) continue
        if (node.centerX <= minRightCenterX) continue
        if (node.bottom !in minButtonBottom..maxBottom) continue
        val descHit = isChatInfoControlLabel(node.contentDescription)
        val textHit = isChatInfoControlLabel(node.text)
        if (descHit) {
            rightDescBottom = rightDescBottom?.let { minOf(it, node.bottom) } ?: node.bottom
        } else if (textHit) {
            rightTextBottom = rightTextBottom?.let { minOf(it, node.bottom) } ?: node.bottom
        }
    }
    return rightDescBottom ?: rightTextBottom
}

/**
 * 单层（visible / occluded）聊天顶栏与微信单聊头像兜底核验纯函数。
 * - 群聊（`expectedGroup == true`）只认顶栏群标题（微信必带人数后缀），绝不走单聊头像兜底；
 * - 私聊（`expectedGroup == false`）顶栏出现群人数后缀即硬拒；
 * - 微信私聊顶栏隐藏标题时，用右上角「更多信息 / 聊天信息 / Chat info」按钮真实底边收紧 `headerBottom`，
 *   仅将真正位于顶栏纵带的非导航/非时间文本纳入 `headerTexts`，隔离紧贴顶栏的上滚消息气泡。
 */
fun evaluateTitleMatchTier(
    nodes: List<TopBarCandidateNode>,
    chat: String,
    expectedGroup: Boolean?,
    isWechat: Boolean,
    screenWidth: Int,
    screenHeight: Int,
): Boolean {
    if (screenWidth <= 0 || screenHeight <= 0) return false
    val topBarLimit = (screenHeight * 0.15).toInt()
    val halfWidth = screenWidth / 2
    val topBarTexts = mutableListOf<String>()
    var hit = false

    for (node in nodes) {
        val txt = normalizeUiText(node.text)
        val descText = normalizeUiText(node.contentDescription)
        if (txt.isEmpty() && descText.isEmpty()) continue
        if (node.top < topBarLimit) {
            if (txt.isNotEmpty()) topBarTexts.add(txt)
            if (descText.isNotEmpty() && descText != txt) topBarTexts.add(descText)
            if (titleNameMatches(txt, chat) || titleNameMatches(descText, chat)) hit = true
        }
    }

    if (expectedGroup == true) {
        return groupHeaderMatches(topBarTexts, chat, requireMemberCount = isWechat)
    }
    if (expectedGroup == false && dmHeaderRejectsGroup(topBarTexts)) {
        return false
    }
    if (hit) return true
    if (!isWechat) return false

    val headerBottom = VoiceChatPrepare.computeHeaderBottom(
        screenHeight,
        locateChatInfoControlBottom(nodes, screenWidth, screenHeight),
    )
    val headerTexts = mutableListOf<String>()
    val leftAvatarOwners = mutableListOf<String>()
    for (node in nodes) {
        val text = normalizeUiText(node.text)
        if (text.isNotEmpty() && isInHeaderBand(node.centerY, node.bottom, headerBottom) && !isBenignHeaderNoise(text)) {
            headerTexts.add(text)
        }
        if (node.centerY >= headerBottom && node.centerX < halfWidth) {
            extractAvatarOwner(node.contentDescription)?.let { leftAvatarOwners.add(it) }
        }
    }
    return dmAvatarsMatchChat(headerTexts, leftAvatarOwners, chat)
}

fun isFixedNavigationLabel(raw: String?): Boolean = normalizeUiText(raw) in FIXED_NAVIGATION_LABELS

fun isNavigationOrUnreadBadge(raw: String?): Boolean {
    val text = normalizeUiText(raw)
    return text in FIXED_NAVIGATION_LABELS || UNREAD_BADGE.matches(text)
}

fun isWechatTimeSeparator(raw: String?): Boolean = WECHAT_TIME_SEPARATOR.matches(normalizeUiText(raw))

fun isBenignHeaderNoise(raw: String?): Boolean {
    val text = normalizeUiText(raw)
    return text.isEmpty() || isNavigationOrUnreadBadge(text) || isWechatTimeSeparator(text)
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
    val hasTitle = cleaned.any { groupHeaderTitleHit(it, chat) }
    if (!hasTitle) return false
    return !requireMemberCount || cleaned.any { hasAllowedGroupMemberCount(it) || hasGroupMemberCount(it) }
}

/** 顶栏出现群人数后缀 "(N)"（N >= 2）说明当前页是群聊，不得按 1:1 私聊放行。 */
fun dmHeaderRejectsGroup(headerTexts: List<String>): Boolean =
    headerTexts.any { hasGroupMemberCount(normalizeUiText(it)) }

private val ATTACHED_GROUP_COUNT = Regex("""^(.*?)[\s]*[(（](\d+)[)）](.*)$""")
private val GROUP_STATUS_SEPARATOR = Regex("""^[\s,，、·•]+""")

/**
 * 微信群顶栏在人数括号后可能附带的固定状态词。只允许这些词的可重复组合，
 * 其它尾巴（二群、测试、任意自定义备注）一律不认。
 */
internal val FIXED_GROUP_STATUS_SUFFIXES = listOf(
    "Do Not Disturb",
    "消息免打扰",
    "已静音",
    "已置顶",
    "已折叠",
    "免打扰",
    "Muted",
    "Pinned",
    "Mute",
    "静音",
    "置顶",
    "折叠",
)

private data class AttachedGroupCount(
    val stem: String,
    val count: Int,
    val tail: String,
)

/** 拆出「群名 + 可选空白 + (N) + 尾巴」。没有人数括号时返回 null。 */
private fun parseAttachedGroupCount(title: String): AttachedGroupCount? {
    val text = normalizeUiText(title)
    val match = ATTACHED_GROUP_COUNT.matchEntire(text) ?: return null
    val count = match.groupValues[2].toIntOrNull() ?: return null
    return AttachedGroupCount(
        stem = normalizeUiText(match.groupValues[1]),
        count = count,
        tail = match.groupValues[3],
    )
}

/** `(N)` 之后只允许空白、逗号、顿号、中点，以及 [FIXED_GROUP_STATUS_SUFFIXES] 的可重复组合。 */
internal fun isAllowedGroupStatusTail(raw: String): Boolean {
    var rest = raw.trim()
    if (rest.isEmpty()) return true
    var consumedStatus = false
    while (rest.isNotEmpty()) {
        val separator = GROUP_STATUS_SEPARATOR.find(rest)
        if (separator != null) {
            rest = rest.substring(separator.value.length)
            if (rest.isEmpty()) return consumedStatus
        }
        val status = FIXED_GROUP_STATUS_SUFFIXES.firstOrNull { rest.startsWith(it, ignoreCase = true) }
            ?: return false
        val after = rest.substring(status.length)
        if (after.isNotEmpty() && after.first().isLetter() && status.all { it.code < 128 }) return false
        rest = after
        consumedStatus = true
    }
    return consumedStatus
}

/** 人数 N>=2，且括号后没有尾巴，或尾巴只含固定微信状态词。 */
internal fun hasAllowedGroupMemberCount(title: String): Boolean {
    val parsed = parseAttachedGroupCount(title) ?: return false
    return parsed.count >= 2 && isAllowedGroupStatusTail(parsed.tail)
}

/**
 * 开群顶栏标题：保留原有 [titleNameMatches]，另外接受群名与人数括号之间的空白，
 * 以及 `(N)` 之后仅跟固定状态尾巴。非白名单尾巴不能靠 `群名(` 前缀蒙混过关。
 */
private fun groupHeaderTitleHit(title: String, chat: String): Boolean {
    val text = normalizeUiText(title)
    val cleanChat = normalizeUiText(chat)
    if (cleanChat.isEmpty() || text.isEmpty()) return false
    val parsed = parseAttachedGroupCount(text)
    if (parsed != null && parsed.stem == cleanChat) {
        return isAllowedGroupStatusTail(parsed.tail)
    }
    if (!titleNameMatches(text, cleanChat)) return false
    if (parsed != null && parsed.stem.isNotEmpty() && !isAllowedGroupStatusTail(parsed.tail)) return false
    return true
}

/**
 * 语音群聊定窗用的精确群标题：归一化后必须等于目标群名，并带 N>=2 的人数后缀。
 * 接受「群名(12)」「群名（12）」「群名 (12)」，以及人数括号后仅跟固定微信状态尾巴；
 * 也接受拆成「群名」+「(12)」或「(12) 消息免打扰」。
 * 不接受截短前缀、无人数后缀的同名私聊、其他群名、非白名单尾巴，也不走头像兜底。
 */
fun exactGroupHeaderMatches(headerTexts: List<String>, chat: String): Boolean {
    val cleanChat = normalizeUiText(chat)
    if (cleanChat.isEmpty()) return false
    val cleaned = headerTexts.map(::normalizeUiText).filterNot(::isBenignHeaderNoise)
    if (cleaned.isEmpty()) return false
    var sawExactName = false
    var sawExactCounted = false
    var sawSplitCount = false
    for (title in cleaned) {
        if (title == cleanChat) {
            sawExactName = true
            continue
        }
        val parsed = parseAttachedGroupCount(title)
        if (parsed == null || parsed.count < 2 || !isAllowedGroupStatusTail(parsed.tail)) return false
        if (parsed.stem.isEmpty()) {
            sawSplitCount = true
            continue
        }
        if (parsed.stem == cleanChat) {
            sawExactCounted = true
            continue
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
