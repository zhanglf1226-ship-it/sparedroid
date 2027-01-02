package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class ForegroundChatObserverTest {

    private val screenW = 1080
    private val screenH = 2400
    private val headerBottom = 260
    private val composerTop = 2120

    private fun leftAvatar(owner: String, top: Int): ChatTextNode = ChatTextNode(
        text = null,
        contentDescription = "${owner}头像",
        left = 36,
        top = top,
        right = 148,
        bottom = top + 112,
    )

    private fun rightAvatar(owner: String, top: Int): ChatTextNode = ChatTextNode(
        text = null,
        contentDescription = "${owner}头像",
        left = 932,
        top = top,
        right = 1044,
        bottom = top + 112,
    )

    private fun incomingBubble(text: String, top: Int): ChatTextNode = ChatTextNode(
        text = text,
        contentDescription = null,
        left = 172,
        top = top + 10,
        right = 640,
        bottom = top + 102,
    )

    private fun outgoingBubble(text: String, top: Int): ChatTextNode = ChatTextNode(
        text = text,
        contentDescription = null,
        left = 440,
        top = top + 10,
        right = 908,
        bottom = top + 102,
    )

    private fun groupSenderLabel(sender: String, top: Int): ChatTextNode = ChatTextNode(
        text = sender,
        contentDescription = null,
        left = 172,
        top = top,
        right = 360,
        bottom = top + 34,
    )

    private fun timeSeparator(label: String, top: Int): ChatTextNode = ChatTextNode(
        text = label,
        contentDescription = null,
        left = 450,
        top = top,
        right = 630,
        bottom = top + 40,
    )

    private fun frame(
        windowId: Int = 10,
        packageName: String? = PrivateShare.WECHAT,
        composerReady: Boolean = true,
        headerTexts: List<String> = emptyList(),
        topBarTexts: List<String> = headerTexts,
        nodes: List<ChatTextNode> = emptyList(),
        verifiedPrivateChat: String? = null,
    ): ForegroundChatFrame = ForegroundChatFrame(
        windowId = windowId,
        packageName = packageName,
        composerReady = composerReady,
        screenWidth = screenW,
        screenHeight = screenH,
        headerBottom = headerBottom,
        composerTop = composerTop,
        headerTexts = headerTexts,
        topBarTexts = topBarTexts,
        nodes = nodes,
        verifiedPrivateChat = verifiedPrivateChat,
    )

    @Test
    fun baselineSeedingNeverReplaysOldMessages() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val initial = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("昨天旧消息1", 400),
                rightAvatar("Zzzlf", 560),
                outgoingBubble("好的", 560),
                leftAvatar("0xFehling", 720),
                incomingBubble("昨天旧消息2", 720),
            ),
        )
        // First observation seeds baseline: zero emissions.
        assertEquals(emptyList<ForegroundEmission>(), tracker.observe(initial, "Zzzlf", 1_000L))
        // Repeated identical frame: still zero emissions.
        assertEquals(emptyList<ForegroundEmission>(), tracker.observe(initial, "Zzzlf", 2_000L))
    }

    @Test
    fun capturesNewIncomingAndIgnoresOwnOutgoingReplies() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val f1 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("历史消息", 400),
            ),
        )
        assertTrue(tracker.observe(f1, "Zzzlf", 1_000L).isEmpty())

        // Bot sends an outgoing reply -> must NOT emit.
        val f2 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("历史消息", 400),
                rightAvatar("Zzzlf", 560),
                outgoingBubble("收到，处理中", 560),
            ),
        )
        assertTrue(tracker.observe(f2, "Zzzlf", 2_000L).isEmpty())

        // User sends a new incoming message -> emitted once.
        val f3 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("历史消息", 400),
                rightAvatar("Zzzlf", 560),
                outgoingBubble("收到，处理中", 560),
                leftAvatar("0xFehling", 720),
                incomingBubble("现在测试一下", 720),
            ),
        )
        val emitted = tracker.observe(f3, "Zzzlf", 3_000L)
        assertEquals(1, emitted.size)
        assertEquals("0xFehling", emitted[0].chat)
        assertFalse(emitted[0].isGroup)
        assertEquals("现在测试一下", emitted[0].text)
        assertFalse(emitted[0].mentioned)
        assertEquals(1L, emitted[0].seq)
    }

    @Test
    fun consecutiveIdenticalMessagesAreBothCaptured() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val f0 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 360),
                incomingBubble("旧消息", 360),
            ),
        )
        assertTrue(tracker.observe(f0, "Zzzlf", 1_000L).isEmpty())

        // First "测试"
        val f1 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 360),
                incomingBubble("旧消息", 360),
                leftAvatar("0xFehling", 520),
                incomingBubble("测试", 520),
            ),
        )
        val e1 = tracker.observe(f1, "Zzzlf", 2_000L)
        assertEquals(1, e1.size)
        assertEquals("测试", e1[0].text)
        assertEquals(1L, e1[0].seq)

        // Second consecutive identical "测试"
        val f2 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 360),
                incomingBubble("旧消息", 360),
                leftAvatar("0xFehling", 520),
                incomingBubble("测试", 520),
                leftAvatar("0xFehling", 680),
                incomingBubble("测试", 680),
            ),
        )
        val e2 = tracker.observe(f2, "Zzzlf", 4_000L)
        assertEquals(1, e2.size)
        assertEquals("测试", e2[0].text)
        assertEquals(2L, e2[0].seq)

        // Bot replies, then user sends a third identical "测试" while viewport shifts up by 1
        val f3 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 360),
                incomingBubble("测试", 360),
                leftAvatar("0xFehling", 520),
                incomingBubble("测试", 520),
                rightAvatar("Zzzlf", 680),
                outgoingBubble("收到了", 680),
                leftAvatar("0xFehling", 840),
                incomingBubble("测试", 840),
            ),
        )
        val e3 = tracker.observe(f3, "Zzzlf", 6_000L)
        assertEquals(1, e3.size)
        assertEquals("测试", e3[0].text)
        assertEquals(3L, e3[0].seq)
    }

    @Test
    fun upwardScrollNeverReplaysOldMessages() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val f1 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("消息3", 400),
                leftAvatar("0xFehling", 560),
                incomingBubble("消息4", 560),
                leftAvatar("0xFehling", 720),
                incomingBubble("消息5", 720),
            ),
        )
        assertTrue(tracker.observe(f1, "Zzzlf", 1_000L).isEmpty())

        // User scrolls UP to read older history -> shifted down, must NOT emit.
        val scrolledUp = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("消息1", 400),
                leftAvatar("0xFehling", 560),
                incomingBubble("消息2", 560),
                leftAvatar("0xFehling", 720),
                incomingBubble("消息3", 720),
            ),
        )
        assertTrue(tracker.observe(scrolledUp, "Zzzlf", 2_000L).isEmpty())

        // Completely disjoint history jump -> must NOT emit.
        val jumped = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("上周A", 400),
                leftAvatar("0xFehling", 560),
                incomingBubble("上周B", 560),
            ),
        )
        assertTrue(tracker.observe(jumped, "Zzzlf", 3_000L).isEmpty())
    }

    @Test
    fun foregroundBackgroundAndCommandBusyResetBaselineWithoutReplay() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val dmFrame = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("旧消息", 400),
                leftAvatar("0xFehling", 560),
                incomingBubble("最新消息", 560),
            ),
        )
        assertTrue(tracker.observe(dmFrame, "Zzzlf", 1_000L).isEmpty())

        // Leave foreground (Home/Standby) and re-enter -> re-seeds baseline, no replay.
        tracker.onForegroundLeft()
        assertTrue(tracker.observe(dmFrame, "Zzzlf", 2_000L).isEmpty())

        // CommandRunner busy -> resets baseline; returning to screen after command does not replay.
        tracker.onCommandBusy()
        val afterCommand = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("旧消息", 400),
                leftAvatar("0xFehling", 560),
                incomingBubble("最新消息", 560),
                rightAvatar("Zzzlf", 720),
                outgoingBubble("机器人回复", 720),
            ),
        )
        assertTrue(tracker.observe(afterCommand, "Zzzlf", 3_000L).isEmpty())

        // Next genuinely new incoming message IS captured.
        val nextIncoming = frame(
            headerTexts = listOf("0xFehling"),
            nodes = afterCommand.nodes + listOf(
                leftAvatar("0xFehling", 880),
                incomingBubble("后续新消息", 880),
            ),
        )
        val emitted = tracker.observe(nextIncoming, "Zzzlf", 4_000L)
        assertEquals(1, emitted.size)
        assertEquals("后续新消息", emitted[0].text)
    }

    @Test
    fun hiddenHeaderRequiresVerifiedPrivateProofAndNeverMisclassifiesSingleSpeakerGroup() {
        // Hidden header with a single left avatar and NO ChatInfo proof MUST fail closed
        // (a group chat with hidden header and one visible speaker looks identical).
        val unverifiedHidden = frame(
            headerTexts = emptyList(),
            topBarTexts = listOf("返回", "更多信息"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("hi", 400),
                rightAvatar("Zzzlf", 560),
                outgoingBubble("hello", 560),
            ),
        )
        assertNull(ForegroundChatObserver.resolveChatFrame(unverifiedHidden, "Zzzlf"))

        // With explicit ChatInfo verification for this unbroken window and matching avatar -> resolves as DM.
        val verifiedHiddenDm = unverifiedHidden.copy(verifiedPrivateChat = "0xFehling")
        assertEquals(
            ResolvedForegroundChat("0xFehling", isGroup = false),
            ForegroundChatObserver.resolveChatFrame(verifiedHiddenDm, "Zzzlf"),
        )

        // Even with verifiedPrivateChat set, a conflicting left avatar fails closed.
        val verifiedWithOtherAvatar = frame(
            headerTexts = emptyList(),
            topBarTexts = listOf("返回", "更多信息"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("hi", 400),
                leftAvatar("Bob", 560),
                incomingBubble("yo", 560),
            ),
            verifiedPrivateChat = "0xFehling",
        )
        assertNull(ForegroundChatObserver.resolveChatFrame(verifiedWithOtherAvatar, "Zzzlf"))

        // Header name conflicts with left avatar -> fail closed!
        val conflict = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("Stranger", 400),
                incomingBubble("spoof", 400),
            ),
        )
        assertNull(ForegroundChatObserver.resolveChatFrame(conflict, "Zzzlf"))

        // System chats rejected.
        val sysChat = frame(
            headerTexts = listOf("微信团队"),
            nodes = listOf(leftAvatar("微信团队", 400), incomingBubble("公告", 400)),
        )
        assertNull(ForegroundChatObserver.resolveChatFrame(sysChat, "Zzzlf"))
    }

    @Test
    fun groupIsolationRequiresGroupHeaderAndMention() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val baseGroup = frame(
            headerTexts = listOf("研发群(8)"),
            nodes = listOf(
                leftAvatar("Alice", 400),
                groupSenderLabel("Alice", 400),
                incomingBubble("大家好", 436),
            ),
        )
        assertTrue(tracker.observe(baseGroup, "Zzzlf", 1_000L).isEmpty())

        // Non-mentioned group message -> NOT emitted (preserves group isolation).
        val nonMention = frame(
            headerTexts = listOf("研发群(8)"),
            nodes = baseGroup.nodes + listOf(
                leftAvatar("Bob", 600),
                groupSenderLabel("Bob", 600),
                incomingBubble("午饭吃什么", 636),
            ),
        )
        assertTrue(tracker.observe(nonMention, "Zzzlf", 2_000L).isEmpty())

        // Mentioned group message -> emitted with isGroup=true, mentioned=true, sender prefix,
        // and sender nickname TextView itself is not emitted as a separate message.
        val mentioned = frame(
            headerTexts = listOf("研发群(8)"),
            nodes = nonMention.nodes + listOf(
                leftAvatar("Alice", 800),
                groupSenderLabel("Alice", 800),
                incomingBubble("@Zzzlf 看下状态", 836),
            ),
        )
        val emitted = tracker.observe(mentioned, "Zzzlf", 3_000L)
        assertEquals(1, emitted.size)
        assertEquals("研发群", emitted[0].chat)
        assertTrue(emitted[0].isGroup)
        assertTrue(emitted[0].mentioned)
        assertEquals("Alice", emitted[0].sender)
        assertEquals("Alice: @Zzzlf 看下状态", emitted[0].text)

        // Truncated group header fails closed (cannot safely verify group name).
        val truncatedGroup = frame(
            headerTexts = listOf("超长群名被截断...(12)"),
            nodes = mentioned.nodes,
        )
        assertNull(ForegroundChatObserver.resolveChatFrame(truncatedGroup, "Zzzlf"))
    }

    @Test
    fun crossChannelConcurrentDedupSuppressesDuplicateButKeepsConsecutiveIdentical() {
        val deduper = InboundMessageDeduper(windowMs = 15_000L)

        // 1. Notification arrives first; foreground a11y sees the same message 650ms later -> suppressed.
        assertTrue(
            deduper.shouldEmit(InboundSource.NOTIFICATION, "0xFehling", "[2条] 0xFehling: 测试", false, 10_000L)
        )
        assertFalse(
            deduper.shouldEmit(InboundSource.FOREGROUND_A11Y, "0xFehling", "测试", false, 10_650L)
        )

        // 2. Second identical "测试" arrives purely in foreground -> NOT suppressed!
        assertTrue(
            deduper.shouldEmit(InboundSource.FOREGROUND_A11Y, "0xFehling", "测试", false, 12_000L)
        )

        // 3. Third identical "测试" arrives purely in foreground -> NOT suppressed!
        assertTrue(
            deduper.shouldEmit(InboundSource.FOREGROUND_A11Y, "0xFehling", "测试", false, 14_000L)
        )

        // 4. Reverse race: foreground a11y emits first, delayed notification arrives -> suppressed.
        assertTrue(
            deduper.shouldEmit(InboundSource.FOREGROUND_A11Y, "研发群", "Alice: @Zzzlf 查日志", true, 20_000L)
        )
        assertFalse(
            deduper.shouldEmit(InboundSource.NOTIFICATION, "研发群", "[有人@我]Alice : @Zzzlf 查日志", true, 20_300L)
        )

        // 5. After window expires, cross-channel event is accepted again.
        assertTrue(
            deduper.shouldEmit(InboundSource.NOTIFICATION, "0xFehling", "窗口后测试", false, 30_000L)
        )
        assertTrue(
            deduper.shouldEmit(InboundSource.FOREGROUND_A11Y, "0xFehling", "窗口后测试", false, 46_000L)
        )
    }

    @Test
    fun timestampHeadersActAsAnchorsWithoutEmittingWhileTimeTextBubbleStillCaptures() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val f1 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                timeSeparator("00:25", 320),
                leftAvatar("0xFehling", 400),
                incomingBubble("第一条", 400),
            ),
        )
        assertTrue(tracker.observe(f1, "Zzzlf", 1_000L).isEmpty())

        val f2 = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                timeSeparator("00:25", 320),
                leftAvatar("0xFehling", 400),
                incomingBubble("第一条", 400),
                timeSeparator("00:31", 540),
                leftAvatar("0xFehling", 620),
                incomingBubble("12:30", 620),
            ),
        )
        val emitted = tracker.observe(f2, "Zzzlf", 2_000L)
        assertEquals(1, emitted.size)
        assertEquals("12:30", emitted[0].text)
    }

    @Test
    fun groupMentionRequiresExactTokenBoundaries() {
        assertTrue(ForegroundChatObserver.isGroupMentioned("@Zzzlf 看下状态", "Zzzlf"))
        assertTrue(ForegroundChatObserver.isGroupMentioned("@Zzzlf\u2005看下状态", "Zzzlf"))
        assertTrue(ForegroundChatObserver.isGroupMentioned("@Zzzlf", "Zzzlf"))
        assertTrue(ForegroundChatObserver.isGroupMentioned("@Alice @Zzzlf 看下", "Zzzlf"))
        assertTrue(ForegroundChatObserver.isGroupMentioned("你好，@Zzzlf 看看", "Zzzlf"))
        assertTrue(ForegroundChatObserver.isGroupMentioned("@Zzzlf2 @Zzzlf 看看", "Zzzlf"))

        // Substring collisions, emails, and plain "@我" / "[有人@我]" text MUST NOT match.
        assertFalse(ForegroundChatObserver.isGroupMentioned("@Zzzlf2 看下状态", "Zzzlf"))
        assertFalse(ForegroundChatObserver.isGroupMentioned("@Zzzlf_dev 看下状态", "Zzzlf"))
        assertFalse(ForegroundChatObserver.isGroupMentioned("@Zzzlf小助手 看下状态", "Zzzlf"))
        assertFalse(ForegroundChatObserver.isGroupMentioned("foo@Zzzlf 看下状态", "Zzzlf"))
        assertFalse(ForegroundChatObserver.isGroupMentioned("别@我了", "Zzzlf"))
        assertFalse(ForegroundChatObserver.isGroupMentioned("手机弹了[有人@我]", "Zzzlf"))
        assertFalse(ForegroundChatObserver.isGroupMentioned("@Zzzlf 看下状态", ""))

        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val baseGroup = frame(
            headerTexts = listOf("研发群(8)"),
            nodes = listOf(
                leftAvatar("Alice", 400),
                groupSenderLabel("Alice", 400),
                incomingBubble("大家好", 436),
            ),
        )
        assertTrue(tracker.observe(baseGroup, "Zzzlf", 1_000L).isEmpty())

        val falseMention = frame(
            headerTexts = listOf("研发群(8)"),
            nodes = baseGroup.nodes + listOf(
                leftAvatar("Bob", 600),
                groupSenderLabel("Bob", 600),
                incomingBubble("@Zzzlf2 别@我了", 636),
            ),
        )
        assertTrue(tracker.observe(falseMention, "Zzzlf", 2_000L).isEmpty())
    }

    @Test
    fun notificationMentionRequiresExactTokenBoundaries() {
        // Real system notification formats with exact @botName boundaries match.
        assertTrue(
            ForegroundChatObserver.isNotificationMentioned(
                listOf("[有人@我]Alice : @Zzzlf 看下状态"),
                "Zzzlf",
            )
        )
        assertTrue(
            ForegroundChatObserver.isNotificationMentioned(
                listOf("[3条][有人@我]Bob Li : @Zzzlf 你好"),
                "Zzzlf",
            )
        )
        assertTrue(
            ForegroundChatObserver.isNotificationMentioned(
                listOf("[2条]Alice: @Zzzlf\u2005看下状态"),
                "Zzzlf",
            )
        )
        assertTrue(
            ForegroundChatObserver.isNotificationMentioned(
                listOf("[3条]王经理：@Zzzlf 下单"),
                "Zzzlf",
            )
        )
        assertTrue(
            ForegroundChatObserver.isNotificationMentioned(
                listOf(null, "Alice: 截断", "Alice: @Zzzlf 完整正文"),
                "Zzzlf",
            )
        )

        // Substring collisions, @我们, @我, and [有人@我] without exact @botName MUST NOT match.
        val collisions = listOf(
            "Alice: @Zzzlf2 看下状态",
            "Alice: @Zzzlf_dev 看下状态",
            "Alice: @Zzzlf小助手 看下状态",
            "Alice: foo@Zzzlf 看下状态",
            "Alice: @我们 去吃饭",
            "Alice: @我 看看",
            "Alice: 别@我了",
            "Alice: 手机弹了[有人@我]",
            "[有人@我]Alice : @Zzzlf2 看下状态",
            "[有人@我]Alice : @Zzzlf_dev 看下状态",
            "[有人@我]Alice : @我们 去吃饭",
            "[有人@我]Alice : @我 看看",
            "[有人@我]Alice : @所有人 明天放假",
        )
        for (sample in collisions) {
            assertFalse(
                "expected false for notification text: $sample",
                ForegroundChatObserver.isNotificationMentioned(listOf(sample), "Zzzlf"),
            )
        }
        assertFalse(
            ForegroundChatObserver.isNotificationMentioned(
                listOf("[有人@我]Alice : @Zzzlf 看下状态"),
                "",
            )
        )
    }

    @Test
    fun incomingMessagesEqualToUiChromeWordsAreNotDropped() {
        val tracker = ForegroundChatTracker(InboundMessageDeduper())
        val initial = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(
                leftAvatar("0xFehling", 400),
                incomingBubble("开始", 400),
            ),
        )
        assertTrue(tracker.observe(initial, "Zzzlf", 1_000L).isEmpty())

        // User sends messages whose exact text matches UI chrome words ("发送", "返回", "Send"),
        // plus an unanchored floating chrome button ("更多") with no avatar.
        val next = frame(
            headerTexts = listOf("0xFehling"),
            nodes = initial.nodes + listOf(
                leftAvatar("0xFehling", 560),
                incomingBubble("发送", 560),
                leftAvatar("0xFehling", 720),
                incomingBubble("返回", 720),
                leftAvatar("0xFehling", 880),
                incomingBubble("Send", 880),
                ChatTextNode(
                    text = "更多",
                    contentDescription = null,
                    left = 460,
                    top = 1500,
                    right = 620,
                    bottom = 1560,
                ),
            ),
        )
        val emitted = tracker.observe(next, "Zzzlf", 2_000L)
        assertEquals(listOf("发送", "返回", "Send"), emitted.map { it.text })
    }

    @Test
    fun switchingToAnotherControlledAppResetsForegroundBaseline() {
        val controlled = setOf("com.tencent.wework", PrivateShare.WECHAT)

        // Switching from WeChat to WeCom (another controlled app) MUST reset baseline,
        // even if WeChat window briefly remains present during transition.
        assertEquals(
            ForegroundEventAction.RESET_BASELINE,
            ForegroundChatObserver.classifyAccessibilityEvent(
                packageName = "com.tencent.wework",
                controlledApps = controlled,
                isWindowStateChanged = true,
                isContentOrScrollChanged = false,
                wechatWindowPresent = true,
            ),
        )
        // Content change in WeCom after WeChat is gone also resets baseline.
        assertEquals(
            ForegroundEventAction.RESET_BASELINE,
            ForegroundChatObserver.classifyAccessibilityEvent(
                packageName = "com.tencent.wework",
                controlledApps = controlled,
                isWindowStateChanged = false,
                isContentOrScrollChanged = true,
                wechatWindowPresent = false,
            ),
        )
        // SystemUI/IME overlay while WeChat remains present does NOT spuriously reset.
        assertEquals(
            ForegroundEventAction.NONE,
            ForegroundChatObserver.classifyAccessibilityEvent(
                packageName = "com.android.systemui",
                controlledApps = controlled,
                isWindowStateChanged = true,
                isContentOrScrollChanged = false,
                wechatWindowPresent = true,
            ),
        )
        // Leaving to launcher when WeChat is gone resets baseline.
        assertEquals(
            ForegroundEventAction.RESET_BASELINE,
            ForegroundChatObserver.classifyAccessibilityEvent(
                packageName = "com.android.launcher3",
                controlledApps = controlled,
                isWindowStateChanged = true,
                isContentOrScrollChanged = false,
                wechatWindowPresent = false,
            ),
        )
        // WeChat content/window events schedule scan.
        assertEquals(
            ForegroundEventAction.SCHEDULE_SCAN,
            ForegroundChatObserver.classifyAccessibilityEvent(
                packageName = PrivateShare.WECHAT,
                controlledApps = controlled,
                isWindowStateChanged = false,
                isContentOrScrollChanged = true,
                wechatWindowPresent = true,
            ),
        )
    }

    @Test
    fun distinctTrackerInstancesEmitDistinctSessionIdsAcrossRestarts() {
        val t1 = ForegroundChatTracker(InboundMessageDeduper())
        val t2 = ForegroundChatTracker(InboundMessageDeduper())
        assertTrue(t1.sessionId.isNotBlank())
        assertTrue(t2.sessionId.isNotBlank())
        assertNotEquals(t1.sessionId, t2.sessionId)

        val base = frame(
            headerTexts = listOf("0xFehling"),
            nodes = listOf(leftAvatar("0xFehling", 400), incomingBubble("旧消息", 400)),
        )
        val next = frame(
            headerTexts = listOf("0xFehling"),
            nodes = base.nodes + listOf(leftAvatar("0xFehling", 560), incomingBubble("测试", 560)),
        )
        assertTrue(t1.observe(base, "Zzzlf", 1_000L).isEmpty())
        assertTrue(t2.observe(base, "Zzzlf", 1_000L).isEmpty())
        val e1 = t1.observe(next, "Zzzlf", 2_000L).single()
        val e2 = t2.observe(next, "Zzzlf", 3_000L).single()
        assertEquals(1L, e1.seq)
        assertEquals(1L, e2.seq)
        assertNotEquals(e1.sessionId, e2.sessionId)
    }
}
