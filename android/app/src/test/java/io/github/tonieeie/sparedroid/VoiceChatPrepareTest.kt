package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class VoiceChatPrepareTest {

    private val screenW = 1080
    private val screenH = 2670

    private fun holdNode(
        index: Int = 0,
        text: String? = "按住 说话",
        desc: String? = null,
        left: Int = 180,
        top: Int = 2420,
        right: Int = 900,
        bottom: Int = 2554,
        pkg: String? = VoiceChatPrepare.WECHAT_PACKAGE,
        clickable: Boolean = true,
        parentClickable: Boolean = false,
        longClickable: Boolean = false,
        parentLongClickable: Boolean = false,
        className: String? = "android.widget.Button",
    ) = VoiceChatPrepare.ComposerNode(
        index = index,
        packageName = pkg,
        text = text,
        contentDescription = desc,
        bounds = VoiceChatPrepare.UiBounds(left, top, right, bottom),
        clickable = clickable,
        parentClickable = parentClickable,
        longClickable = longClickable,
        parentLongClickable = parentLongClickable,
        className = className,
    )

    private fun switchToVoiceNode(
        index: Int = 1,
        desc: String = "切换到按住说话",
        left: Int = 16,
        top: Int = 2420,
        right: Int = 136,
        bottom: Int = 2554,
        pkg: String? = VoiceChatPrepare.WECHAT_PACKAGE,
        clickable: Boolean = true,
        parentClickable: Boolean = false,
        longClickable: Boolean = false,
        parentLongClickable: Boolean = false,
        className: String? = "android.widget.ImageButton",
    ) = VoiceChatPrepare.ComposerNode(
        index = index,
        packageName = pkg,
        text = null,
        contentDescription = desc,
        bounds = VoiceChatPrepare.UiBounds(left, top, right, bottom),
        clickable = clickable,
        parentClickable = parentClickable,
        longClickable = longClickable,
        parentLongClickable = parentLongClickable,
        className = className,
    )

    private fun switchToKeyboardNode(
        index: Int = 2,
        desc: String = "切换到键盘",
        left: Int = 16,
        top: Int = 2420,
        right: Int = 136,
        bottom: Int = 2554,
        clickable: Boolean = true,
        parentClickable: Boolean = false,
        longClickable: Boolean = false,
        parentLongClickable: Boolean = false,
        className: String? = "android.widget.ImageButton",
    ) = VoiceChatPrepare.ComposerNode(
        index = index,
        packageName = VoiceChatPrepare.WECHAT_PACKAGE,
        text = null,
        contentDescription = desc,
        bounds = VoiceChatPrepare.UiBounds(left, top, right, bottom),
        clickable = clickable,
        parentClickable = parentClickable,
        longClickable = longClickable,
        parentLongClickable = parentLongClickable,
        className = className,
    )

    private fun snapshot(
        windowId: Int = 42,
        pkg: String? = VoiceChatPrepare.WECHAT_PACKAGE,
        headers: List<String> = listOf("0xFehling"),
        topBar: List<String> = headers + listOf("返回", "更多信息"),
        leftAvatars: List<String> = emptyList(),
        nodes: List<VoiceChatPrepare.ComposerNode> = emptyList(),
    ) = VoiceChatPrepare.WindowSnapshot(
        windowId = windowId,
        packageName = pkg,
        headerTexts = headers,
        topBarTexts = topBar,
        leftAvatarOwners = leftAvatars,
        composerNodes = nodes,
        screenWidth = screenW,
        screenHeight = screenH,
    )

    @Test
    fun titleNormalizationAndNavigationAvatarFallbackStayStrict() {
        assertTrue(titleNameMatches("泛化文本", "0xFehling") .not())
        assertTrue(titleNameMatches("\u200B0xFehling\u3000", "0xFehling"))
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("返回", "更多信息"), leftAvatars = listOf("0xFehling")),
            expectedChat = "0xFehling",
            expectedWindowId = 42,
        )
        val other = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("同事B"), topBar = listOf("返回", "同事B"), leftAvatars = listOf("0xFehling")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", other.code)
    }

    @Test
    fun normalizedTitleWithNonBreakingSpaceMatchesExactly() {
        assertTrue(titleNameMatches("\uFEFF0xFehling\u00A0", "0xFehling"))
    }

    @Test
    fun avatarFallbackRejectsGroupMemberMarkerEvenWithMatchingAvatar() {
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = emptyList(), topBar = listOf("返回", "群成员"), leftAvatars = listOf("0xFehling")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("voice_group_forbidden", err.code)
    }

    @Test
    fun titleEvidenceUsesStrictExactNameBeforeAvatarFallback() {
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("Alice(1)"), topBar = listOf("Alice(1)"), leftAvatars = listOf("Alice")),
                expectedChat = "Alice",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun englishNavigationOnlyTopBarStillAllowsExactAvatarFallback() {
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("Back", "Chat Info"), leftAvatars = listOf("Alice")),
            expectedChat = "Alice",
            expectedWindowId = 42,
        )
    }

    @Test
    fun unreadBadgeIsIgnoredButGroupCountAndOtherContactAreRejected() {
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("返回", "29", "更多信息"), leftAvatars = listOf("Alice")),
            expectedChat = "Alice",
            expectedWindowId = 42,
        )
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = emptyList(), topBar = listOf("返回", "(29)", "更多信息"), leftAvatars = listOf("Alice")),
                expectedChat = "Alice",
                expectedWindowId = 42,
            )
        }
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("其他联系人"), topBar = listOf("返回", "其他联系人", "更多信息"), leftAvatars = listOf("Alice")),
                expectedChat = "Alice",
                expectedWindowId = 42,
            )
        }
    }

    @Test
    fun snapshotBadgeTitleAndAvatarFallbackRulesStayStrict() {
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("返回", "38", "0xFehling", "更多信息"), leftAvatars = listOf("0xFehling")),
            expectedChat = "0xFehling",
            expectedWindowId = 42,
        )
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("其他联系人"), topBar = listOf("38", "其他联系人"), leftAvatars = listOf("0xFehling")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("0xFehling(3)"), topBar = listOf("0xFehling(3)"), leftAvatars = listOf("0xFehling")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
    }

    @Test
    fun wecomExactTitleIsAcceptedByPrivateWindowTitleEvaluator() {
        assertTrue(titleNameMatches("Alice", "Alice"))
    }

    @Test
    fun strictPrivateTitleRejectsParenthesizedDisplayNameAndEnglishNavigationFallbackWorks() {
        val parenthesized = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("Alice(工作)"), topBar = listOf("Alice(工作)")),
                expectedChat = "Alice",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", parenthesized.code)

        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("Back", "Chat info"), leftAvatars = listOf("Alice")),
            expectedChat = "Alice",
            expectedWindowId = 42,
        )
    }

    @Test
    fun rejectsGroupFlagEmptyChatAndNonWeChatPackage() {
        VoiceChatPrepare.validateCommandArgs("盈峰AI投研实习", VoiceChatPrepare.WECHAT_PACKAGE, isGroup = true)

        val emptyErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.validateCommandArgs("   ", VoiceChatPrepare.WECHAT_PACKAGE, isGroup = false)
        }
        assertEquals("chat_not_allowed", emptyErr.code)

        val pkgErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.validateCommandArgs("0xFehling", WEWORK_PACKAGE, isGroup = false)
        }
        assertEquals("not_target_app", pkgErr.code)
    }

    @Test
    fun rejectsGroupHeaderWithMemberCountSuffixAndGroupFeatureMarkers() {
        for (title in listOf("0xFehling(3)", "0xFehling（12）", "投研群(8)")) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyPrivateChatWindow(
                    snapshot(headers = listOf(title), topBar = listOf(title, "返回")),
                    expectedChat = "0xFehling",
                    expectedWindowId = 42,
                )
            }
            assertEquals("voice_group_forbidden", err.code)
        }

        // Split header nodes: chat name + "(3)" in top bar must also hard-reject as group.
        val splitErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("0xFehling", "(3)"), topBar = listOf("0xFehling", "(3)")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("voice_group_forbidden", splitErr.code)

        // P0 regression: group-specific markers in header/topBar (even without "(N)") must hard-reject.
        for (marker in listOf("群成员", "群公告", "群聊名称", "Group Members", "Group Notice")) {
            val markerErr = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyPrivateChatWindow(
                    snapshot(
                        headers = listOf("0xFehling", marker),
                        topBar = listOf("0xFehling", marker, "返回"),
                    ),
                    expectedChat = "0xFehling",
                    expectedWindowId = 42,
                )
            }
            assertEquals("voice_group_forbidden", markerErr.code)
        }

        // Normal 1:1 DM top-right icons ("更多信息" / "聊天信息") must NOT cause false rejection.
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = listOf("0xFehling"), topBar = listOf("0xFehling", "返回", "更多信息", "聊天信息")),
            expectedChat = "0xFehling",
            expectedWindowId = 42,
        )

        // Contact literally named "群成员" is a valid 1:1 DM when no extra group marker or (N) suffix exists.
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = listOf("群成员"), topBar = listOf("群成员", "返回", "更多信息")),
            expectedChat = "群成员",
            expectedWindowId = 42,
        )
        // But a group with contact-like title plus an extra marker or member count must STILL hard-reject.
        val groupWithSameName = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("群成员", "群公告"), topBar = listOf("群成员", "群公告", "返回")),
                expectedChat = "群成员",
                expectedWindowId = 42,
            )
        }
        assertEquals("voice_group_forbidden", groupWithSameName.code)
    }

    @Test
    fun rejectsTitleMismatchTruncatedPrefixWrongPackageAndWindowDrift() {
        val mismatch = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("别的同事")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", mismatch.code)

        // Prefix truncation must NEVER be accepted for voice preparation.
        val prefixErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("VeryLongPrivateName...")),
                expectedChat = "VeryLongPrivateNameExtra",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", prefixErr.code)

        val pkgErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(pkg = WEWORK_PACKAGE, headers = listOf("0xFehling")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("not_target_app", pkgErr.code)

        val winErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(windowId = 99, headers = listOf("0xFehling")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", winErr.code)

        // Hidden 1:1 header works ONLY when all left incoming avatars belong strictly to target chat.
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("返回", "更多信息"), leftAvatars = listOf("0xFehling", "0xFehling")),
            expectedChat = "0xFehling",
            expectedWindowId = 42,
        )
        val mixedAvatarErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = emptyList(), topBar = listOf("返回", "更多信息"), leftAvatars = listOf("0xFehling", "同事B")),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", mixedAvatarErr.code)
    }

    @Test
    fun composerReadyAndButtonFindersIgnoreMessageBubblesEvenNearBottom() {
        // Unclickable message bubble in chat list saying "按住说话" (even near bottom) must NEVER match.
        val chatBubbleMid = holdNode(
            index = 0,
            text = "按住 说话",
            top = 1100,
            bottom = 1200,
            clickable = false,
            parentClickable = false,
            className = "android.widget.TextView",
        )
        val chatBubbleNearBottom = holdNode(
            index = 1,
            text = "按住说话",
            left = 180,
            top = 2280,
            right = 620,
            bottom = 2380,
            clickable = false,
            parentClickable = false,
            className = "android.widget.TextView",
        )
        val chatBubbleAboveComposerBand = holdNode(
            index = 2,
            text = "按住说话",
            left = 180,
            top = 2150,
            right = 900,
            bottom = 2250,
            clickable = true,
            className = "android.widget.TextView",
        )
        val fakeSwitchBubble = VoiceChatPrepare.ComposerNode(
            index = 3,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            text = "切换到按住说话",
            contentDescription = null,
            bounds = VoiceChatPrepare.UiBounds(20, 2300, 320, 2400),
            clickable = false,
            parentClickable = false,
            className = "android.widget.TextView",
        )

        // A same-name message node with no action metadata MUST be rejected even in the bottom band.
        val nonClickableButtonClass = holdNode(
            index = 4,
            text = "按住 说话",
            left = 180,
            top = 2420,
            right = 900,
            bottom = 2554,
            clickable = false,
            parentClickable = false,
            longClickable = false,
            parentLongClickable = false,
            className = "android.widget.Button",
        )
        val nonClickableSwitchClass = switchToVoiceNode(
            index = 5,
            desc = "切换到按住说话",
            clickable = false,
            parentClickable = false,
            longClickable = false,
            parentLongClickable = false,
            className = "android.widget.ImageButton",
        )
        val nonClickableKbClass = switchToKeyboardNode(
            index = 6,
            desc = "切换到键盘",
            clickable = false,
            parentClickable = false,
            longClickable = false,
            parentLongClickable = false,
            className = "android.widget.ImageButton",
        )

        val spoofOnly = listOf(
            chatBubbleMid,
            chatBubbleNearBottom,
            chatBubbleAboveComposerBand,
            fakeSwitchBubble,
            nonClickableButtonClass,
            nonClickableSwitchClass,
            nonClickableKbClass,
        )
        assertFalse(VoiceChatPrepare.isChatComposerReady(hasEditable = false, nodes = spoofOnly, screenHeight = screenH, screenWidth = screenW))
        assertNull(VoiceChatPrepare.findVoiceHoldNode(spoofOnly, screenH, screenW))
        assertNull(VoiceChatPrepare.findSwitchToVoiceNode(spoofOnly, screenW, screenH))
        assertNull(VoiceChatPrepare.findSwitchToKeyboardNode(spoofOnly, screenW, screenH))

        // Real WeChat voice mode can expose a long-click child under a clickable parent instead of a
        // clickable node. It MUST match while the four action flags remain false for the bubble above.
        val realVoiceHold = holdNode(
            index = 8,
            text = "按住 说话",
            clickable = false,
            parentClickable = true,
            longClickable = true,
            parentLongClickable = false,
            className = "android.widget.Button",
        )
        assertEquals(realVoiceHold, VoiceChatPrepare.findVoiceHoldNode(listOf(nonClickableButtonClass, realVoiceHold), screenH, screenW))
        assertTrue(VoiceChatPrepare.isChatComposerReady(hasEditable = false, nodes = listOf(realVoiceHold), screenHeight = screenH, screenWidth = screenW))

        val parentSwitchToVoice = switchToVoiceNode(clickable = false, parentClickable = true)
        val parentSwitchToKeyboard = switchToKeyboardNode(clickable = false, parentClickable = true)
        assertEquals(parentSwitchToVoice, VoiceChatPrepare.findSwitchToVoiceNode(listOf(parentSwitchToVoice), screenW, screenH))
        assertEquals(parentSwitchToKeyboard, VoiceChatPrepare.findSwitchToKeyboardNode(listOf(parentSwitchToKeyboard), screenW, screenH))

        // Real clickable bottom-bar button (node.clickable == true) MUST be selected over message bubbles.
        val realBottomHold = holdNode(
            index = 7,
            text = "按住 说话",
            left = 180,
            top = 2420,
            right = 900,
            bottom = 2554,
            clickable = true,
            parentClickable = false,
            className = "android.widget.Button",
        )
        val withReal = spoofOnly + realBottomHold
        assertTrue(VoiceChatPrepare.isChatComposerReady(hasEditable = false, nodes = withReal, screenHeight = screenH, screenWidth = screenW))
        assertEquals(realBottomHold, VoiceChatPrepare.findVoiceHoldNode(withReal, screenH, screenW))
        assertTrue(VoiceChatPrepare.isChatComposerReady(hasEditable = true, nodes = emptyList(), screenHeight = screenH, screenWidth = screenW))
    }

    @Test
    fun distinguishesSwitchToVoiceFromSwitchToKeyboard() {
        assertTrue(VoiceChatPrepare.isSwitchToVoiceLabel("切换到按住说话"))
        assertTrue(VoiceChatPrepare.isSwitchToVoiceLabel("切换为按住说话"))
        assertTrue(VoiceChatPrepare.isSwitchToVoiceLabel("Switch to voice"))
        assertFalse(VoiceChatPrepare.isSwitchToVoiceLabel("切换到键盘"))
        assertFalse(VoiceChatPrepare.isSwitchToVoiceLabel("切换为键盘"))
        assertFalse(VoiceChatPrepare.isSwitchToVoiceLabel("Switch to keyboard"))
        assertFalse(VoiceChatPrepare.isVoiceHoldLabel("切换到按住说话"))
        assertTrue(VoiceChatPrepare.isVoiceHoldLabel("按住 说话"))
        assertTrue(VoiceChatPrepare.isVoiceHoldLabel("按住说话"))

        assertTrue(VoiceChatPrepare.isSwitchToKeyboardLabel("切换到键盘"))
        assertTrue(VoiceChatPrepare.isSwitchToKeyboardLabel("切换为键盘"))
        assertTrue(VoiceChatPrepare.isSwitchToKeyboardLabel("Switch to keyboard"))
        assertFalse(VoiceChatPrepare.isSwitchToKeyboardLabel("切换到按住说话"))
        assertFalse(VoiceChatPrepare.isSwitchToKeyboardLabel("Switch to voice"))

        val nodes = listOf(switchToKeyboardNode(index = 0), switchToVoiceNode(index = 1))
        val foundVoice = VoiceChatPrepare.findSwitchToVoiceNode(nodes, screenW, screenH)
        assertNotNull(foundVoice)
        assertEquals(1, foundVoice!!.index)
        val foundKb = VoiceChatPrepare.findSwitchToKeyboardNode(nodes, screenW, screenH)
        assertNotNull(foundKb)
        assertEquals(0, foundKb!!.index)
        assertNull(VoiceChatPrepare.findSwitchToVoiceNode(listOf(switchToKeyboardNode(index = 0)), screenW, screenH))
        assertNull(VoiceChatPrepare.findSwitchToKeyboardNode(listOf(switchToVoiceNode(index = 1)), screenW, screenH))
    }

    @Test
    fun autoSwitchesBackFromVoiceModeToKeyboardForTextSending() {
        var inVoiceMode = true
        var clickedIdx = -1
        var waitedMs = -1L
        val kbBtn = switchToKeyboardNode(index = 9)
        val holdBtn = holdNode(index = 10)

        val editable = VoiceChatPrepare.ensureTextInputMode(
            findEditableNow = { if (inVoiceMode) null else "FAKE_EDIT_TEXT" },
            readComposerState = { Triple(listOf(kbBtn, holdBtn), screenW, screenH) },
            clickNode = { node ->
                clickedIdx = node.index
                inVoiceMode = false
                true
            },
            waitForEditable = { timeoutMs, probe ->
                waitedMs = timeoutMs
                probe()
            },
        )
        assertEquals("FAKE_EDIT_TEXT", editable)
        assertEquals(9, clickedIdx)
        assertEquals(1_500L, waitedMs)

        // When no hold button exists (not in voice mode), do not click anything and return null.
        var clicksWhenNotVoice = 0
        val missing = VoiceChatPrepare.ensureTextInputMode<String>(
            findEditableNow = { null },
            readComposerState = { Triple(listOf(kbBtn), screenW, screenH) },
            clickNode = { clicksWhenNotVoice++; true },
            waitForEditable = { _, probe -> probe() },
        )
        assertNull(missing)
        assertEquals(0, clicksWhenNotVoice)

        // When already in text mode, return immediately without clicking switch.
        var clicksWhenText = 0
        val alreadyText = VoiceChatPrepare.ensureTextInputMode(
            findEditableNow = { "EXISTING_EDIT" },
            readComposerState = { Triple(listOf(kbBtn, holdBtn), screenW, screenH) },
            clickNode = { clicksWhenText++; true },
            waitForEditable = { _, probe -> probe() },
        )
        assertEquals("EXISTING_EDIT", alreadyText)
        assertEquals(0, clicksWhenText)
    }

    @Test
    fun preparesAlreadyVoiceModeWithoutClickingSwitch() {
        var clicked = 0
        val hold = holdNode(index = 0, left = 180, top = 2420, right = 900, bottom = 2554)
        val snap = snapshot(windowId = 42, headers = listOf("0xFehling"), nodes = listOf(switchToKeyboardNode(), hold))

        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { _, _ -> 42 },
            readWindow = { snap },
            clickNode = { clicked++; true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_619_995_120L },
        )

        assertEquals(0, clicked)
        assertEquals("0xFehling", receipt.verifiedTitle)
        assertEquals(VoiceChatPrepare.WECHAT_PACKAGE, receipt.packageName)
        assertFalse(receipt.isGroup)
        assertEquals(540, receipt.holdX)
        assertEquals(2487, receipt.holdY)
        assertEquals("540,2487", receipt.holdCoords)
        assertEquals(42, receipt.windowId)
        assertEquals(1_798_619_995.12, receipt.preparedAtSec, 0.001)

        val map = receipt.toMap()
        assertEquals(
            setOf("verified_title", "package", "is_group", "hold_x", "hold_y", "hold_coords", "window_id", "prepared_at"),
            map.keys,
        )
    }

    @Test
    fun switchesFromTextModeToVoiceHoldAndReturnsExactReceipt() {
        var inVoiceMode = false
        var clickedIndex = -1
        var waitedTimeout = -1L
        val switchBtn = switchToVoiceNode(index = 5)
        val holdBtn = holdNode(index = 6, left = 180, top = 2420, right = 900, bottom = 2554)

        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { cleanChat, cleanApp ->
                assertEquals("0xFehling", cleanChat)
                assertEquals(VoiceChatPrepare.WECHAT_PACKAGE, cleanApp)
                77
            },
            readWindow = {
                if (inVoiceMode) {
                    snapshot(windowId = 77, headers = listOf("0xFehling"), nodes = listOf(switchToKeyboardNode(), holdBtn))
                } else {
                    snapshot(windowId = 77, headers = listOf("0xFehling"), nodes = listOf(switchBtn))
                }
            },
            clickNode = { node ->
                clickedIndex = node.index
                inVoiceMode = true
                true
            },
            waitForHold = { timeoutMs, probe ->
                waitedTimeout = timeoutMs
                probe()
            },
            nowMs = { 1_798_620_000_500L },
        )

        assertEquals(5, clickedIndex)
        assertEquals(2_000L, waitedTimeout)
        assertEquals("0xFehling", receipt.verifiedTitle)
        assertEquals(540, receipt.holdX)
        assertEquals(2487, receipt.holdY)
        assertEquals("540,2487", receipt.holdCoords)
        assertEquals(77, receipt.windowId)
        assertEquals(1_798_620_000.5, receipt.preparedAtSec, 0.001)
    }

    @Test
    fun failsClosedOnMissingSwitchTimeoutOrPostSwitchTitleDrift() {
        // 1. Neither hold button nor switch button exists -> voice_switch_failed
        val noSwitchErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = "0xFehling",
                openChat = { _, _ -> 42 },
                readWindow = { snapshot(windowId = 42, headers = listOf("0xFehling"), nodes = listOf(switchToKeyboardNode())) },
                clickNode = { true },
                waitForHold = { _, _ -> null },
                nowMs = { 1_798_620_000_000L },
            )
        }
        assertEquals("voice_switch_failed", noSwitchErr.code)

        // 2. Clicked switch button but hold button never appears within 2000ms -> voice_button_not_found
        val timeoutErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = "0xFehling",
                openChat = { _, _ -> 42 },
                readWindow = { snapshot(windowId = 42, headers = listOf("0xFehling"), nodes = listOf(switchToVoiceNode())) },
                clickNode = { true },
                waitForHold = { timeoutMs, _ ->
                    assertEquals(2_000L, timeoutMs)
                    null
                },
                nowMs = { 1_798_620_000_000L },
            )
        }
        assertEquals("voice_button_not_found", timeoutErr.code)

        // 3. Window switches into a group right after clicking switch -> final re-verify rejects with voice_group_forbidden
        var reads = 0
        val driftErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = "0xFehling",
                openChat = { _, _ -> 42 },
                readWindow = {
                    reads++
                    when (reads) {
                        1 -> snapshot(windowId = 42, headers = listOf("0xFehling"), nodes = listOf(switchToVoiceNode()))
                        2 -> snapshot(windowId = 42, headers = listOf("0xFehling"), nodes = listOf(holdNode()))
                        else -> snapshot(windowId = 42, headers = listOf("外部群(6)"), nodes = listOf(holdNode()))
                    }
                },
                clickNode = { true },
                waitForHold = { _, probe -> probe() },
                nowMs = { 1_798_620_000_000L },
            )
        }
        assertEquals("voice_group_forbidden", driftErr.code)
    }

    @Test
    fun commandRunnerReturnHomePolicyStaysOnSuccessAndAlwaysExitsOnFailure() {
        // prepare_voice_chat succeeded -> default stay open (false)
        assertFalse(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = true, succeeded = true, explicitReturnHome = null))
        assertFalse(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = true, succeeded = true, explicitReturnHome = false))
        assertTrue(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = true, succeeded = true, explicitReturnHome = true))

        // prepare_voice_chat failed -> ALWAYS return home, even on early failure (touchedUi=false) or return_home=false!
        assertTrue(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = true, succeeded = false, explicitReturnHome = false))
        assertTrue(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = true, succeeded = false, explicitReturnHome = null))
        assertTrue(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = false, succeeded = false, explicitReturnHome = false))
        assertTrue(VoiceChatPrepare.shouldReturnHome("prepare_voice_chat", touchedUi = false, succeeded = false, explicitReturnHome = null))

        // Other commands keep existing default=true (when touchedUi=true) and false (when touchedUi=false)
        assertTrue(VoiceChatPrepare.shouldReturnHome("send_text", touchedUi = true, succeeded = true, explicitReturnHome = null))
        assertFalse(VoiceChatPrepare.shouldReturnHome("send_text", touchedUi = true, succeeded = true, explicitReturnHome = false))
        assertTrue(VoiceChatPrepare.shouldReturnHome("send_text", touchedUi = true, succeeded = false, explicitReturnHome = null))
        assertFalse(VoiceChatPrepare.shouldReturnHome("send_text", touchedUi = false, succeeded = false, explicitReturnHome = null))
    }

    @Test
    fun launchesWeChatFromLauncher3IgnoringStaleOrSplashWindowsAndPreparesVoiceChat() {
        val launcherState = VoiceChatPrepare.LaunchWindowState(
            windowId = 1,
            packageName = "com.android.launcher3",
            isActiveOrFocused = true,
            visibleTextCount = 12,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = true,
        )
        val staleBackgroundWechat = VoiceChatPrepare.LaunchWindowState(
            windowId = 2,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isActiveOrFocused = false,
            visibleTextCount = 10,
            isTargetChatReady = false,
            isOnWechatHome = true,
            hasInteractiveUi = true,
        )
        val splashWechat = VoiceChatPrepare.LaunchWindowState(
            windowId = 3,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isActiveOrFocused = true,
            visibleTextCount = 1,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = false,
        )
        val wechatHomeRendered = VoiceChatPrepare.LaunchWindowState(
            windowId = 88,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isActiveOrFocused = true,
            visibleTextCount = 18,
            isTargetChatReady = false,
            isOnWechatHome = true,
            hasInteractiveUi = true,
        )
        val wechatOtherSubscreen = VoiceChatPrepare.LaunchWindowState(
            windowId = 89,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isActiveOrFocused = true,
            visibleTextCount = 9,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = true,
        )

        // Launcher, stale background WeChat, and empty splash must NEVER count as launch-ready or trigger BACK.
        assertFalse(VoiceChatPrepare.isWechatLaunchReady(launcherState))
        assertFalse(VoiceChatPrepare.isWechatLaunchReady(staleBackgroundWechat))
        assertFalse(VoiceChatPrepare.isWechatLaunchReady(splashWechat))
        assertFalse(VoiceChatPrepare.shouldStepBackToHome(launcherState))
        assertFalse(VoiceChatPrepare.shouldStepBackToHome(staleBackgroundWechat))
        assertFalse(VoiceChatPrepare.shouldStepBackToHome(splashWechat))
        assertFalse(VoiceChatPrepare.shouldStepBackToHome(wechatHomeRendered))
        assertTrue(VoiceChatPrepare.isWechatLaunchReady(wechatHomeRendered))
        assertTrue(VoiceChatPrepare.shouldStepBackToHome(wechatOtherSubscreen))

        // Simulate real Seeker flow: initial foreground is com.android.launcher3 -> primary launch shows
        // transient splash -> fallback PendingIntent brings rendered WeChat to foreground -> open 0xFehling
        // -> switch from text mode to "按住 说话" -> return verified receipt.
        var fgState: VoiceChatPrepare.LaunchWindowState? = launcherState
        var primaryCalls = 0
        var fallbackCalls = 0
        var inVoiceMode = false
        val switchBtn = switchToVoiceNode(index = 3)
        val holdBtn = holdNode(index = 4, left = 180, top = 2420, right = 900, bottom = 2554)

        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { cleanChat, cleanApp ->
                assertEquals("0xFehling", cleanChat)
                assertEquals(VoiceChatPrepare.WECHAT_PACKAGE, cleanApp)
                val ready = VoiceChatPrepare.ensureAppInForeground(
                    targetPackage = cleanApp,
                    primaryLaunch = {
                        primaryCalls++
                        // Primary launch briefly hits splash / stays unrendered
                        fgState = splashWechat
                    },
                    fallbackLaunch = {
                        fallbackCalls++
                        fgState = wechatHomeRendered
                    },
                    readForegroundState = { fgState },
                    waitForReady = { _, probe -> probe() },
                )
                assertEquals(88, ready.windowId)
                88
            },
            readWindow = {
                if (inVoiceMode) {
                    snapshot(windowId = 88, headers = listOf("0xFehling"), nodes = listOf(switchToKeyboardNode(), holdBtn))
                } else {
                    snapshot(windowId = 88, headers = listOf("0xFehling"), nodes = listOf(switchBtn))
                }
            },
            clickNode = {
                inVoiceMode = true
                true
            },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_625_000_250L },
        )

        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
        assertEquals("0xFehling", receipt.verifiedTitle)
        assertEquals(VoiceChatPrepare.WECHAT_PACKAGE, receipt.packageName)
        assertFalse(receipt.isGroup)
        assertEquals(540, receipt.holdX)
        assertEquals(2487, receipt.holdY)
        assertEquals("540,2487", receipt.holdCoords)
        assertEquals(88, receipt.windowId)
        assertEquals(1_798_625_000.25, receipt.preparedAtSec, 0.001)

        // If WeChat never reaches foreground after primary + fallback, fail with launch_timeout (not not_target_app).
        val timeoutErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.ensureAppInForeground(
                targetPackage = VoiceChatPrepare.WECHAT_PACKAGE,
                primaryLaunch = {},
                fallbackLaunch = {},
                readForegroundState = { launcherState },
                waitForReady = { _, probe -> probe() },
            )
        }
        assertEquals("launch_timeout", timeoutErr.code)
    }

    @Test
    fun selectsRealWeChatMainWindowAcrossMultiLayerWindowsEvenWhenActiveWindowLagsOnSystemUiOrLauncher() {
        // Android 16 real-device scenario:
        // rootInActiveWindow lags on com.android.systemui or com.android.launcher3,
        // while windows[] holds multiple com.tencent.mm TYPE_APPLICATION layers:
        // layer=0 active/focused empty shell (2 nodes) + layer=1 real populated WeChat main window (68 nodes).
        val systemUiActive = VoiceChatPrepare.WindowCandidate(
            index = 0,
            windowId = 10,
            packageName = "com.android.systemui",
            isApplicationWindow = false,
            isActiveOrFocused = true,
            nodeCount = 24,
            visibleTextCount = 8,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = true,
        )
        val launcherActive = VoiceChatPrepare.WindowCandidate(
            index = 1,
            windowId = 11,
            packageName = "com.android.launcher3",
            isApplicationWindow = true,
            isActiveOrFocused = true,
            nodeCount = 40,
            visibleTextCount = 15,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = true,
        )
        val wechatEmptyShellLayer0 = VoiceChatPrepare.WindowCandidate(
            index = 2,
            windowId = 20,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isApplicationWindow = true,
            isActiveOrFocused = true,
            nodeCount = 2,
            visibleTextCount = 1,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = false,
        )
        val wechatRealMainLayer1 = VoiceChatPrepare.WindowCandidate(
            index = 3,
            windowId = 21,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isApplicationWindow = true,
            isActiveOrFocused = false,
            nodeCount = 68,
            visibleTextCount = 18,
            isTargetChatReady = false,
            isOnWechatHome = true,
            hasInteractiveUi = true,
        )

        // Pure launcher3 + empty WeChat shell -> must NOT mistake launcher3/shell for ready WeChat.
        assertNull(
            VoiceChatPrepare.selectBestTargetWindow(
                listOf(systemUiActive, launcherActive, wechatEmptyShellLayer0),
                VoiceChatPrepare.WECHAT_PACKAGE,
            )
        )

        // Multi-layer WeChat with lagging SystemUI/Launcher active window -> selects real layer=1 main window.
        val chosen = VoiceChatPrepare.selectBestTargetWindow(
            listOf(systemUiActive, launcherActive, wechatEmptyShellLayer0, wechatRealMainLayer1),
            VoiceChatPrepare.WECHAT_PACKAGE,
        )
        assertNotNull(chosen)
        assertEquals(21, chosen!!.windowId)
        assertTrue(VoiceChatPrepare.isWechatLaunchReady(chosen.toLaunchState(), VoiceChatPrepare.WECHAT_PACKAGE))

        // Full prepareVoiceChat succeeds immediately without even needing fallback launch when real layer=1 exists.
        var launchInvocations = 0
        var inVoiceMode = false
        val switchBtn = switchToVoiceNode(index = 4)
        val holdBtn = holdNode(index = 5, left = 180, top = 2420, right = 900, bottom = 2554)

        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { _, cleanApp ->
                val state = VoiceChatPrepare.ensureAppInForeground(
                    targetPackage = cleanApp,
                    primaryLaunch = { launchInvocations++ },
                    fallbackLaunch = { launchInvocations++ },
                    readForegroundState = {
                        VoiceChatPrepare.selectBestTargetWindow(
                            listOf(systemUiActive, launcherActive, wechatEmptyShellLayer0, wechatRealMainLayer1),
                            cleanApp,
                        )?.toLaunchState()
                    },
                    waitForReady = { _, probe -> probe() },
                )
                assertEquals(21, state.windowId)
                21
            },
            readWindow = {
                if (inVoiceMode) {
                    snapshot(windowId = 21, headers = listOf("0xFehling"), nodes = listOf(switchToKeyboardNode(), holdBtn))
                } else {
                    snapshot(windowId = 21, headers = listOf("0xFehling"), nodes = listOf(switchBtn))
                }
            },
            clickNode = {
                inVoiceMode = true
                true
            },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_630_000_750L },
        )

        assertEquals(0, launchInvocations)
        assertEquals("0xFehling", receipt.verifiedTitle)
        assertEquals(VoiceChatPrepare.WECHAT_PACKAGE, receipt.packageName)
        assertFalse(receipt.isGroup)
        assertEquals(540, receipt.holdX)
        assertEquals(2487, receipt.holdY)
        assertEquals("540,2487", receipt.holdCoords)
        assertEquals(21, receipt.windowId)
        assertEquals(1_798_630_000.75, receipt.preparedAtSec, 0.001)
    }

    @Test
    fun handlesAndroid16DualLayerOccludedWeChatWhereAllMainWindowNodesHaveVisibleFalse() {
        // Android 16 real-device occlusion bug:
        // Upper layer=0 empty shell (2 nodes, visible=true) overlaps lower layer=1 real WeChat window
        // (85 nodes, 24 on-screen texts, ALL nodes marked isVisibleToUser=false -> visibleTextCount=0).
        val upperShellLayer0 = VoiceChatPrepare.WindowCandidate(
            index = 0,
            windowId = 30,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isApplicationWindow = true,
            isActiveOrFocused = true,
            nodeCount = 2,
            visibleTextCount = 0,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = false,
            onScreenTextCount = 0,
        )
        val occludedMainLayer1 = VoiceChatPrepare.WindowCandidate(
            index = 1,
            windowId = 31,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            isApplicationWindow = true,
            isActiveOrFocused = true,
            nodeCount = 85,
            visibleTextCount = 0,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = false,
            onScreenTextCount = 24,
        )
        val launcherWindow = VoiceChatPrepare.WindowCandidate(
            index = 2,
            windowId = 1,
            packageName = "com.android.launcher3",
            isApplicationWindow = true,
            isActiveOrFocused = true,
            nodeCount = 50,
            visibleTextCount = 15,
            isTargetChatReady = false,
            isOnWechatHome = false,
            hasInteractiveUi = true,
            onScreenTextCount = 15,
        )

        // Pure empty shell + launcher3 must still be rejected.
        assertNull(
            VoiceChatPrepare.selectBestTargetWindow(
                listOf(upperShellLayer0, launcherWindow),
                VoiceChatPrepare.WECHAT_PACKAGE,
            )
        )

        // Occluded layer=1 real WeChat window (visibleTextCount=0, nodeCount=85, onScreenTextCount=24) MUST be chosen.
        val chosen = VoiceChatPrepare.selectBestTargetWindow(
            listOf(upperShellLayer0, occludedMainLayer1, launcherWindow),
            VoiceChatPrepare.WECHAT_PACKAGE,
        )
        assertNotNull(chosen)
        assertEquals(31, chosen!!.windowId)
        assertTrue(VoiceChatPrepare.isWechatLaunchReady(chosen.toLaunchState(), VoiceChatPrepare.WECHAT_PACKAGE))

        // Occluded bottom-bar buttons (visible=false, clickable=true, valid on-screen bounds) MUST match,
        // while non-clickable bubbles and off-screen nodes are STILL strictly rejected!
        val occludedSwitchToVoice = VoiceChatPrepare.ComposerNode(
            index = 1,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            text = null,
            contentDescription = "切换到按住说话",
            bounds = VoiceChatPrepare.UiBounds(16, 2420, 136, 2554),
            visible = false,
            clickable = true,
            className = "android.widget.ImageButton",
        )
        val occludedHoldBtn = VoiceChatPrepare.ComposerNode(
            index = 2,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            text = "按住 说话",
            contentDescription = null,
            bounds = VoiceChatPrepare.UiBounds(180, 2420, 900, 2554),
            visible = false,
            clickable = true,
            className = "android.widget.Button",
        )
        val occludedFakeBubble = VoiceChatPrepare.ComposerNode(
            index = 3,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            text = "按住说话",
            contentDescription = null,
            bounds = VoiceChatPrepare.UiBounds(180, 2420, 900, 2554),
            visible = false,
            clickable = false,
            className = "android.widget.TextView",
        )
        val offScreenHold = VoiceChatPrepare.ComposerNode(
            index = 4,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            text = "按住 说话",
            contentDescription = null,
            bounds = VoiceChatPrepare.UiBounds(1200, 2420, 1900, 2554),
            visible = false,
            clickable = true,
            className = "android.widget.Button",
        )
        val occludedSwitchToKb = VoiceChatPrepare.ComposerNode(
            index = 5,
            packageName = VoiceChatPrepare.WECHAT_PACKAGE,
            text = null,
            contentDescription = "切换到键盘",
            bounds = VoiceChatPrepare.UiBounds(16, 2420, 136, 2554),
            visible = false,
            clickable = true,
            className = "android.widget.ImageButton",
        )

        assertNull(VoiceChatPrepare.findVoiceHoldNode(listOf(occludedFakeBubble, offScreenHold), screenH, screenW))
        assertEquals(occludedHoldBtn, VoiceChatPrepare.findVoiceHoldNode(listOf(occludedFakeBubble, offScreenHold, occludedHoldBtn), screenH, screenW))
        assertEquals(occludedSwitchToVoice, VoiceChatPrepare.findSwitchToVoiceNode(listOf(occludedSwitchToKb, occludedSwitchToVoice), screenW, screenH))
        assertEquals(occludedSwitchToKb, VoiceChatPrepare.findSwitchToKeyboardNode(listOf(occludedSwitchToVoice, occludedSwitchToKb), screenW, screenH))

        // When BOTH a visible=true and visible=false hold button exist, visible=true MUST win.
        val visibleHoldBtn = holdNode(index = 6, left = 180, top = 2400, right = 900, bottom = 2520)
        assertEquals(visibleHoldBtn, VoiceChatPrepare.findVoiceHoldNode(listOf(occludedHoldBtn, visibleHoldBtn), screenH, screenW))

        // End-to-end prepareVoiceChat succeeds across occluded ensureAppInForeground -> openChat -> switch -> receipt.
        var inVoiceMode = false
        var launches = 0
        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { _, cleanApp ->
                val state = VoiceChatPrepare.ensureAppInForeground(
                    targetPackage = cleanApp,
                    primaryLaunch = { launches++ },
                    fallbackLaunch = { launches++ },
                    readForegroundState = {
                        VoiceChatPrepare.selectBestTargetWindow(
                            listOf(upperShellLayer0, occludedMainLayer1, launcherWindow),
                            cleanApp,
                        )?.toLaunchState()
                    },
                    waitForReady = { _, probe -> probe() },
                )
                assertEquals(31, state.windowId)
                31
            },
            readWindow = {
                if (inVoiceMode) {
                    snapshot(windowId = 31, headers = listOf("0xFehling"), nodes = listOf(occludedSwitchToKb, occludedHoldBtn))
                } else {
                    snapshot(windowId = 31, headers = listOf("0xFehling"), nodes = listOf(occludedSwitchToVoice))
                }
            },
            clickNode = { node ->
                assertEquals(1, node.index)
                inVoiceMode = true
                true
            },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_635_000_500L },
        )

        assertEquals(0, launches)
        assertEquals("0xFehling", receipt.verifiedTitle)
        assertEquals(VoiceChatPrepare.WECHAT_PACKAGE, receipt.packageName)
        assertFalse(receipt.isGroup)
        assertEquals(540, receipt.holdX)
        assertEquals(2487, receipt.holdY)
        assertEquals("540,2487", receipt.holdCoords)
        assertEquals(31, receipt.windowId)
        assertEquals(1_798_635_000.5, receipt.preparedAtSec, 0.001)
    }

    private fun snapshotFromEvidence(
        evidence: VoiceChatPrepare.SnapshotEvidence,
        windowId: Int = 42,
        nodes: List<VoiceChatPrepare.ComposerNode> = emptyList(),
    ) = snapshot(
        windowId = windowId,
        headers = evidence.headerTexts,
        topBar = evidence.topBarTexts,
        leftAvatars = evidence.leftAvatarOwners,
        nodes = nodes,
    )

    @Test
    fun selectSnapshotEvidenceFallsBackToOccludedTitleWhenVisibleTopIsOnlyNavAndBadge() {
        val selected = VoiceChatPrepare.selectSnapshotEvidence(
            visibleHeaders = listOf("返回", "38"),
            occludedHeaders = listOf("0xFehling", "返回"),
            visibleTopBarTexts = listOf("返回", "38"),
            occludedTopBarTexts = listOf("0xFehling", "更多信息"),
            visibleAvatars = emptyList(),
            occludedAvatars = listOf("0xFehling"),
        )
        assertEquals(listOf("0xFehling"), selected.headerTexts)
        assertTrue(selected.topBarTexts.containsAll(listOf("返回", "38", "0xFehling", "更多信息")))

        val hold = holdNode()
        val snap = snapshotFromEvidence(selected, nodes = listOf(hold))
        VoiceChatPrepare.verifyPrivateChatWindow(snap, expectedChat = "0xFehling", expectedWindowId = 42)
        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { _, _ -> 42 },
            readWindow = { snap },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_640_000_000L },
        )
        assertEquals("0xFehling", receipt.verifiedTitle)
    }

    @Test
    fun selectSnapshotEvidenceRejectsVisibleConflictingTitleEvenIfOccludedTargetRemains() {
        val selected = VoiceChatPrepare.selectSnapshotEvidence(
            visibleHeaders = listOf("Alice"),
            occludedHeaders = listOf("0xFehling"),
            visibleTopBarTexts = listOf("Alice", "返回"),
            occludedTopBarTexts = listOf("0xFehling"),
            visibleAvatars = listOf("Alice"),
            occludedAvatars = listOf("0xFehling"),
        )
        assertEquals(listOf("Alice"), selected.headerTexts)
        assertFalse(selected.headerTexts.contains("0xFehling"))
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshotFromEvidence(selected),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun selectSnapshotEvidenceKeepsOccludedGroupMarkersAndVerifyHardRejects() {
        for (marker in listOf("(29)", "群成员")) {
            val selected = VoiceChatPrepare.selectSnapshotEvidence(
                visibleHeaders = listOf("0xFehling"),
                occludedHeaders = emptyList(),
                visibleTopBarTexts = listOf("返回", "0xFehling"),
                occludedTopBarTexts = listOf(marker),
                visibleAvatars = emptyList(),
                occludedAvatars = emptyList(),
            )
            assertTrue("occluded group marker must stay in topBarTexts: $marker", selected.topBarTexts.contains(marker))
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyPrivateChatWindow(
                    snapshotFromEvidence(selected),
                    expectedChat = "0xFehling",
                    expectedWindowId = 42,
                )
            }
            assertEquals("voice_group_forbidden", err.code)
        }
    }

    @Test
    fun computeHeaderBottomKeepsDefaultFloorAndCapsBeforeMessageArea() {
        assertEquals(293, VoiceChatPrepare.computeHeaderBottom(2670, null))
        assertEquals(190, VoiceChatPrepare.computeHeaderBottom(2670, 190))
        assertEquals(320, VoiceChatPrepare.computeHeaderBottom(2670, 320))
        assertEquals(293, VoiceChatPrepare.computeHeaderBottom(2670, 600))
        assertTrue(VoiceChatPrepare.computeHeaderBottom(2520, 254) <= 258)
        val dmChatInfoBtn = TopBarCandidateNode(null, "聊天信息", 936, 126, 1080, 254)
        assertEquals(254, VoiceChatPrepare.computeHeaderBottom(2520, locateChatInfoControlBottom(listOf(dmChatInfoBtn), 1080, 2520)))
        assertFalse(isInHeaderBand(centerY = 273, bottom = 299, headerBottom = 254))
        assertTrue(isInHeaderBand(centerY = 185, bottom = 220, headerBottom = 254))
    }

    @Test
    fun existingVoiceSafetyRedLinesRemainIntactAfterSnapshotSelection() {
        val parenthesized = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("Alice(工作)"), topBar = listOf("Alice(工作)")),
                expectedChat = "Alice",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", parenthesized.code)

        val splitGroup = VoiceChatPrepare.selectSnapshotEvidence(
            visibleHeaders = listOf("Alice"),
            occludedHeaders = emptyList(),
            visibleTopBarTexts = listOf("Alice"),
            occludedTopBarTexts = listOf("(29)"),
            visibleAvatars = emptyList(),
            occludedAvatars = emptyList(),
        )
        val splitErr = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshotFromEvidence(splitGroup),
                expectedChat = "Alice",
                expectedWindowId = 42,
            )
        }
        assertEquals("voice_group_forbidden", splitErr.code)

        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("Back", "Chat info"), leftAvatars = listOf("Alice")),
            expectedChat = "Alice",
            expectedWindowId = 42,
        )
        assertTrue(titleNameMatches("Alice", "Alice"))

        var inVoiceMode = true
        val editable = VoiceChatPrepare.ensureTextInputMode(
            findEditableNow = { if (inVoiceMode) null else "KEYBOARD_EDIT" },
            readComposerState = { Triple(listOf(switchToKeyboardNode(index = 3), holdNode(index = 4)), screenW, screenH) },
            clickNode = {
                inVoiceMode = false
                true
            },
            waitForEditable = { _, probe -> probe() },
        )
        assertEquals("KEYBOARD_EDIT", editable)

        assertTrue(
            VoiceChatPrepare.shouldReturnHome(
                "prepare_voice_chat",
                touchedUi = false,
                succeeded = false,
                explicitReturnHome = false,
            ),
        )
    }

    @Test
    fun hiddenTitleAvatarFallbackIgnoresMessageBandTopBarText() {
        val snap = snapshot(
            headers = listOf("返回", "38", "更多信息"),
            topBar = listOf("返回", "38", "更多信息", "昨天 22:15", "消息文本"),
            leftAvatars = listOf("0xFehling"),
            nodes = listOf(holdNode()),
        )
        VoiceChatPrepare.verifyPrivateChatWindow(snap, expectedChat = "0xFehling", expectedWindowId = 42)
        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            openChat = { _, _ -> 42 },
            readWindow = { snap },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_650_000_000L },
        )
        assertEquals("0xFehling", receipt.verifiedTitle)
    }

    @Test
    fun hiddenTitleAvatarFallbackStillHardRejectsGroupMarkersInTopBar() {
        for (marker in listOf("(29)", "群成员")) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyPrivateChatWindow(
                    snapshot(
                        headers = listOf("返回", "38", "更多信息"),
                        topBar = listOf("返回", "38", "更多信息", "昨天 22:15", marker),
                        leftAvatars = listOf("0xFehling"),
                    ),
                    expectedChat = "0xFehling",
                    expectedWindowId = 42,
                )
            }
            assertEquals("voice_group_forbidden", err.code)
        }
    }

    @Test
    fun hiddenTitleFallbackStillRejectsConflictingHeaderContact() {
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(
                    headers = listOf("Alice"),
                    topBar = listOf("返回", "38", "更多信息", "昨天 22:15", "Alice"),
                    leftAvatars = listOf("0xFehling"),
                ),
                expectedChat = "0xFehling",
                expectedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun hiddenTitleAvatarFallbackRejectsWrongMixedOrMissingAvatars() {
        val topBar = listOf("返回", "38", "更多信息", "昨天 22:15", "消息文本")
        val headers = listOf("返回", "38", "更多信息")
        for (avatars in listOf(listOf("Alice"), listOf("0xFehling", "Alice"), emptyList())) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyPrivateChatWindow(
                    snapshot(headers = headers, topBar = topBar, leftAvatars = avatars),
                    expectedChat = "0xFehling",
                    expectedWindowId = 42,
                )
            }
            assertEquals("confirm_mismatch", err.code)
        }
    }

    private val groupChat = "盈峰AI投研实习"

    private fun groupSnapshot(
        windowId: Int = 42,
        headers: List<String>,
        topBar: List<String> = headers + listOf("返回", "更多信息"),
        leftAvatars: List<String> = emptyList(),
        pkg: String? = VoiceChatPrepare.WECHAT_PACKAGE,
    ) = snapshot(
        windowId = windowId,
        headers = headers,
        topBar = topBar,
        leftAvatars = leftAvatars,
        pkg = pkg,
        nodes = listOf(holdNode()),
    )

    private fun prepareGroup(snap: VoiceChatPrepare.WindowSnapshot) = VoiceChatPrepare.prepare(
        chat = groupChat,
        isGroup = true,
        openChat = { _, _ -> 42 },
        readWindow = { snap },
        clickNode = { true },
        waitForHold = { _, probe -> probe() },
        nowMs = { 1_798_650_000_000L },
    )

    @Test
    fun groupFastPathTransientMismatchCanUpgradeToChatInfoOnce() {
        val transient = groupSnapshot(headers = listOf("顶部过渡文本", "盈峰AI投研实习(4)"))
        val settled = groupSnapshot(headers = listOf("盈峰AI投研实习(4)"))
        var reads = 0
        var infoCalls = 0
        val receipt = VoiceChatPrepare.prepare(
            chat = groupChat,
            isGroup = true,
            openChat = { _, _ -> 42 },
            readWindow = { if (reads++ == 0) transient else settled },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_650_000_000L },
            chatInfoVerified = { false },
            chatInfoWindowId = { 42 },
            chatInfoPreHeaders = { setOf("盈峰AI投研实习(4)") },
            verifyViaChatInfo = { infoCalls++; it == 42 },
            groupInfoReturnDelay = {},
        )
        assertEquals(groupChat, receipt.verifiedTitle)
        assertEquals(1, infoCalls)
    }

    @Test
    fun groupFastPathTransientUpgradeRejectsConflictAndFailedInfo() {
        var conflictCalls = 0
        val conflict = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = groupChat,
                isGroup = true,
                openChat = { _, _ -> 42 },
                readWindow = { groupSnapshot(headers = listOf("其他群(5)", "盈峰AI投研实习(4)")) },
                clickNode = { true },
                waitForHold = { _, probe -> probe() },
                nowMs = { 1_798_650_000_000L },
                verifyViaChatInfo = { conflictCalls++; true },
            )
        }
        assertEquals("confirm_mismatch", conflict.code)
        assertEquals(0, conflictCalls)

        val failed = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = groupChat,
                isGroup = true,
                openChat = { _, _ -> 42 },
                readWindow = { groupSnapshot(headers = listOf("顶部过渡文本", "盈峰AI投研实习(4)")) },
                clickNode = { true },
                waitForHold = { _, probe -> probe() },
                nowMs = { 1_798_650_000_000L },
                verifyViaChatInfo = { false },
            )
        }
        assertEquals("confirm_mismatch", failed.code)
    }

    @Test
    fun groupVoiceAcceptsExactHalfwidthAndFullwidthMemberCount() {
        for (title in listOf("盈峰AI投研实习(12)", "盈峰AI投研实习（12）")) {
            val receipt = prepareGroup(groupSnapshot(headers = listOf(title)))
            assertEquals(groupChat, receipt.verifiedTitle)
            assertTrue(receipt.isGroup)
        }
    }

    @Test
    fun groupVoiceRetriesTransientHeaderAfterChatInfoReturnAndSettles() {
        val preHeader = "微信原生界面元素甲乙丙"
        val transient = groupSnapshot(headers = listOf("返回聊天过渡文本"))
        val settled = groupSnapshot(headers = listOf(preHeader))
        var reads = 0
        val receipt = VoiceChatPrepare.prepare(
            chat = groupChat,
            isGroup = true,
            openChat = { _, _ -> 42 },
            readWindow = {
                reads++
                if (reads == 1) transient else settled
            },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_650_000_000L },
            chatInfoVerified = { true },
            chatInfoWindowId = { 42 },
            chatInfoPreHeaders = { setOf(preHeader) },
            groupInfoReturnRetryDelayMs = 0,
            groupInfoReturnDelay = {},
        )
        assertEquals(groupChat, receipt.verifiedTitle)
        assertEquals(3, reads)
    }

    @Test
    fun groupVoiceChatInfoSettlingRejectsConflictWindowDriftAndPersistentText() {
        val conflict = groupSnapshot(headers = listOf("其他群(5)"))
        val conflictError = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = groupChat,
                isGroup = true,
                openChat = { _, _ -> 42 },
                readWindow = { conflict },
                clickNode = { true },
                waitForHold = { _, probe -> probe() },
                nowMs = { 1_798_650_000_000L },
                chatInfoVerified = { true },
                chatInfoWindowId = { 42 },
                chatInfoPreHeaders = { setOf("盈峰AI投研实习(4)") },
                groupInfoReturnRetryDelayMs = 0,
                groupInfoReturnDelay = {},
            )
        }
        assertEquals("confirm_mismatch", conflictError.code)

        val moved = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = groupChat,
                isGroup = true,
                openChat = { _, _ -> 42 },
                readWindow = { groupSnapshot(windowId = 43, headers = listOf("返回聊天过渡文本")) },
                clickNode = { true },
                waitForHold = { _, probe -> probe() },
                nowMs = { 1_798_650_000_000L },
                chatInfoVerified = { true },
                chatInfoWindowId = { 42 },
                chatInfoPreHeaders = { setOf("盈峰AI投研实习(4)") },
                groupInfoReturnRetryDelayMs = 0,
                groupInfoReturnDelay = {},
            )
        }
        assertEquals("confirm_mismatch", moved.code)

        var reads = 0
        val persistent = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.prepare(
                chat = groupChat,
                isGroup = true,
                openChat = { _, _ -> 42 },
                readWindow = {
                    reads++
                    groupSnapshot(headers = listOf("持续未核验文本"))
                },
                clickNode = { true },
                waitForHold = { _, probe -> probe() },
                nowMs = { 1_798_650_000_000L },
                chatInfoVerified = { true },
                chatInfoWindowId = { 42 },
                chatInfoPreHeaders = { setOf("盈峰AI投研实习(4)") },
                groupInfoReturnRetryDelayMs = 0,
                groupInfoReturnDelay = {},
            )
        }
        assertEquals("confirm_mismatch", persistent.code)
        assertEquals(3, reads)
    }

    @Test
    fun groupChatInfoReturnSettleHelperAcceptsOnlyKnownOrIgnorableHeaders() {
        assertTrue(
            VoiceChatPrepare.isSettledGroupChatInfoReturn(
                snapshot = groupSnapshot(headers = listOf("浮窗", "30")),
                expectedChat = groupChat,
                verifiedPreHeaders = emptySet(),
            )
        )
        assertTrue(
            VoiceChatPrepare.isSettledGroupChatInfoReturn(
                snapshot = groupSnapshot(headers = listOf("微信原生界面元素甲乙丙")),
                expectedChat = groupChat,
                verifiedPreHeaders = setOf("微信原生界面元素甲乙丙"),
            )
        )
        assertFalse(
            VoiceChatPrepare.isSettledGroupChatInfoReturn(
                snapshot = groupSnapshot(headers = listOf("新的未核验过渡文本")),
                expectedChat = groupChat,
                verifiedPreHeaders = emptySet(),
            )
        )
    }

    @Test
    fun groupVoiceAcceptsSplitNameAndMemberCountNodes() {
        val receipt = prepareGroup(groupSnapshot(headers = listOf("盈峰AI投研实习", "(12)")))
        assertEquals(groupChat, receipt.verifiedTitle)
        assertTrue(receipt.isGroup)
    }

    @Test
    fun groupVoiceRejectsSameNameDirectChatWithoutMemberCount() {
        for (headers in listOf(listOf("盈峰AI投研实习"), listOf("盈峰AI投研实习(1)"), listOf("盈峰AI投研实习", "(1)"))) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyGroupChatWindow(
                    groupSnapshot(headers = headers),
                    expectedChat = groupChat,
                    expectedWindowId = 42,
                )
            }
            assertEquals("not_group_chat", err.code)
        }
    }

    @Test
    fun groupVoiceRejectsOtherGroupAndTruncatedPrefix() {
        for (headers in listOf(listOf("其他群(12)"), listOf("盈峰AI(12)"), listOf("盈峰AI投研实习(12)", "其他群(8)"))) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyGroupChatWindow(
                    groupSnapshot(headers = headers),
                    expectedChat = groupChat,
                    expectedWindowId = 42,
                )
            }
            assertEquals("confirm_mismatch", err.code)
        }
    }

    @Test
    fun groupVoiceExtraNonConflictingHeaderRequiresChatInfoVerification() {
        val headers = listOf("某个七字界面文本", "盈峰AI投研实习(4)")
        val snap = groupSnapshot(headers = headers)
        assertFalse(exactGroupHeaderMatches(headers, groupChat))
        assertFalse(
            VoiceChatPrepare.isGroupChatFastPathReady(
                snapshot = snap,
                expectedChat = groupChat,
                composerReady = true,
            )
        )
        assertTrue(
            VoiceChatPrepare.isGroupChatFastPathReady(
                snapshot = groupSnapshot(headers = listOf("盈峰AI投研实习(4)")),
                expectedChat = groupChat,
                composerReady = true,
            )
        )
        assertFalse(
            VoiceChatPrepare.isGroupChatFastPathReady(
                snapshot = groupSnapshot(headers = listOf("盈峰AI投研实习(4)")),
                expectedChat = groupChat,
                composerReady = false,
            )
        )
        assertTrue(
            VoiceChatPrepare.shouldVerifyGroupChatInfoFromPrecheck(
                snapshot = snap,
                expectedChat = groupChat,
                composerReady = true,
                titleMatched = true,
            )
        )
        assertFalse(
            VoiceChatPrepare.shouldVerifyGroupChatInfoFromPrecheck(
                snapshot = snap,
                expectedChat = groupChat,
                composerReady = true,
                titleMatched = false,
            )
        )
        assertFalse(
            VoiceChatPrepare.shouldVerifyGroupChatInfoFromPrecheck(
                snapshot = groupSnapshot(headers = listOf("其他群(5)", "盈峰AI投研实习(4)")),
                expectedChat = groupChat,
                composerReady = true,
                titleMatched = true,
            )
        )
        val direct = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(snap, expectedChat = groupChat, expectedWindowId = 42)
        }
        assertEquals("confirm_mismatch", direct.code)

        VoiceChatPrepare.verifyGroupChatWindow(
            snap,
            expectedChat = groupChat,
            verifiedViaChatInfo = true,
            verifiedWindowId = 42,
            verifiedPreHeaders = headers.toSet(),
        )
        val receipt = VoiceChatPrepare.prepare(
            chat = groupChat,
            isGroup = true,
            openChat = { _, _ -> 42 },
            readWindow = { snap },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_650_000_000L },
            chatInfoVerified = { true },
            chatInfoWindowId = { 42 },
            chatInfoPreHeaders = { headers.toSet() },
        )
        assertEquals(groupChat, receipt.verifiedTitle)
    }

    @Test
    fun groupVoiceNeverFallsBackToAvatarsWhenTitleHidden() {
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(
                    headers = emptyList(),
                    topBar = listOf("返回", "更多信息"),
                    leftAvatars = listOf("盈峰AI投研实习"),
                ),
                expectedChat = groupChat,
                expectedWindowId = 42,
            )
        }
        assertEquals("not_group_chat", err.code)
    }

    @Test
    fun groupVoiceAcceptsFixedStatusSuffixAndSpacedMemberCount() {
        for (title in listOf("盈峰AI投研实习(6) 消息免打扰", "盈峰AI投研实习 (6), 已置顶")) {
            val receipt = prepareGroup(groupSnapshot(headers = listOf(title)))
            assertEquals(groupChat, receipt.verifiedTitle)
            assertTrue(receipt.isGroup)
        }
        val split = prepareGroup(groupSnapshot(headers = listOf("盈峰AI投研实习", "(6) 消息免打扰")))
        assertEquals(groupChat, split.verifiedTitle)
        assertTrue(split.isGroup)
    }

    @Test
    fun groupVoiceRejectsNonWhitelistStatusTail() {
        for (headers in listOf(listOf("盈峰AI投研实习(6) 二群"), listOf("盈峰AI投研实习(6) 测试"))) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyGroupChatWindow(
                    groupSnapshot(headers = headers),
                    expectedChat = groupChat,
                    expectedWindowId = 42,
                )
            }
            assertEquals("confirm_mismatch", err.code)
        }
    }

    @Test
    fun groupVoiceRejectsOneMemberBareStatusAndOtherGroup() {
        for (headers in listOf(
            listOf("盈峰AI投研实习(1) 消息免打扰"),
            listOf("盈峰AI投研实习 消息免打扰"),
            listOf("其他群(6) 消息免打扰"),
        )) {
            val err = assertThrows(CmdError::class.java) {
                VoiceChatPrepare.verifyGroupChatWindow(
                    groupSnapshot(headers = headers),
                    expectedChat = groupChat,
                    expectedWindowId = 42,
                )
            }
            assertTrue(err.code == "confirm_mismatch" || err.code == "not_group_chat")
        }
    }

    @Test
    fun summarizeHeaderShapeIsZeroPiiAndFlagsMatch() {
        val shape = VoiceChatPrepare.summarizeHeaderShape(
            headerTexts = listOf("盈峰AI投研实习(6) 消息免打扰"),
            topBarTexts = listOf("盈峰AI投研实习(6) 消息免打扰", "返回"),
            expectedChat = groupChat,
        )
        assertEquals(
            "hdr_lens=17|hdr_exact=0|hdr_prefix=1|hdr_contains=1|hdr_mc=1|hdr_only_mc=0|hdr_mc_tail=1|hdr_ellip=0|top_contains=1|top_mc=1",
            shape,
        )
        assertFalse(shape.contains(groupChat))
        assertFalse(shape.any { it in '\u4e00'..'\u9fff' })
        assertTrue(shape.all { it.isLetterOrDigit() || it in "_,:=|" })
        val hidden = VoiceChatPrepare.summarizeHeaderShape(
            headerTexts = listOf("(6)"),
            topBarTexts = listOf("(6)", "更多信息"),
            expectedChat = groupChat,
        )
        assertEquals(
            "hdr_lens=3|hdr_exact=0|hdr_prefix=0|hdr_contains=0|hdr_mc=1|hdr_only_mc=1|hdr_mc_tail=0|hdr_ellip=0|top_contains=0|top_mc=1",
            hidden,
        )
        val truncated = VoiceChatPrepare.summarizeHeaderShape(
            headerTexts = listOf("盈峰AI…"),
            topBarTexts = listOf("盈峰AI…"),
            expectedChat = groupChat,
        )
        assertTrue(truncated.contains("hdr_ellip=1"))
        assertTrue(truncated.contains("hdr_contains=0"))
        assertFalse(truncated.any { it in '\u4e00'..'\u9fff' })
    }

    private fun chatInfo(
        texts: List<String>,
        headers: List<String> = emptyList(),
        pkg: String = VoiceChatPrepare.WECHAT_PACKAGE,
    ) = VoiceChatPrepare.GroupChatInfoSnapshot(pkg, texts, headers)

    @Test
    fun groupChatInfoAcceptsCountedTitleAndExactName() {
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("聊天信息(6)", "群聊名称", "盈峰AI投研实习")),
            groupChat,
        )
        assertTrue(result.ok)
        assertEquals(6, result.memberCount)
        assertTrue(result.hasExactGroupName)
    }

    @Test
    fun groupChatInfoAcceptsGroupMarkersWithoutMemberCount() {
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("群聊名称", "盈峰AI投研实习", "群公告")),
            groupChat,
        )
        assertTrue(result.ok)
        assertTrue(result.hasGroupMarker)
    }

    @Test
    fun groupChatInfoRejectsPrivateChatInfoPage() {
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("盈峰AI投研实习", "查找聊天记录", "消息免打扰")),
            groupChat,
        )
        assertFalse(result.ok)
        assertEquals("not_group_chat", result.errorCode)
    }

    @Test
    fun groupChatInfoRejectsOtherGroupNameAfterLabel() {
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("聊天信息(6)", "群聊名称", "另一个群", "盈峰AI投研实习", "群公告")),
            groupChat,
        )
        assertFalse(result.ok)
        assertEquals("confirm_mismatch", result.errorCode)
    }

    @Test
    fun groupChatInfoRejectsTruncatedGroupName() {
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("聊天信息(6)", "群聊名称", "盈峰AI投研...", "群公告")),
            groupChat,
        )
        assertFalse(result.ok)
        assertEquals("confirm_mismatch", result.errorCode)
    }

    @Test
    fun groupChatWindowAfterChatInfoLocksWindowAndRejectsConflicts() {
        val hidden = groupSnapshot(headers = listOf("12月31日10:08"))
        VoiceChatPrepare.verifyGroupChatWindow(
            hidden,
            expectedChat = groupChat,
            verifiedViaChatInfo = true,
            verifiedWindowId = 42,
        )
        val moved = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                snapshot(windowId = 101, headers = listOf("12月31日 10:08"), nodes = listOf(holdNode())),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 100,
            )
        }
        assertEquals("confirm_mismatch", moved.code)
        val other = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(headers = listOf("其他群(5)")),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", other.code)
    }

    @Test
    fun returnedHeaderRejectsElevenCharNonTimestampContact() {
        val contact = "联系人甲乙丙丁戊己庚辛"
        assertEquals(11, contact.length)
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(headers = listOf(contact)),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 42,
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun returnedHeaderAcceptsPreexistingElevenCharUiText() {
        val preexisting = "微信原生界面元素甲乙丙"
        assertEquals(11, preexisting.length)
        val receipt = VoiceChatPrepare.prepare(
            chat = groupChat,
            isGroup = true,
            openChat = { _, _ -> 42 },
            readWindow = { groupSnapshot(headers = listOf(preexisting)) },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_650_000_000L },
            chatInfoVerified = { true },
            chatInfoWindowId = { 42 },
            chatInfoPreHeaders = { setOf(preexisting) },
        )
        assertEquals(groupChat, receipt.verifiedTitle)
        assertTrue(receipt.isGroup)
    }

    @Test
    fun returnedHeaderRejectsContactMissingFromPreHeaders() {
        val preexisting = "微信原生界面元素甲乙丙"
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(headers = listOf("Alice")),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 42,
                verifiedPreHeaders = setOf(preexisting),
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun returnedHeaderStillRejectsOtherGroupEvenIfListedInPreHeaders() {
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(headers = listOf("其他群(5)")),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 42,
                verifiedPreHeaders = setOf("其他群(5)"),
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun returnedHeaderRejectsWindowChangeEvenWithPreHeaders() {
        val preexisting = "微信原生界面元素甲乙丙"
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                snapshot(windowId = 101, headers = listOf(preexisting), nodes = listOf(holdNode())),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 42,
                verifiedPreHeaders = setOf(preexisting),
            )
        }
        assertEquals("confirm_mismatch", err.code)
    }

    @Test
    fun returnedHeaderAcceptsWechatTimeSeparators() {
        for (stamp in listOf("10:08", "昨天 22:15", "12月31日 10:08", "2026年12月30日")) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(headers = listOf(stamp)),
                expectedChat = groupChat,
                verifiedViaChatInfo = true,
                verifiedWindowId = 42,
            )
        }
    }

    @Test
    fun groupChatInfoRejectsUnnamedPlaceholderEvenIfMemberNicknameMatches() {
        for (placeholder in listOf("未命名", "未设置", "Unnamed")) {
            val result = VoiceChatPrepare.verifyGroupChatInfoPage(
                chatInfo(listOf("聊天信息(6)", "群聊名称", placeholder, "盈峰AI投研实习", "群公告")),
                groupChat,
            )
            assertFalse(placeholder, result.ok)
            assertEquals(placeholder, "confirm_mismatch", result.errorCode)
        }
    }

    @Test
    fun groupChatInfoWithoutNameLabelRequiresCountedHeader() {
        val bodyOnly = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(
                texts = listOf("聊天信息(6)", "群公告", "盈峰AI投研实习"),
                headers = listOf("聊天信息(6)"),
            ),
            groupChat,
        )
        assertFalse(bodyOnly.ok)
        assertEquals("confirm_mismatch", bodyOnly.errorCode)
        val headerCounted = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(
                texts = listOf("聊天信息(6)", "群公告"),
                headers = listOf("盈峰AI投研实习(6)"),
            ),
            groupChat,
        )
        assertTrue(headerCounted.ok)
    }

    private fun infoNode(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        desc: String = "",
    ) = VoiceChatPrepare.GroupChatInfoNode(text, desc, left, top, right, bottom)

    private fun assembledChatInfo(nodes: List<VoiceChatPrepare.GroupChatInfoNode>) =
        VoiceChatPrepare.assembleGroupChatInfo(VoiceChatPrepare.WECHAT_PACKAGE, nodes, headerBottom = 180)

    @Test
    fun privateChatInfoPageAcceptsUniqueMemberBetweenTitleAndSettings() {
        val result = VoiceChatPrepare.verifyPrivateChatInfoPage(
            listOf(
                infoNode("聊天信息,", 498, 144, 702, 219),
                infoNode("0xFehling", 54, 506, 198, 567),
                infoNode("添加成员", 294, 338, 462, 506),
                infoNode("查找聊天记录", 48, 668, 354, 743),
                infoNode("设置当前聊天背景", 48, 1399, 456, 1474),
                infoNode("清空聊天记录", 48, 1592, 354, 1667),
                infoNode("投诉", 48, 1785, 150, 1860),
            ),
            "0xFehling",
        )
        assertTrue(result.ok)
        assertTrue(result.hasTitle)
        assertEquals(1, result.memberNameCount)
    }

    @Test
    fun privateChatInfoPageRejectsGroupMarkersAndCountedTitle() {
        val counted = VoiceChatPrepare.verifyPrivateChatInfoPage(
            listOf(infoNode("聊天信息(3)", 400, 100, 800, 180), infoNode("0xFehling", 54, 506, 198, 567), infoNode("查找聊天记录", 48, 668, 354, 743)),
            "0xFehling",
        )
        assertFalse(counted.ok)
        val marked = VoiceChatPrepare.verifyPrivateChatInfoPage(
            listOf(infoNode("聊天信息", 400, 100, 800, 180), infoNode("群聊名称", 48, 610, 280, 658), infoNode("0xFehling", 54, 506, 198, 567)),
            "0xFehling",
        )
        assertFalse(marked.ok)
    }

    @Test
    fun privateChatInfoPageRejectsOtherOrMultipleMembers() {
        val other = VoiceChatPrepare.verifyPrivateChatInfoPage(
            listOf(infoNode("聊天信息", 400, 100, 800, 180), infoNode("Alice", 54, 506, 198, 567), infoNode("查找聊天记录", 48, 668, 354, 743)),
            "0xFehling",
        )
        assertFalse(other.ok)
        val multiple = VoiceChatPrepare.verifyPrivateChatInfoPage(
            listOf(infoNode("聊天信息", 400, 100, 800, 180), infoNode("0xFehling", 54, 506, 198, 567), infoNode("Bob", 220, 506, 360, 567), infoNode("查找聊天记录", 48, 668, 354, 743)),
            "0xFehling",
        )
        assertFalse(multiple.ok)
    }

    @Test
    fun privateChatInfoVerifiedWindowAllowsEmptyReturnedHeaderButRejectsDrift() {
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("返回", "更多信息")),
            "0xFehling",
            expectedWindowId = 42,
            chatInfoVerified = true,
            chatInfoWindowId = 42,
        )
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(snapshot(windowId = 43, headers = emptyList()), "0xFehling", chatInfoVerified = true, chatInfoWindowId = 42)
        }
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(snapshot(headers = emptyList(), leftAvatars = listOf("Alice")), "0xFehling", chatInfoVerified = true, chatInfoWindowId = 42)
        }
        assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(snapshot(headers = listOf("新未核验文本")), "0xFehling", chatInfoVerified = true, chatInfoWindowId = 42)
        }
        VoiceChatPrepare.verifyPrivateChatWindow(
            snapshot(headers = emptyList(), topBar = listOf("浮窗", "32", "长文复盘", "可按住 转文字")),
            "0xFehling",
            expectedWindowId = 42,
            chatInfoVerified = true,
            chatInfoWindowId = 42,
        )
    }

    @Test
    fun privatePrepareCanUseSingleChatInfoFallbackWithHiddenTitleAndNoAvatar() {
        var reads = 0
        var infoCalls = 0
        val hidden = snapshot(headers = emptyList(), topBar = listOf("返回", "更多信息"), nodes = listOf(holdNode()))
        val receipt = VoiceChatPrepare.prepare(
            chat = "0xFehling",
            isGroup = false,
            openChat = { _, _ -> 42 },
            readWindow = { reads++; hidden },
            clickNode = { true },
            waitForHold = { _, probe -> probe() },
            nowMs = { 1_798_650_000_000L },
            chatInfoVerified = { false },
            chatInfoWindowId = { 42 },
            chatInfoPreHeaders = { emptySet() },
            verifyViaChatInfo = { infoCalls++; it == 42 },
        )
        assertEquals("0xFehling", receipt.verifiedTitle)
        assertEquals(1, infoCalls)
        assertEquals(3, reads)
    }

    @Test
    fun groupChatInfoRowBucketAlignsSkewedNameOnSameRow() {
        val snap = assembledChatInfo(
            listOf(
                infoNode("聊天信息(4)", left = 360, top = 48, right = 720, bottom = 120),
                infoNode("盈峰AI投研实习", left = 420, top = 606, right = 860, bottom = 662),
                infoNode("群聊名称", left = 48, top = 610, right = 280, bottom = 658),
                infoNode("群公告", left = 48, top = 760, right = 220, bottom = 808),
            ),
        )
        assertTrue(snap.hasGroupNameLabel)
        assertEquals(groupChat, snap.groupNameRowValue)
        assertTrue(snap.texts.indexOf("群聊名称") < snap.texts.indexOf(groupChat))
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(snap, groupChat)
        assertTrue(result.ok)
        assertEquals(4, result.memberCount)
        assertTrue(result.hasGroupNameLabel)
        assertEquals(groupChat.length, result.groupNameValueLength)
        assertFalse(result.groupNameValuePlaceholder)
    }

    @Test
    fun groupChatInfoAcceptsCombinedGroupNameNode() {
        for (combined in listOf("群聊名称, 盈峰AI投研实习", "群聊名称：盈峰AI投研实习", "群聊名称 盈峰AI投研实习")) {
            val snap = assembledChatInfo(
                listOf(
                    infoNode("聊天信息(4)", left = 360, top = 48, right = 720, bottom = 120),
                    infoNode(combined, left = 48, top = 610, right = 900, bottom = 670),
                    infoNode("群公告", left = 48, top = 760, right = 220, bottom = 808),
                ),
            )
            val result = VoiceChatPrepare.verifyGroupChatInfoPage(snap, groupChat)
            assertTrue(combined, result.ok)
            assertEquals(combined, groupChat, snap.groupNameRowValue)
            assertTrue(result.hasExactGroupName)
        }
    }

    @Test
    fun groupChatInfoRejectsCombinedPlaceholderOrOtherName() {
        val unnamed = assembledChatInfo(
            listOf(
                infoNode("聊天信息(4)", left = 360, top = 48, right = 720, bottom = 120),
                infoNode("群聊名称, 未命名", left = 48, top = 610, right = 900, bottom = 670),
                infoNode("群公告", left = 48, top = 760, right = 220, bottom = 808),
                infoNode(groupChat, left = 48, top = 980, right = 400, bottom = 1030),
            ),
        )
        val unnamedResult = VoiceChatPrepare.verifyGroupChatInfoPage(unnamed, groupChat)
        assertFalse(unnamedResult.ok)
        assertEquals("confirm_mismatch", unnamedResult.errorCode)
        assertTrue(unnamedResult.groupNameValuePlaceholder)
        assertTrue(unnamedResult.groupNameValueLength > 0)
        val unnamedDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(true, true, unnamed.texts.size, unnamedResult, unnamedResult.errorCode ?: "")
        assertTrue(unnamedDiag.contains("info_vph=1"))
        assertTrue(unnamedDiag.contains("info_vlen=${"未命名".length}"))
        assertFalse(unnamedDiag.contains(groupChat))
        assertFalse(unnamedDiag.contains("未命名"))

        val other = assembledChatInfo(
            listOf(
                infoNode("聊天信息(4)", left = 360, top = 48, right = 720, bottom = 120),
                infoNode("群聊名称：另一个群", left = 48, top = 610, right = 900, bottom = 670),
                infoNode("群公告", left = 48, top = 760, right = 220, bottom = 808),
            ),
        )
        val otherResult = VoiceChatPrepare.verifyGroupChatInfoPage(other, groupChat)
        assertFalse(otherResult.ok)
        assertEquals("confirm_mismatch", otherResult.errorCode)
        assertFalse(otherResult.groupNameValuePlaceholder)
        assertEquals("另一个群".length, otherResult.groupNameValueLength)
    }

    @Test
    fun groupChatInfoStillRejectsPrivateChatAndUnnamedNicknameCollision() {
        val privatePage = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("盈峰AI投研实习", "查找聊天记录", "消息免打扰")),
            groupChat,
        )
        assertFalse(privatePage.ok)
        assertEquals("not_group_chat", privatePage.errorCode)
        assertFalse(privatePage.hasGroupNameLabel)

        val unnamed = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("聊天信息(6)", "群聊名称", "未命名", "盈峰AI投研实习", "群公告")),
            groupChat,
        )
        assertFalse(unnamed.ok)
        assertEquals("confirm_mismatch", unnamed.errorCode)
        assertTrue(unnamed.hasGroupNameLabel)
        assertTrue(unnamed.groupNameValuePlaceholder)
        assertEquals("未命名".length, unnamed.groupNameValueLength)
    }

    @Test
    fun groupChatInfoDiagStaysFreeOfGroupNameText() {
        val snap = assembledChatInfo(
            listOf(
                infoNode("聊天信息(4)", left = 360, top = 48, right = 720, bottom = 120),
                infoNode("群聊名称", left = 48, top = 610, right = 280, bottom = 658),
                infoNode("盈峰AI投研实习", left = 420, top = 606, right = 860, bottom = 662),
                infoNode("群公告", left = 48, top = 760, right = 220, bottom = 808),
            ),
        )
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(snap, groupChat)
        val diag = VoiceChatPrepare.summarizeGroupChatInfoDiag(true, true, snap.texts.size, result, "none")
        assertTrue(result.ok)
        assertTrue(diag.contains("info_lbl=1"))
        assertTrue(diag.contains("info_vlen=${groupChat.length}"))
        assertTrue(diag.contains("info_vph=0"))
        assertTrue(diag.contains("info_tap=1|info_open=1|info_nodes="))
        assertFalse(diag.contains(groupChat))
        assertFalse(diag.any { it in '\u4e00'..'\u9fff' })
    }

    @Test
    fun groupChatInfoRejectsNonWechatPackage() {
        val result = VoiceChatPrepare.verifyGroupChatInfoPage(
            chatInfo(listOf("聊天信息(6)", "群聊名称", "盈峰AI投研实习"), pkg = "com.android.launcher3"),
            groupChat,
        )
        assertFalse(result.ok)
        assertEquals("not_target_app", result.errorCode)
    }

    @Test
    fun privateVoiceStillRejectsGroupHeaderAfterGroupSupport() {
        val err = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyPrivateChatWindow(
                snapshot(headers = listOf("盈峰AI投研实习(12)"), leftAvatars = listOf("盈峰AI投研实习")),
                expectedChat = "盈峰AI投研实习",
                expectedWindowId = 42,
            )
        }
        assertEquals("voice_group_forbidden", err.code)
        val launcher = assertThrows(CmdError::class.java) {
            VoiceChatPrepare.verifyGroupChatWindow(
                groupSnapshot(headers = listOf("盈峰AI投研实习(12)"), pkg = "com.android.launcher3"),
                expectedChat = groupChat,
                expectedWindowId = 42,
            )
        }
        assertEquals("not_target_app", launcher.code)
    }
}
