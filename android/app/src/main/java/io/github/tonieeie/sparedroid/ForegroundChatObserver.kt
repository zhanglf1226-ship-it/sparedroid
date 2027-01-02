package io.github.tonieeie.sparedroid

import java.util.UUID
import kotlin.math.abs

/**
 * Inbound message capture channel on the Android device.
 */
enum class InboundSource {
    NOTIFICATION,
    FOREGROUND_A11Y,
}

/**
 * Action to take for an accessibility event with respect to foreground WeChat observation.
 */
enum class ForegroundEventAction {
    NONE,
    RESET_BASELINE,
    SCHEDULE_SCAN,
}

/**
 * Direction of a timeline entry observed inside a foreground WeChat chat screen.
 */
enum class MessageDirection {
    INCOMING,
    OUTGOING,
    SYSTEM,
}

/**
 * Lightweight, pure-Kotlin projection of a node inside the WeChat message list.
 */
data class ChatTextNode(
    val text: String?,
    val contentDescription: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val editable: Boolean = false,
    val clickable: Boolean = false,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * Pure-Kotlin snapshot of a foreground WeChat chat window used for fail-closed
 * identity verification and incremental incoming-message capture.
 */
data class ForegroundChatFrame(
    val windowId: Int,
    val packageName: String?,
    val composerReady: Boolean,
    val screenWidth: Int,
    val screenHeight: Int,
    val headerBottom: Int,
    val composerTop: Int,
    val headerTexts: List<String>,
    val topBarTexts: List<String>,
    val nodes: List<ChatTextNode>,
    val verifiedPrivateChat: String? = null,
)

data class ResolvedForegroundChat(
    val chat: String,
    val isGroup: Boolean,
)

data class TimelineItem(
    val direction: MessageDirection,
    val sender: String,
    val text: String,
)

data class ForegroundEmission(
    val chat: String,
    val isGroup: Boolean,
    val sender: String,
    val text: String,
    val mentioned: Boolean,
    val seq: Long,
    val observedAtMs: Long,
    val sessionId: String = "",
)

/**
 * Thread-safe, consuming cross-channel multiset deduplicator.
 *
 * - Suppresses duplicate delivery of the SAME message arriving across both
 *   [InboundSource.NOTIFICATION] and [InboundSource.FOREGROUND_A11Y] within [windowMs].
 * - Never suppresses consecutive identical messages arriving on the SAME channel
 *   (e.g., a user sending "测试" twice in a row).
 */
class InboundMessageDeduper(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private data class Entry(
        val source: InboundSource,
        val key: String,
        val timestampMs: Long,
    )

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun shouldEmit(
        source: InboundSource,
        chat: String,
        rawText: String,
        isGroup: Boolean,
        nowMs: Long,
    ): Boolean {
        prune(nowMs)
        val key = buildKey(chat, rawText, isGroup) ?: return true
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (item.key == key && item.source != source) {
                iter.remove()
                return false
            }
        }
        entries.addLast(Entry(source, key, nowMs))
        while (entries.size > maxEntries) {
            entries.removeFirst()
        }
        return true
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    private fun prune(nowMs: Long) {
        val cutoff = nowMs - windowMs
        while (entries.isNotEmpty() && entries.first().timestampMs < cutoff) {
            entries.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 15_000L
        const val MAX_ENTRIES = 256

        private val LEADING_NOTIFY_TAGS = Regex("""^(?:\[(?!(?:图片|文件)\])[^\[\]]{1,8}\])+\s*""")

        fun canonicalDedupText(rawText: String, chat: String, isGroup: Boolean): String {
            var cleaned = LEADING_NOTIFY_TAGS.replace(normalizeUiText(rawText), "").trim()
            if (cleaned.isEmpty()) return ""
            if (!isGroup) {
                val cleanChat = normalizeUiText(chat)
                for (sep in listOf(" : ", ": ", "：", ":")) {
                    val idx = cleaned.indexOf(sep)
                    if (idx > 0) {
                        val head = normalizeUiText(cleaned.substring(0, idx))
                        if (head.equals(cleanChat, ignoreCase = true)) {
                            cleaned = cleaned.substring(idx + sep.length).trim()
                        }
                        break
                    }
                }
            } else {
                val idx = cleaned.indexOf(':')
                if (idx > 0) {
                    val head = normalizeUiText(cleaned.substring(0, idx))
                    val tail = cleaned.substring(idx + 1).trim()
                    if (head.isNotEmpty() && tail.isNotEmpty()) {
                        cleaned = "$head: $tail"
                    }
                }
            }
            return norm(cleaned)
        }

        fun buildKey(chat: String, rawText: String, isGroup: Boolean): String? {
            val cleanChat = normalizeUiText(chat).lowercase()
            val cleanText = canonicalDedupText(rawText, chat, isGroup)
            if (cleanChat.isEmpty() || cleanText.isEmpty()) return null
            return "$cleanChat\u001f${if (isGroup) "g" else "d"}\u001f$cleanText"
        }
    }
}

/**
 * Pure-Kotlin observer that safely detects new incoming messages when WeChat
 * remains foreground in ChattingMainUI (where Android suppresses notifications).
 *
 * Security & correctness invariants:
 * - Fail-closed chat identity: rejects unknown, truncated, system, or conflicting headers.
 * - Strict DM vs Group separation: group count/markers never enter the DM path;
 *   DM with multiple distinct left avatars fails closed.
 * - Zero replay: entering/switching/returning from background or CommandRunner seeds
 *   a fresh baseline without emitting existing history; upward scrolls emit nothing.
 * - Self-reply exclusion: right-side bubbles and botName avatars are classified as
 *   OUTGOING anchors (never emitted, while preserving timeline structure for repeated text).
 * - Consecutive identical incoming messages: detected via suffix-prefix timeline diff.
 */
object ForegroundChatObserver {
    val sharedDeduper = InboundMessageDeduper()

    private val IGNORED_CHATS = setOf(
        "wechat",
        "微信",
        "微信团队",
        "微信支付",
        "服务通知",
        "订阅号消息",
        "微信运动",
        "文件传输助手",
        "腾讯新闻",
        "朋友推荐消息",
        "折叠置顶聊天",
        "折叠的群聊",
        "微信安全中心",
        "公众号",
    )

    private val NON_CHAT_PAGE_MARKERS = setOf(
        "聊天信息",
        "chat info",
        "群聊名称",
        "group name",
        "查找聊天记录",
        "search chat history",
        "选择聊天",
        "发起群聊",
        "通讯录",
        "发现",
    )

    private val CHROME_TEXTS = setOf(
        "返回",
        "更多信息",
        "聊天信息",
        "更多",
        "按住说话",
        "按住 说话",
        "切换到按住说话",
        "切换到键盘",
        "表情",
        "更多功能按钮",
        "发送",
        "语音",
        "松开发送",
        "Back",
        "Send",
        "Hold to Talk",
    )

    private val GROUP_COUNT_EXTRACT = Regex("""^(.*?)[\s]*[(（](\d+)[)）](.*)$""")
    private val ONLY_GROUP_COUNT = Regex("""^[(（](\d+)[)）](.*)$""")

    private data class AvatarAnchor(
        val owner: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val isLeft: Boolean,
    ) {
        val centerY: Int get() = (top + bottom) / 2
    }

    private fun isIgnoredChat(name: String): Boolean {
        val clean = normalizeUiText(name).lowercase()
        return clean.isEmpty() || clean in IGNORED_CHATS
    }

    private fun hasTruncatedEllipsis(raw: String): Boolean {
        val clean = normalizeUiText(raw)
        return clean.endsWith("...") || clean.endsWith("…")
    }

    private fun extractGroupStem(header: String): String? {
        val clean = normalizeUiText(header)
        if (clean.isEmpty()) return null
        val only = ONLY_GROUP_COUNT.matchEntire(clean)
        if (only != null) {
            val count = only.groupValues[1].toIntOrNull() ?: 0
            return if (count >= 2 && isAllowedGroupStatusTail(only.groupValues[2])) "" else null
        }
        val match = GROUP_COUNT_EXTRACT.matchEntire(clean) ?: return null
        val count = match.groupValues[2].toIntOrNull() ?: 0
        if (count < 2 || !isAllowedGroupStatusTail(match.groupValues[3])) return null
        return normalizeUiText(match.groupValues[1])
    }

    /**
     * Resolve chat identity and DM/group classification strictly from a foreground frame.
     * Returns null (fail-closed) on any ambiguity, conflict, or non-chat page.
     */
    fun resolveChatFrame(frame: ForegroundChatFrame, botName: String = ""): ResolvedForegroundChat? {
        if (frame.packageName != PrivateShare.WECHAT) return null
        if (!frame.composerReady) return null
        if (frame.screenWidth <= 0 || frame.screenHeight <= 0) return null
        if (frame.composerTop <= frame.headerBottom) return null

        val allTop = (frame.topBarTexts + frame.headerTexts)
            .map(::normalizeUiText)
            .filter { it.isNotEmpty() }
            .distinct()
        if (allTop.any { it.lowercase() in NON_CHAT_PAGE_MARKERS }) return null

        val cleanHeaders = frame.headerTexts
            .map(::normalizeUiText)
            .filterNot(::isBenignHeaderNoise)
            .distinct()

        val leftThreshold = (frame.screenWidth * 0.35).toInt()
        val distinctLeftAvatars = frame.nodes
            .asSequence()
            .filter { !it.editable && it.centerY in frame.headerBottom until frame.composerTop }
            .filter { it.centerX < leftThreshold }
            .mapNotNull { extractAvatarOwner(it.contentDescription) }
            .map(::normalizeUiText)
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

        val isGroupHeader = allTop.any { hasGroupMemberCount(it) || hasAllowedGroupMemberCount(it) } ||
            VoiceChatPrepare.hasGroupMarker(allTop)

        if (isGroupHeader) {
            val stems = mutableSetOf<String>()
            val plainNames = mutableSetOf<String>()
            var sawSplitCount = false
            for (h in cleanHeaders) {
                val stem = extractGroupStem(h)
                if (stem != null) {
                    if (stem.isEmpty()) sawSplitCount = true else stems.add(stem)
                } else {
                    plainNames.add(h)
                }
            }
            val candidate = when {
                stems.size == 1 && plainNames.isEmpty() -> stems.single()
                stems.isEmpty() && sawSplitCount && plainNames.size == 1 -> plainNames.single()
                else -> null
            } ?: return null

            if (hasTruncatedEllipsis(candidate) || isIgnoredChat(candidate)) return null
            return ResolvedForegroundChat(chat = candidate, isGroup = true)
        }

        // 1:1 DM path: fail closed if multiple non-benign headers or conflicting left avatars.
        if (cleanHeaders.size > 1) return null
        if (cleanHeaders.size == 1) {
            val headerName = cleanHeaders.single()
            if (hasTruncatedEllipsis(headerName) || isIgnoredChat(headerName)) return null
            if (distinctLeftAvatars.any { it != headerName }) return null
            return ResolvedForegroundChat(chat = headerName, isGroup = false)
        }

        // Hidden header (e.g. WeChat 8.0.52+): NEVER infer a 1:1 DM from a single
        // visible left avatar alone, because a group chat with hidden header and only
        // one visible speaker on screen looks identical. Require an explicit ChatInfo
        // proof (verifiedPrivateChat) bound to this unbroken foreground window.
        val verifiedPrivate = normalizeUiText(frame.verifiedPrivateChat)
        if (verifiedPrivate.isEmpty() || hasTruncatedEllipsis(verifiedPrivate) || isIgnoredChat(verifiedPrivate)) {
            return null
        }
        val cleanBot = normalizeUiText(botName)
        if (cleanBot.isNotEmpty() && verifiedPrivate == cleanBot) return null
        if (distinctLeftAvatars.any { it != verifiedPrivate }) return null
        return ResolvedForegroundChat(chat = verifiedPrivate, isGroup = false)
    }

    /**
     * Extract ordered timeline items (INCOMING, OUTGOING, SYSTEM) from the message list area.
     */
    fun extractTimeline(
        frame: ForegroundChatFrame,
        resolved: ResolvedForegroundChat,
        botName: String = "",
    ): List<TimelineItem> {
        val cleanBot = normalizeUiText(botName)
        val leftAvatarMaxX = (frame.screenWidth * 0.35).toInt()
        val rightAvatarMinX = (frame.screenWidth * 0.65).toInt()
        val incomingMaxLeft = (frame.screenWidth * 0.65).toInt()
        val outgoingMinCenterX = (frame.screenWidth * 0.56).toInt()
        val outgoingMinLeft = (frame.screenWidth * 0.25).toInt()
        val centerMinX = (frame.screenWidth * 0.32).toInt()
        val centerMaxX = (frame.screenWidth * 0.68).toInt()
        val maxAvatarVerticalDelta = maxOf(160, (frame.screenHeight * 0.14).toInt())

        val messageNodes = frame.nodes
            .filter { !it.editable && it.centerY in frame.headerBottom until frame.composerTop }
            .sortedWith(compareBy<ChatTextNode>({ it.top }, { it.left }))

        val avatars = mutableListOf<AvatarAnchor>()
        for (node in messageNodes) {
            val owner = extractAvatarOwner(node.contentDescription)?.let(::normalizeUiText)?.ifEmpty { null }
                ?: continue
            when {
                node.centerX < leftAvatarMaxX ->
                    avatars.add(AvatarAnchor(owner, node.left, node.top, node.right, node.bottom, isLeft = true))
                node.centerX > rightAvatarMinX ->
                    avatars.add(AvatarAnchor(owner, node.left, node.top, node.right, node.bottom, isLeft = false))
            }
        }

        fun nearestAvatar(node: ChatTextNode): AvatarAnchor? {
            var best: AvatarAnchor? = null
            var bestScore = Int.MAX_VALUE
            for (av in avatars) {
                val verticalOverlap = node.top <= av.bottom + 40 && node.bottom >= av.top - 40
                val dist = if (verticalOverlap) {
                    abs(node.top - av.top)
                } else {
                    minOf(abs(node.top - av.bottom), abs(av.top - node.bottom)) + 80
                }
                if (dist > maxAvatarVerticalDelta) continue
                // Prefer avatar positioned near or above the bubble top.
                val penalty = if (av.top > node.bottom + 24) 120 else 0
                val score = dist + penalty
                if (score < bestScore) {
                    bestScore = score
                    best = av
                }
            }
            return best
        }

        val items = mutableListOf<TimelineItem>()
        val seenPositions = mutableSetOf<String>()

        for (node in messageNodes) {
            val text = normalizeUiText(node.text)
            if (text.isEmpty()) continue
            val posKey = "${node.top}|${node.left}|$text"
            if (!seenPositions.add(posKey)) continue

            if (isWechatTimeSeparator(text) &&
                node.centerX in centerMinX..centerMaxX &&
                avatars.none { av -> node.top <= av.bottom && node.bottom >= av.top }
            ) {
                items.add(TimelineItem(MessageDirection.SYSTEM, "", text))
                continue
            }

            val avatar = nearestAvatar(node)
            if (avatar == null) {
                if (text in CHROME_TEXTS) continue
                if (node.centerX in centerMinX..centerMaxX) {
                    items.add(TimelineItem(MessageDirection.SYSTEM, "", text))
                } else if (node.centerX > outgoingMinCenterX && node.left > outgoingMinLeft) {
                    items.add(TimelineItem(MessageDirection.OUTGOING, cleanBot, text))
                }
                continue
            }

            // Right-side avatar or bot's own avatar is always OUTGOING (never emitted).
            val isSelfAvatar = !avatar.isLeft || (cleanBot.isNotEmpty() && avatar.owner == cleanBot)
            if (isSelfAvatar) {
                items.add(TimelineItem(MessageDirection.OUTGOING, avatar.owner, text))
                continue
            }

            // Clearly right-aligned bubble even if a left avatar happens to sit nearby vertically.
            if (node.centerX > outgoingMinCenterX && node.left > outgoingMinLeft && node.left > avatar.right + 120) {
                items.add(TimelineItem(MessageDirection.OUTGOING, cleanBot, text))
                continue
            }

            if (node.left >= incomingMaxLeft) continue

            // In group chats, WeChat renders a small sender nickname TextView above the bubble.
            if (resolved.isGroup && text == avatar.owner && node.top <= avatar.top + 36) {
                continue
            }

            val sender = if (resolved.isGroup) avatar.owner else resolved.chat
            items.add(TimelineItem(MessageDirection.INCOMING, sender, text))
        }

        return items
    }

    /**
     * Compute newly appended timeline items by sequence-aware suffix-prefix overlap.
     *
     * - Detects consecutive identical incoming messages (including back-to-back or separated
     *   by outgoing replies / timestamps).
     * - Never replays existing history on upward scroll or disjoint screen transitions.
     */
    fun diffNewTail(
        previous: List<TimelineItem>,
        current: List<TimelineItem>,
    ): List<TimelineItem> {
        if (previous.isEmpty() || current.isEmpty()) return emptyList()

        val maxOverlap = minOf(previous.size, current.size)
        var forwardOverlap = 0
        for (k in maxOverlap downTo 1) {
            if (previous.subList(previous.size - k, previous.size) == current.subList(0, k)) {
                forwardOverlap = k
                break
            }
        }

        var backwardOverlap = 0
        for (u in maxOverlap downTo 1) {
            if (previous.subList(0, u) == current.subList(current.size - u, current.size)) {
                backwardOverlap = u
                break
            }
        }

        // Upward scroll (older messages entered at top, previous messages shifted down).
        if (backwardOverlap > forwardOverlap) {
            return emptyList()
        }

        if (forwardOverlap > 0) {
            return if (forwardOverlap < current.size) {
                current.subList(forwardOverlap, current.size)
            } else {
                emptyList()
            }
        }

        // Handle keyboard dismiss / viewport expansion where the entire previous window
        // reappears contiguously inside the taller current viewport.
        if (previous.size >= 2 && current.size > previous.size) {
            for (start in (current.size - previous.size) downTo 0) {
                if (current.subList(start, start + previous.size) == previous) {
                    val after = start + previous.size
                    return if (after < current.size) current.subList(after, current.size) else emptyList()
                }
            }
        }

        // Disjoint screen / scroll jump: do not replay.
        return emptyList()
    }

    private fun isMentionPrefixBoundary(ch: Char): Boolean {
        if (ch.isWhitespace() || Character.isSpaceChar(ch) || ch in NORM_WS) return true
        if (ch.isLetterOrDigit()) return false
        return ch !in setOf('_', '.', '-', '+', '%')
    }

    private fun isMentionSuffixBoundary(ch: Char): Boolean =
        ch.isWhitespace() || Character.isSpaceChar(ch) || ch in NORM_WS

    /**
     * Exact boundary-aware check for `@botName` inside a foreground group chat bubble.
     *
     * Rejects substring collisions such as `@bot2`, `@bot_dev`, `@bot小助手`, email-like
     * `foo@bot`, and plain-text phrases containing `@我` or `[有人@我]`.
     */
    fun isGroupMentioned(text: String, botName: String): Boolean {
        val clean = normalizeUiText(text)
        val cleanBot = normalizeUiText(botName)
        if (clean.isEmpty() || cleanBot.isEmpty()) return false
        val needle = "@$cleanBot"
        var searchFrom = 0
        while (searchFrom <= clean.length - needle.length) {
            val idx = clean.indexOf(needle, startIndex = searchFrom)
            if (idx < 0) return false
            val beforeOk = idx == 0 || isMentionPrefixBoundary(clean[idx - 1])
            val end = idx + needle.length
            val afterOk = end == clean.length || isMentionSuffixBoundary(clean[end])
            if (beforeOk && afterOk) return true
            searchFrom = idx + 1
        }
        return false
    }

    /**
     * Exact boundary-aware mention check for system notification fields
     * (`text`, `big_text`, `ticker`).
     *
     * Uses the same prefix/suffix token-boundary rules as [isGroupMentioned] so
     * substring collisions (`@bot2`, `@bot_dev`, `@bot小助手`, `foo@bot`) and
     * plain-text `@我们` / `@我` / `[有人@我]` never set `mentioned=true`.
     */
    fun isNotificationMentioned(texts: Iterable<String?>, botName: String): Boolean {
        if (normalizeUiText(botName).isEmpty()) return false
        return texts.any { raw -> raw != null && isGroupMentioned(raw, botName) }
    }

    /**
     * Decide whether an accessibility event should schedule a foreground WeChat scan
     * or reset the foreground baseline (including when switching to another controlled
     * app such as WeCom).
     */
    fun classifyAccessibilityEvent(
        packageName: String?,
        controlledApps: Set<String>,
        isWindowStateChanged: Boolean,
        isContentOrScrollChanged: Boolean,
        wechatWindowPresent: Boolean,
    ): ForegroundEventAction {
        if (packageName.isNullOrEmpty()) return ForegroundEventAction.NONE
        if (packageName == PrivateShare.WECHAT) {
            return if (isWindowStateChanged || isContentOrScrollChanged) {
                ForegroundEventAction.SCHEDULE_SCAN
            } else {
                ForegroundEventAction.NONE
            }
        }
        if (packageName in controlledApps) {
            return if (isWindowStateChanged || !wechatWindowPresent) {
                ForegroundEventAction.RESET_BASELINE
            } else {
                ForegroundEventAction.NONE
            }
        }
        return if (isWindowStateChanged && !wechatWindowPresent) {
            ForegroundEventAction.RESET_BASELINE
        } else {
            ForegroundEventAction.NONE
        }
    }
}

/**
 * Stateful tracker for foreground WeChat chat observation across accessibility frames.
 */
class ForegroundChatTracker(
    private val deduper: InboundMessageDeduper = ForegroundChatObserver.sharedDeduper,
    val sessionId: String = UUID.randomUUID().toString().replace("-", "").take(12),
) {
    private var activeKey: String? = null
    private var baseline: List<TimelineItem> = emptyList()
    private var nextSeq: Long = 1L

    @Synchronized
    fun reset() {
        activeKey = null
        baseline = emptyList()
    }

    @Synchronized
    fun onForegroundLeft() {
        reset()
    }

    @Synchronized
    fun onCommandBusy() {
        reset()
    }

    @Synchronized
    fun observe(
        frame: ForegroundChatFrame,
        botName: String,
        nowMs: Long,
    ): List<ForegroundEmission> {
        val resolved = ForegroundChatObserver.resolveChatFrame(frame, botName)
        if (resolved == null) {
            reset()
            return emptyList()
        }

        val timeline = ForegroundChatObserver.extractTimeline(frame, resolved, botName)
        val key = "${frame.windowId}|${resolved.isGroup}|${resolved.chat}"
        if (key != activeKey) {
            activeKey = key
            baseline = timeline
            return emptyList()
        }

        val newTail = ForegroundChatObserver.diffNewTail(baseline, timeline)
        baseline = timeline
        if (newTail.isEmpty()) return emptyList()

        val emissions = mutableListOf<ForegroundEmission>()
        for (item in newTail) {
            if (item.direction != MessageDirection.INCOMING) continue
            val mentioned = if (resolved.isGroup) {
                ForegroundChatObserver.isGroupMentioned(item.text, botName)
            } else {
                false
            }
            if (resolved.isGroup && !mentioned) continue

            val payloadText = if (resolved.isGroup && item.sender.isNotEmpty()) {
                "${item.sender}: ${item.text}"
            } else {
                item.text
            }
            if (!deduper.shouldEmit(
                    source = InboundSource.FOREGROUND_A11Y,
                    chat = resolved.chat,
                    rawText = payloadText,
                    isGroup = resolved.isGroup,
                    nowMs = nowMs,
                )
            ) {
                continue
            }

            emissions.add(
                ForegroundEmission(
                    chat = resolved.chat,
                    isGroup = resolved.isGroup,
                    sender = item.sender,
                    text = payloadText,
                    mentioned = mentioned,
                    seq = nextSeq++,
                    observedAtMs = nowMs,
                    sessionId = sessionId,
                )
            )
        }
        return emissions
    }
}
