package io.github.tonieeie.sparedroid

/**
 * 受控语音定窗（`prepare_voice_chat`）纯 Kotlin 核心逻辑与安全红线。
 *
 * 刻意不依赖 Android Framework 类型，保证全部防误发规则、按钮识别、切态状态机、
 * 语音态自动切回文字输入态以及 `return_home` 决策都可在本地 JVM 单测中逐分支验证。
 */
object VoiceChatPrepare {
    const val WECHAT_PACKAGE = "com.tencent.mm"
    const val DEFAULT_SWITCH_TIMEOUT_MS = 2_000L
    const val DEFAULT_KEYBOARD_SWITCH_TIMEOUT_MS = 1_500L
    const val DEFAULT_LAUNCH_PRIMARY_TIMEOUT_MS = 3_000L
    const val DEFAULT_LAUNCH_FALLBACK_TIMEOUT_MS = 4_500L
    const val DEFAULT_GROUP_INFO_RETURN_RETRY_COUNT = 2
    const val DEFAULT_GROUP_INFO_RETURN_RETRY_DELAY_MS = 150L
    const val MIN_RENDERED_TEXT_NODES = 4
    const val MIN_OCCLUDED_NODE_COUNT = 10
    const val MIN_OCCLUDED_TEXT_NODES = 2

    private val WHITESPACE_RE = Regex("""\s+""")

    /** 微信群聊主界面顶栏或顶部横幅中的明确群专属特征（不包含正常单聊的「更多信息」/「聊天信息」）。 */
    private val GROUP_HEADER_MARKERS = listOf(
        "群成员",
        "群公告",
        "群聊名称",
        "群管理",
        "群待办",
        "群直播",
        "群接龙",
        "Group Members",
        "Group Notice",
        "Group Name",
        "Group Info",
    )

    data class UiBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val isEmpty: Boolean get() = width <= 0 || height <= 0
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        val area: Long get() = width.toLong() * height.toLong()

        fun isOnScreen(screenWidth: Int, screenHeight: Int): Boolean {
            if (isEmpty) return false
            if (screenWidth > 0 && (right <= 0 || left >= screenWidth || centerX !in 0 until screenWidth)) {
                return false
            }
            if (screenHeight > 0 && (bottom <= 0 || top >= screenHeight || centerY !in 0 until screenHeight)) {
                return false
            }
            return true
        }
    }

    data class ComposerNode(
        val index: Int,
        val packageName: String?,
        val text: String?,
        val contentDescription: String?,
        val bounds: UiBounds,
        val editable: Boolean = false,
        val visible: Boolean = true,
        val clickable: Boolean = false,
        val parentClickable: Boolean = false,
        val longClickable: Boolean = false,
        val parentLongClickable: Boolean = false,
        val className: String? = null,
    ) {
        val isVoiceHoldActionable: Boolean
            get() = clickable || longClickable || parentClickable || parentLongClickable

        val isSwitchActionable: Boolean
            get() = clickable || parentClickable
    }

    data class LaunchWindowState(
        val windowId: Int,
        val packageName: String?,
        val isActiveOrFocused: Boolean,
        val visibleTextCount: Int,
        val isTargetChatReady: Boolean,
        val isOnWechatHome: Boolean,
        val hasInteractiveUi: Boolean,
        val nodeCount: Int = 0,
        val onScreenTextCount: Int = visibleTextCount,
    )

    data class WindowCandidate(
        val index: Int,
        val windowId: Int,
        val packageName: String?,
        val isApplicationWindow: Boolean,
        val isActiveOrFocused: Boolean,
        val nodeCount: Int,
        val visibleTextCount: Int,
        val isTargetChatReady: Boolean,
        val isOnWechatHome: Boolean,
        val hasInteractiveUi: Boolean,
        val onScreenTextCount: Int = visibleTextCount,
    ) {
        fun toLaunchState(): LaunchWindowState = LaunchWindowState(
            windowId = windowId,
            packageName = packageName,
            isActiveOrFocused = isActiveOrFocused || isApplicationWindow,
            visibleTextCount = visibleTextCount,
            isTargetChatReady = isTargetChatReady,
            isOnWechatHome = isOnWechatHome,
            hasInteractiveUi = hasInteractiveUi,
            nodeCount = nodeCount,
            onScreenTextCount = onScreenTextCount,
        )
    }

    /**
     * 判断多窗口候选之一是否为已渲染的目标应用真实窗口（排除其他包与节点稀少的空壳/闪屏窗口）。
     * 兼容 Android 16 双层重叠窗口导致真实微信主窗节点全部 `isVisibleToUser=false` 的场景：
     * 只要 `nodeCount >= 10 && onScreenTextCount >= 2`（或检出真实首页/输入栏/按住说话控件），即视为有效已渲染窗口。
     */
    fun isRenderedTargetCandidate(
        candidate: WindowCandidate,
        targetPackage: String = WECHAT_PACKAGE,
    ): Boolean {
        if (candidate.packageName != targetPackage) return false
        if (candidate.nodeCount <= 0) return false
        return candidate.isTargetChatReady ||
            candidate.isOnWechatHome ||
            candidate.hasInteractiveUi ||
            candidate.visibleTextCount >= MIN_RENDERED_TEXT_NODES ||
            (candidate.nodeCount >= MIN_OCCLUDED_NODE_COUNT && candidate.onScreenTextCount >= MIN_OCCLUDED_TEXT_NODES)
    }

    /**
     * 从无障碍多窗口候选（`windows` + `rootInActiveWindow`）中选出最可信的目标应用主窗口。
     *
     * Android 14–16 上 `rootInActiveWindow` 常滞后指向 `com.android.systemui` / `launcher3` / 叠层，
     * 且微信 8.x 前台常同时存在多层 `TYPE_APPLICATION` 窗口（空壳/浮层叠在真实主窗之上，导致下层节点 `isVisibleToUser=false`）。
     * 本函数优先给 `isVisibleToUser=true` 加分，但绝不丢弃被遮挡的真实主窗；仅在完全没有任何已渲染的目标包窗口时返回 `null`。
     */
    fun selectBestTargetWindow(
        candidates: List<WindowCandidate>,
        targetPackage: String = WECHAT_PACKAGE,
    ): WindowCandidate? =
        candidates
            .filter { isRenderedTargetCandidate(it, targetPackage) }
            .maxWithOrNull(
                compareBy<WindowCandidate>(
                    { if (it.isTargetChatReady) 1 else 0 },
                    { if (it.isOnWechatHome) 1 else 0 },
                    { if (it.hasInteractiveUi) 1 else 0 },
                    { if (it.isApplicationWindow) 1 else 0 },
                    { if (it.visibleTextCount > 0) 1 else 0 },
                    { it.onScreenTextCount },
                    { it.visibleTextCount },
                    { it.nodeCount },
                    { if (it.isActiveOrFocused) 1 else 0 },
                )
            )

    /**
     * 校验目标应用是否已真正拉起到前台并完成首帧渲染。
     * 明确排除桌面 (`com.android.launcher3`)、后台非活跃窗口与节点数极少的启动闪屏壳；
     * 同时兼容 Android 16 双层重叠导致 `visibleTextCount==0` 但真实节点树完整（`nodeCount>=10 && onScreenTextCount>=2`）的场景。
     */
    fun isWechatLaunchReady(
        state: LaunchWindowState?,
        targetPackage: String = WECHAT_PACKAGE,
    ): Boolean {
        if (state == null) return false
        if (state.packageName != targetPackage || !state.isActiveOrFocused) return false
        return state.isTargetChatReady ||
            state.isOnWechatHome ||
            state.hasInteractiveUi ||
            state.visibleTextCount >= MIN_RENDERED_TEXT_NODES ||
            (state.nodeCount >= MIN_OCCLUDED_NODE_COUNT && state.onScreenTextCount >= MIN_OCCLUDED_TEXT_NODES)
    }

    /** 仅当目标应用已渲染在前台、且既不在目标会话也不在首页时，才允许按 BACK 返回上一级。 */
    fun shouldStepBackToHome(
        state: LaunchWindowState?,
        targetPackage: String = WECHAT_PACKAGE,
    ): Boolean =
        isWechatLaunchReady(state, targetPackage) &&
            state != null &&
            !state.isTargetChatReady &&
            !state.isOnWechatHome

    /**
     * 可靠拉起目标应用到前台并等待首屏渲染就绪：
     * 1. 若已在前台渲染就绪，直接复用；
     * 2. 先通过常规 `startActivity` 拉起并轮询等待 [primaryTimeoutMs]；
     * 3. 若 Android 14–16 桌面/待命态仍未切到前台，则通过 `PendingIntent`
     *    (`MODE_BACKGROUND_ACTIVITY_START_ALLOWED`) 兜底拉起并再等待 [fallbackTimeoutMs]。
     */
    fun ensureAppInForeground(
        targetPackage: String = WECHAT_PACKAGE,
        primaryLaunch: () -> Unit,
        fallbackLaunch: () -> Unit,
        readForegroundState: () -> LaunchWindowState?,
        waitForReady: (timeoutMs: Long, probe: () -> LaunchWindowState?) -> LaunchWindowState?,
        primaryTimeoutMs: Long = DEFAULT_LAUNCH_PRIMARY_TIMEOUT_MS,
        fallbackTimeoutMs: Long = DEFAULT_LAUNCH_FALLBACK_TIMEOUT_MS,
    ): LaunchWindowState {
        readForegroundState()?.takeIf { isWechatLaunchReady(it, targetPackage) }?.let { return it }

        primaryLaunch()
        waitForReady(primaryTimeoutMs) {
            readForegroundState()?.takeIf { isWechatLaunchReady(it, targetPackage) }
        }?.let { return it }

        fallbackLaunch()
        return waitForReady(fallbackTimeoutMs) {
            readForegroundState()?.takeIf { isWechatLaunchReady(it, targetPackage) }
        } ?: throw CmdError("launch_timeout", "拉起 $targetPackage 超时，未进入前台就绪状态")
    }

    data class WindowSnapshot(
        val windowId: Int,
        val packageName: String?,
        val headerTexts: List<String>,
        val topBarTexts: List<String>,
        val leftAvatarOwners: List<String>,
        val composerNodes: List<ComposerNode>,
        val screenWidth: Int,
        val screenHeight: Int,
    )

    /** 单次无障碍遍历后，按可见/遮挡分桶选出的零歧义快照证据。 */
    data class SnapshotEvidence(
        val headerTexts: List<String>,
        val topBarTexts: List<String>,
        val leftAvatarOwners: List<String>,
    )

    /**
     * 顶栏标题带下沿。默认 `0.11 * 屏高`（Seeker `2670` 约 `293px`，`2520` 约 `277px`）；
     * 若定位到右上角「更多信息 / 聊天信息 / Chat info」图标且其 `bottom` 落在 `[0.05H, 0.14H]` 内，
     * 直接对齐图标真实底边，避免低于工具栏的上滚消息气泡被吸入 `headerTexts`。
     */
    fun computeHeaderBottom(screenHeight: Int, moreInfoBottom: Int?): Int {
        val defaultBottom = (screenHeight * 0.11).toInt()
        val maxBottom = (screenHeight * 0.14).toInt()
        val minButtonBottom = (screenHeight * 0.05).toInt()
        if (moreInfoBottom != null && moreInfoBottom in minButtonBottom..maxBottom) {
            return moreInfoBottom
        }
        return defaultBottom
    }

    /**
     * 组装语音定窗证据。
     * - `topBarTexts` 永远合并可见与被遮挡顶栏，群人数 `(N)` / 群特征词不得因可见层短路而丢失；
     * - `headerTexts` 只要可见层有实质标题就只用可见层，阻断被遮挡旧标题绕过可见冲突；
     * - 仅当可见实质标题为空时，才回退被遮挡标题；
     * - 头像优先可见层，可见层为空才回退被遮挡层。
     */
    fun selectSnapshotEvidence(
        visibleHeaders: List<String>,
        occludedHeaders: List<String>,
        visibleTopBarTexts: List<String>,
        occludedTopBarTexts: List<String>,
        visibleAvatars: List<String>,
        occludedAvatars: List<String>,
    ): SnapshotEvidence {
        val visSubstantive = visibleHeaders.filterNot(::isBenignHeaderNoise)
        val headerTexts = if (visSubstantive.isNotEmpty()) {
            visSubstantive.distinct()
        } else {
            occludedHeaders.filterNot(::isBenignHeaderNoise).distinct()
        }
        val topBarTexts = (visibleTopBarTexts + occludedTopBarTexts).distinct()
        val leftAvatarOwners = if (visibleAvatars.isNotEmpty()) {
            visibleAvatars.distinct()
        } else {
            occludedAvatars.distinct()
        }
        return SnapshotEvidence(
            headerTexts = headerTexts,
            topBarTexts = topBarTexts,
            leftAvatarOwners = leftAvatarOwners,
        )
    }

    data class PreparedVoiceReceipt(
        val verifiedTitle: String,
        val packageName: String,
        val isGroup: Boolean,
        val holdX: Int,
        val holdY: Int,
        val windowId: Int,
        val preparedAtSec: Double,
    ) {
        val holdCoords: String get() = "$holdX,$holdY"

        fun toMap(): Map<String, Any> = linkedMapOf(
            "verified_title" to verifiedTitle,
            "package" to packageName,
            "is_group" to isGroup,
            "hold_x" to holdX,
            "hold_y" to holdY,
            "hold_coords" to holdCoords,
            "window_id" to windowId,
            "prepared_at" to preparedAtSec,
        )
    }

    /** 入口参数硬校验：空会话名与非微信包名一律拒绝。群聊仅在命令显式 is_group=true 时进入群聊核验。 */
    fun validateCommandArgs(chat: String, app: String, isGroup: Boolean) {
        // isGroup 只决定后续核验分支；群聊不再在入口直接拒绝。
        val cleanChat = chat.trim()
        if (isGroup && cleanChat.isEmpty()) {
            throw CmdError("chat_not_allowed", "prepare_voice_chat 的 chat 不能为空")
        }
        if (cleanChat.isEmpty()) {
            throw CmdError("chat_not_allowed", "prepare_voice_chat 的 chat 不能为空")
        }
        val cleanApp = app.trim().ifEmpty { WECHAT_PACKAGE }
        if (cleanApp != WECHAT_PACKAGE) {
            throw CmdError("not_target_app", "prepare_voice_chat 仅支持微信 ($WECHAT_PACKAGE)，收到：$cleanApp")
        }
    }

    fun normalizeLabel(raw: String?): String =
        if (raw.isNullOrEmpty()) "" else WHITESPACE_RE.replace(raw, "").trim()

    /**
     * 检测顶栏/顶部文案是否包含群人数后缀 `(N)` 或明确群聊专属特征文案。
     * 排除与 [expectedChat] 精确相等的标题节点本身，避免联系人恰好叫「群成员」等时误拒合法单聊；
     * 仍对 `(N)` 后缀与额外群特征节点（如 `headerTexts=[目标, 群成员]`）硬拒绝。
     */
    fun hasGroupMarker(texts: List<String>, expectedChat: String = ""): Boolean {
        val cleanExpected = expectedChat.trim()
        return texts.any { raw ->
            val t = raw.trim()
            if (t.isEmpty()) return@any false
            if (hasGroupMemberCount(t)) return@any true
            if (cleanExpected.isNotEmpty() && t == cleanExpected) return@any false
            GROUP_HEADER_MARKERS.any { marker -> t.contains(marker, ignoreCase = true) }
        }
    }

    /** 精确识别微信底栏「按住 说话」按钮，排除「切换到按住说话」等切换图标。 */
    fun isVoiceHoldLabel(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (trimmed.equals("Hold to Talk", ignoreCase = true)) return true
        val norm = normalizeLabel(trimmed)
        return norm == "按住说话"
    }

    /** 精确识别左下角「切换到按住说话」图标，严格排除「切换到键盘」图标。 */
    fun isSwitchToVoiceLabel(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        val norm = normalizeLabel(trimmed)
        if ("键盘" in norm || "keyboard" in lower) return false
        if ("切换到按住说话" in norm || "切换为按住说话" in norm) return true
        if ("切换" in norm && "按住说话" in norm) return true
        if (lower == "switch to voice") return true
        return "switch to" in lower && "voice" in lower
    }

    /** 精确识别左下角「切换到键盘」图标，严格排除「切换到按住说话」图标。 */
    fun isSwitchToKeyboardLabel(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        val norm = normalizeLabel(trimmed)
        if ("按住说话" in norm || "voice" in lower) return false
        if ("切换到键盘" in norm || "切换为键盘" in norm) return true
        if ("切换" in norm && "键盘" in norm) return true
        if (lower == "switch to keyboard") return true
        return "switch to" in lower && "keyboard" in lower
    }

    private fun isExactHoldLabel(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.equals("Hold to Talk", ignoreCase = true)) return true
        return normalizeLabel(trimmed) == "按住说话"
    }

    private fun isInStrictBottomComposerBand(bounds: UiBounds, screenHeight: Int): Boolean {
        if (screenHeight <= 0) return true
        val minTop = (screenHeight * 0.85).toInt()
        val maxHeight = (screenHeight * 0.14).toInt().coerceAtLeast(1)
        return bounds.top >= minTop && bounds.height <= maxHeight
    }

    /**
     * 在底部输入栏定位「按住 说话」按钮。
     * 严格约束：
     * 1. 位于屏幕内且在最底部输入栏带（`top >= 85% 屏高` 且高度 `<= 14% 屏高`）；
     * 2. 节点本身严格可点击（`node.clickable == true`，不以控件类名替代真实可点击属性）；
     * 3. 宽度不小于屏宽 25%（排除小芯片/窄消息气泡）；
     * 4. 优先匹配 `visible == true`，若双层重叠遮挡导致无可见候选则回退匹配屏内合法 bounds 节点；
     * 5. 优先精确匹配、更靠底部（`centerY` 最大）、面积更大。
     */
    fun findVoiceHoldNode(
        nodes: List<ComposerNode>,
        screenHeight: Int,
        screenWidth: Int = 0,
    ): ComposerNode? {
        val minWidth = if (screenWidth > 0) (screenWidth * 0.25).toInt() else 0
        fun search(requireVisible: Boolean): ComposerNode? {
            val exact = mutableListOf<ComposerNode>()
            val relaxed = mutableListOf<ComposerNode>()
            for (node in nodes) {
                if (requireVisible && !node.visible) continue
                if (node.editable || !node.bounds.isOnScreen(screenWidth, screenHeight)) continue
                if (node.packageName != null && node.packageName != WECHAT_PACKAGE) continue
                if (!node.isVoiceHoldActionable) continue
                if (!isInStrictBottomComposerBand(node.bounds, screenHeight)) continue
                if (node.bounds.width < minWidth) continue
                val labels = listOf(node.text, node.contentDescription)
                when {
                    labels.any(::isExactHoldLabel) -> exact.add(node)
                    labels.any(::isVoiceHoldLabel) -> relaxed.add(node)
                }
            }
            val pool = exact.ifEmpty { relaxed }
            return pool.maxWithOrNull(compareBy<ComposerNode>({ it.bounds.centerY }, { it.bounds.area }))
        }
        return search(requireVisible = true) ?: search(requireVisible = false)
    }

    private fun findBottomLeftSwitchNode(
        nodes: List<ComposerNode>,
        screenWidth: Int,
        screenHeight: Int,
        matcher: (String?) -> Boolean,
    ): ComposerNode? {
        val maxCenterX = if (screenWidth > 0) (screenWidth * 0.35).toInt() else Int.MAX_VALUE
        val maxWidth = if (screenWidth > 0) (screenWidth * 0.30).toInt() else Int.MAX_VALUE
        fun search(requireVisible: Boolean): ComposerNode? {
            val matches = mutableListOf<ComposerNode>()
            for (node in nodes) {
                if (requireVisible && !node.visible) continue
                if (node.editable || !node.bounds.isOnScreen(screenWidth, screenHeight)) continue
                if (node.packageName != null && node.packageName != WECHAT_PACKAGE) continue
                if (!node.isSwitchActionable) continue
                if (!isInStrictBottomComposerBand(node.bounds, screenHeight)) continue
                if (node.bounds.centerX > maxCenterX || node.bounds.width > maxWidth) continue
                if (matcher(node.contentDescription) || matcher(node.text)) {
                    matches.add(node)
                }
            }
            return matches.maxWithOrNull(
                compareBy<ComposerNode>({ it.bounds.centerY }, { it.bounds.area })
            )
        }
        return search(requireVisible = true) ?: search(requireVisible = false)
    }

    /** 在底部输入栏左下角定位「切换到按住说话」图标（严格排除消息气泡与「切换到键盘」）。 */
    fun findSwitchToVoiceNode(
        nodes: List<ComposerNode>,
        screenWidth: Int,
        screenHeight: Int,
    ): ComposerNode? = findBottomLeftSwitchNode(nodes, screenWidth, screenHeight, ::isSwitchToVoiceLabel)

    /** 在底部输入栏左下角定位「切换到键盘」图标（严格排除消息气泡与「切换到按住说话」）。 */
    fun findSwitchToKeyboardNode(
        nodes: List<ComposerNode>,
        screenWidth: Int,
        screenHeight: Int,
    ): ComposerNode? = findBottomLeftSwitchNode(nodes, screenWidth, screenHeight, ::isSwitchToKeyboardLabel)

    /** 聊天下行就绪判定：存在唯一输入框或已处于「按住 说话」态。 */
    fun isChatComposerReady(
        hasEditable: Boolean,
        nodes: List<ComposerNode>,
        screenHeight: Int,
        screenWidth: Int = 0,
    ): Boolean = hasEditable || findVoiceHoldNode(nodes, screenHeight, screenWidth) != null

    /** 群聊打开快路径只接受已就绪输入栏和严格的完整顶栏群名证据。 */
    fun isGroupChatFastPathReady(
        snapshot: WindowSnapshot,
        expectedChat: String,
        composerReady: Boolean,
    ): Boolean = composerReady && exactGroupHeaderMatches(snapshot.headerTexts, expectedChat)

    /** 已停留窗口的群聊预检只有在宽松标题命中且无其他群冲突时才可尝试聊天信息页。 */
    fun shouldVerifyGroupChatInfoFromPrecheck(
        snapshot: WindowSnapshot,
        expectedChat: String,
        composerReady: Boolean,
        titleMatched: Boolean,
    ): Boolean = composerReady &&
        !exactGroupHeaderMatches(snapshot.headerTexts, expectedChat) &&
        titleMatched &&
        !hasConflictingGroupHeader(snapshot.headerTexts, snapshot.topBarTexts, expectedChat)

    /**
     * 发送文字前的自动态切回：若当前无输入框但底栏处于「按住 说话」态，
     * 自动点击左下角「切换到键盘」并轮询等待最多 [timeoutMs] 重新获取输入框。
     */
    fun <E> ensureTextInputMode(
        findEditableNow: () -> E?,
        readComposerState: () -> Triple<List<ComposerNode>, Int, Int>,
        clickNode: (ComposerNode) -> Boolean,
        waitForEditable: (timeoutMs: Long, probe: () -> E?) -> E?,
        timeoutMs: Long = DEFAULT_KEYBOARD_SWITCH_TIMEOUT_MS,
    ): E? {
        findEditableNow()?.let { return it }
        val (nodes, screenW, screenH) = readComposerState()
        if (findVoiceHoldNode(nodes, screenH, screenW) == null) {
            return null
        }
        val switchToKb = findSwitchToKeyboardNode(nodes, screenW, screenH) ?: return null
        if (!clickNode(switchToKb)) {
            return null
        }
        return waitForEditable(timeoutMs) { findEditableNow() }
    }

    /**
     * 强核验当前窗口属于目标微信 1:1 私聊：
     * 1. 包名必须精确为 `com.tencent.mm`；
     * 2. 若给定 `expectedWindowId`，窗口编号不得漂移；
     * 3. 顶栏出现群人数后缀 `(N)` 或明确群特征文案（如「群成员」「群公告」「群聊名称」）一律硬拒绝（`voice_group_forbidden`）；
     * 4. 若顶栏可见标题非空，必须存在与 `expectedChat` 完全相等的标题（不允许截短前缀匹配）；
     * 5. 若微信 8.0.52+ 隐藏了 1:1 顶栏标题 TextView，仅在顶栏无其他标题且左侧来信头像全属于目标私聊时放行。
     */
    fun verifyPrivateChatWindow(
        snapshot: WindowSnapshot,
        expectedChat: String,
        expectedWindowId: Int? = null,
        chatInfoVerified: Boolean = false,
        chatInfoWindowId: Int = -1,
        verifiedPreHeaders: Set<String> = emptySet(),
    ) {
        val cleanChat = normalizeUiText(expectedChat)
        if (cleanChat.isEmpty()) {
            throw CmdError("chat_not_allowed", "prepare_voice_chat 的 chat 不能为空")
        }
        if (snapshot.packageName != WECHAT_PACKAGE) {
            throw CmdError(
                "not_target_app",
                "前台应用不是微信 ($WECHAT_PACKAGE)，当前：${snapshot.packageName ?: "empty"}"
            )
        }
        if (expectedWindowId != null && expectedWindowId >= 0 && snapshot.windowId != expectedWindowId) {
            throw CmdError(
                "confirm_mismatch",
                "语音定窗校验期间窗口编号已变化（期望 $expectedWindowId，实际 ${snapshot.windowId}）"
            )
        }
        val cleanHeaders = snapshot.headerTexts.map(::normalizeUiText)
            .filter { it.isNotEmpty() && !isNavigationOrUnreadBadge(it) }
        val cleanTopBar = snapshot.topBarTexts.map(::normalizeUiText).filter { it.isNotEmpty() }

        if (hasGroupMarker(cleanHeaders, cleanChat) || hasGroupMarker(cleanTopBar, cleanChat)) {
            throw CmdError("voice_group_forbidden", "检测到群聊顶栏特征，严禁在群聊中准备语音发送")
        }
        if (cleanHeaders.isNotEmpty()) {
            if (cleanHeaders.none { normalizeUiText(it) == cleanChat }) {
                throw CmdError(
                    "confirm_mismatch",
                    "聊天顶栏标题与目标私聊「$cleanChat」不匹配（实际：${cleanHeaders.joinToString(" / ")}）"
                )
            }
            return
        }
        if (cleanTopBar.any { normalizeUiText(it) == cleanChat }) {
            return
        }
        // 头像兜底只把标题带 cleanHeaders 当作冲突集。
        // 顶栏扫描带里低于 headerBottom 的气泡/时间戳不得再阻断已匹配的来信头像。
        if (dmAvatarsMatchChat(cleanHeaders, snapshot.leftAvatarOwners, cleanChat)) {
            return
        }
        if (chatInfoVerified && chatInfoWindowId >= 0 && snapshot.windowId == chatInfoWindowId) {
            if (hasConflictingPrivateHeader(snapshot.headerTexts, snapshot.topBarTexts, cleanChat) ||
                snapshot.leftAvatarOwners.any { normalizeUiText(it) != cleanChat }
            ) throw CmdError("confirm_mismatch", "聊天信息页核验后私聊标题或头像发生变化，已中止")
            val normalizedPre = verifiedPreHeaders.map(::normalizeUiText).filter { it.isNotEmpty() }.toSet()
            if (snapshot.headerTexts.any { val text = normalizeUiText(it); text.isNotEmpty() && !isBenignHeaderNoise(text) && text !in normalizedPre }) {
                throw CmdError("confirm_mismatch", "聊天信息页核验后出现未核验顶栏文本，已中止")
            }
            return
        }
        throw CmdError("confirm_mismatch", "无法确认当前窗口为目标私聊「$cleanChat」，已中止")
    }

    private val HEADER_SHAPE_COUNT = Regex("""[(（](\d+)[)）]""")
    private val HEADER_SHAPE_ONLY_COUNT = Regex("""^[(（](\d+)[)）]$""")

    /**
     * 标题带结构摘要。只输出长度和 0/1 标志，不输出任何标题原文。
     */
    fun summarizeHeaderShape(
        headerTexts: List<String>,
        topBarTexts: List<String>,
        expectedChat: String,
    ): String {
        val cleanChat = normalizeUiText(expectedChat)
        val headers = headerTexts.map(::normalizeUiText).filter { it.isNotEmpty() && !isNavigationOrUnreadBadge(it) }
        val tops = topBarTexts.map(::normalizeUiText).filter { it.isNotEmpty() }
        fun countAtLeastTwo(text: String): Boolean =
            HEADER_SHAPE_COUNT.findAll(text).any { (it.groupValues[1].toIntOrNull() ?: 0) >= 2 }
        fun flag(value: Boolean) = if (value) 1 else 0
        val lens = if (headers.isEmpty()) "none" else headers.take(3).joinToString(",") { it.length.toString() }
        val exact = cleanChat.isNotEmpty() && headers.any { it == cleanChat }
        val prefix = cleanChat.isNotEmpty() && headers.any { it.startsWith(cleanChat) }
        val contains = cleanChat.isNotEmpty() && headers.any { it.contains(cleanChat) }
        val member = headers.any(::countAtLeastTwo)
        val onlyMember = headers.any { text ->
            val match = HEADER_SHAPE_ONLY_COUNT.matchEntire(text) ?: return@any false
            (match.groupValues[1].toIntOrNull() ?: 0) >= 2
        }
        val memberTail = headers.any { text ->
            HEADER_SHAPE_COUNT.findAll(text).any { match ->
                (match.groupValues[1].toIntOrNull() ?: 0) >= 2 && match.range.last < text.lastIndex
            }
        }
        val ellipsis = headers.any { it.contains("...") || it.contains("…") }
        val topContains = cleanChat.isNotEmpty() && tops.any { it.contains(cleanChat) }
        val topMember = tops.any(::countAtLeastTwo)
        return "hdr_lens=$lens|hdr_exact=${flag(exact)}|hdr_prefix=${flag(prefix)}|hdr_contains=${flag(contains)}" +
            "|hdr_mc=${flag(member)}|hdr_only_mc=${flag(onlyMember)}|hdr_mc_tail=${flag(memberTail)}|hdr_ellip=${flag(ellipsis)}" +
            "|top_contains=${flag(topContains)}|top_mc=${flag(topMember)}"
    }

    data class GroupChatInfoSnapshot(
        val packageName: String,
        val texts: List<String>,
        val headerTexts: List<String>,
        val groupNameRowValue: String? = null,
        val hasGroupNameLabel: Boolean = false,
    )

    data class GroupChatInfoNode(
        val text: String,
        val contentDescription: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        fun centerY(): Int = (top + bottom) / 2
        fun height(): Int = (bottom - top).coerceAtLeast(0)
    }

    data class GroupChatInfoResult(
        val ok: Boolean,
        val errorCode: String?,
        val hasGroupMarker: Boolean,
        val hasExactGroupName: Boolean,
        val memberCount: Int?,
        val hasGroupNameLabel: Boolean = false,
        val groupNameValueLength: Int = 0,
        val groupNameValuePlaceholder: Boolean = false,
    )

    data class PrivateChatInfoResult(
        val ok: Boolean,
        val hasTitle: Boolean,
        val hasGroupMarker: Boolean,
        val memberNameCount: Int,
        val errorCode: String? = null,
    )

    private val CHAT_INFO_COUNT = Regex("""(?:聊天信息|Chat Info)\s*[(（](\d+)[)）]""", RegexOption.IGNORE_CASE)
    private val GROUP_INFO_MARKERS = listOf(
        "群聊名称", "Group Name", "群公告", "Group Notice", "群二维码", "Group QR Code",
        "我在群里的昵称", "My Alias in Group", "群管理", "Manage Group", "群聊备注",
        "查看全部群成员", "View All Group Members",
    )
    private val GROUP_NAME_PLACEHOLDERS = setOf("未命名", "未设置", "未填写", "Unnamed")
    private val GROUP_NAME_ROW_SKIP = setOf(
        "群聊名称", "Group Name", "群公告", "Group Notice", "群二维码", "Group QR Code",
        "我在群里的昵称", "My Alias in Group", "群管理", "Manage Group", "群聊备注",
        "查看全部群成员", "View All Group Members", "查找聊天记录", "Search Chat History",
        "消息免打扰", "置顶聊天", "保存到通讯录",
    )
    private val GROUP_NAME_ARROWS = setOf(">", "<", "›", "‹", "→", "←", "〉", "〈", "»", "«")
    private val COMBINED_GROUP_NAME = Regex(
        """^(?:群聊名称|Group Name)(?:\s*[,，:：]\s*|\s+)(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val COUNTED_TITLE = Regex("""^(.*?)[\s]*[(（](\d+)[)）]""")
    private const val CHAT_INFO_ROW_BUCKET_PX = 48

    fun isGroupNameLabelText(raw: String?): Boolean {
        val text = normalizeUiText(raw)
        return text == "群聊名称" || text.equals("Group Name", ignoreCase = true)
    }

    fun parseCombinedGroupName(raw: String?): String? {
        val text = normalizeUiText(raw)
        if (text.isEmpty() || isGroupNameLabelText(text)) return null
        val match = COMBINED_GROUP_NAME.matchEntire(text) ?: return null
        return normalizeUiText(match.groupValues[1]).ifEmpty { null }
    }

    fun nodeShowsGroupNameLabel(text: String?, desc: String?): Boolean {
        return isGroupNameLabelText(text) || isGroupNameLabelText(desc) ||
            parseCombinedGroupName(text) != null || parseCombinedGroupName(desc) != null
    }

    fun isChatInfoFallbackText(raw: String?): Boolean {
        val text = normalizeUiText(raw)
        return text.contains("聊天信息(") || text.contains("聊天信息（") ||
            text.contains("群公告") || text.contains("查找聊天记录") ||
            text.contains("Search Chat History", ignoreCase = true)
    }

    private fun isPrivateChatInfoTitle(raw: String?): Boolean {
        val text = normalizeUiText(raw).trimEnd(',', '，', '、', ':', '：').trim()
        return text.equals("聊天信息", ignoreCase = true) || text.equals("Chat Info", ignoreCase = true)
    }

    fun verifyPrivateChatInfoPage(nodes: List<GroupChatInfoNode>, expectedChat: String): PrivateChatInfoResult {
        val cleanExpected = normalizeUiText(expectedChat)
        val values = nodes.flatMap { listOf(it.text, it.contentDescription) }.map(::normalizeUiText)
            .filter { it.isNotEmpty() }.distinct()
        val hasGroupMarker = values.any { value ->
            CHAT_INFO_COUNT.containsMatchIn(value) || GROUP_INFO_MARKERS.any { value.contains(it, ignoreCase = true) }
        }
        val hasTitle = values.any(::isPrivateChatInfoTitle)
        if (hasGroupMarker) return PrivateChatInfoResult(false, hasTitle, true, 0, "not_private_chat")
        if (!hasTitle || cleanExpected.isEmpty()) return PrivateChatInfoResult(false, hasTitle, false, 0, "confirm_mismatch")
        val titleBottom = nodes.filter { isPrivateChatInfoTitle(it.text) || isPrivateChatInfoTitle(it.contentDescription) }
            .maxOfOrNull { it.bottom } ?: 0
        val settings = setOf("查找聊天记录", "Search Chat History", "消息免打扰", "置顶聊天", "提醒", "设置当前聊天背景", "清空聊天记录", "投诉", "保存到通讯录")
        val firstSettingTop = nodes.filter { node -> listOf(node.text, node.contentDescription).map(::normalizeUiText).any { it in settings } }
            .minOfOrNull { it.top }
        val fixed = setOf("返回", "Back", "聊天信息", "Chat Info", "添加成员", "Add", "移除成员", "更多", "更多信息")
        val memberNames = nodes.filter { it.top >= titleBottom && (firstSettingTop == null || it.top < firstSettingTop) }
            .flatMap { listOf(it.text, it.contentDescription) }.map(::normalizeUiText)
            .filter { it.isNotEmpty() && it !in fixed && !isBenignHeaderNoise(it) && it !in settings && it !in GROUP_INFO_MARKERS }
            .toSet()
        val ok = memberNames.size == 1 && memberNames.single() == cleanExpected
        return PrivateChatInfoResult(ok, true, false, memberNames.size, if (ok) null else "confirm_mismatch")
    }

    fun hasConflictingPrivateHeader(headerTexts: List<String>, topBarTexts: List<String>, expectedChat: String): Boolean {
        val cleanExpected = normalizeUiText(expectedChat)
        return (headerTexts + topBarTexts).map(::normalizeUiText).any { text ->
            if (text.isEmpty() || isBenignHeaderNoise(text)) return@any false
            if (COUNTED_TITLE.find(text)?.groupValues?.getOrNull(2)?.toIntOrNull()?.let { it >= 2 } == true) return@any true
            text != cleanExpected && !titleNameMatches(text, cleanExpected)
        }
    }

    fun isGroupNamePlaceholder(raw: String?): Boolean {
        val text = normalizeUiText(raw)
        return text in GROUP_NAME_PLACEHOLDERS || text.equals("Unnamed", ignoreCase = true)
    }

    /**
     * 把聊天信息页节点收成快照：行分桶排序，并按同行右侧或合并文案提取群名。
     * 不依赖 Android 类型，便于单测覆盖 top 差 2px 的同行错位。
     */
    fun assembleGroupChatInfo(
        packageName: String,
        nodes: List<GroupChatInfoNode>,
        headerBottom: Int,
    ): GroupChatInfoSnapshot {
        data class Item(
            val top: Int,
            val left: Int,
            val bottom: Int,
            val right: Int,
            val text: String,
            val header: Boolean,
        ) {
            fun centerY(): Int = (top + bottom) / 2
        }
        val items = mutableListOf<Item>()
        val seen = mutableSetOf<String>()
        for (node in nodes) {
            val header = node.centerY() < headerBottom
            fun add(raw: String) {
                val text = normalizeUiText(raw)
                if (text.isEmpty()) return
                val key = "$text|${node.top}|${node.left}|${node.bottom}|${node.right}"
                if (!seen.add(key)) return
                items.add(Item(node.top, node.left, node.bottom, node.right, text, header))
            }
            add(node.text)
            if (normalizeUiText(node.contentDescription) != normalizeUiText(node.text)) {
                add(node.contentDescription)
            }
        }
        val ordered = items.sortedWith(
            compareBy<Item> { it.centerY() / CHAT_INFO_ROW_BUCKET_PX }.thenBy { it.left },
        )
        val extracted = extractGroupNameRow(nodes, ordered.map { it.text })
        return GroupChatInfoSnapshot(
            packageName = packageName,
            texts = ordered.map { it.text },
            headerTexts = ordered.filter { it.header }.map { it.text },
            groupNameRowValue = extracted.second,
            hasGroupNameLabel = extracted.first,
        )
    }

    private fun extractGroupNameRow(
        nodes: List<GroupChatInfoNode>,
        orderedTexts: List<String>,
    ): Pair<Boolean, String?> {
        val labelNode = nodes.firstOrNull { node ->
            isGroupNameLabelText(node.text) || isGroupNameLabelText(node.contentDescription)
        }
        var hasLabel = labelNode != null || nodes.any { nodeShowsGroupNameLabel(it.text, it.contentDescription) }
        var value: String? = null
        if (labelNode != null) {
            val rowLimit = maxOf(labelNode.height(), 64)
            val candidate = nodes.mapNotNull { other ->
                if (other === labelNode) return@mapNotNull null
                if (kotlin.math.abs(other.centerY() - labelNode.centerY()) > rowLimit) return@mapNotNull null
                if (other.left < labelNode.left) return@mapNotNull null
                val text = preferredNodeText(other) ?: return@mapNotNull null
                if (!isUsableGroupNameRowValue(text)) return@mapNotNull null
                other to text
            }.minWithOrNull(
                compareBy<Pair<GroupChatInfoNode, String>> { it.first.left - labelNode.left }
                    .thenBy { kotlin.math.abs(it.first.centerY() - labelNode.centerY()) },
            )
            value = candidate?.second
        }
        if (value.isNullOrEmpty()) {
            value = nodes.firstNotNullOfOrNull { node ->
                parseCombinedGroupName(node.text) ?: parseCombinedGroupName(node.contentDescription)
            }
            if (value != null) hasLabel = true
        }
        if (value.isNullOrEmpty() && hasLabel) {
            val labelIndex = orderedTexts.indexOfFirst { text ->
                isGroupNameLabelText(text) || parseCombinedGroupName(text) != null
            }
            val next = if (labelIndex >= 0) orderedTexts.getOrNull(labelIndex + 1) else null
            if (!next.isNullOrEmpty()) value = next
        }
        return hasLabel to value
    }

    private fun preferredNodeText(node: GroupChatInfoNode): String? {
        val text = normalizeUiText(node.text)
        val desc = normalizeUiText(node.contentDescription)
        val chosen = when {
            text.isNotEmpty() && !isGroupNameLabelText(text) -> text
            desc.isNotEmpty() && !isGroupNameLabelText(desc) -> desc
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            else -> return null
        }
        return parseCombinedGroupName(chosen) ?: chosen
    }

    private fun isUsableGroupNameRowValue(text: String): Boolean {
        if (text.isEmpty() || isGroupNameLabelText(text)) return false
        if (text in GROUP_NAME_ROW_SKIP || isNavigationOrUnreadBadge(text)) return false
        if (text in GROUP_NAME_ARROWS) return false
        return true
    }

    /**
     * 微信群聊天信息页强核验。私聊信息页没有群特征，必须失败；
     * 群名必须精确等于目标，截短前缀和其他群名一律拒绝。
     */
    fun verifyGroupChatInfoPage(info: GroupChatInfoSnapshot, expectedChat: String): GroupChatInfoResult {
        if (info.packageName != WECHAT_PACKAGE) {
            return GroupChatInfoResult(false, "not_target_app", false, false, null)
        }
        val cleanExpected = normalizeUiText(expectedChat)
        val texts = info.texts.map(::normalizeUiText).filter { it.isNotEmpty() }
        val headers = info.headerTexts.map(::normalizeUiText).filter { it.isNotEmpty() }
        val all = (headers + texts).distinct()

        var memberCount: Int? = null
        var sawOneMember = false
        for (text in all) {
            val match = CHAT_INFO_COUNT.find(text) ?: continue
            val count = match.groupValues[1].toIntOrNull() ?: continue
            if (count >= 2) memberCount = count
            if (count == 1) sawOneMember = true
        }
        val markerHit = all.any { text -> GROUP_INFO_MARKERS.any { marker -> text.contains(marker) } }
        val hasGroupMarker = (memberCount != null && memberCount >= 2) || markerHit

        val labelInTexts = texts.any { isGroupNameLabelText(it) || parseCombinedGroupName(it) != null }
        val labelInHeaders = headers.any { isGroupNameLabelText(it) || parseCombinedGroupName(it) != null }
        val labeled = info.hasGroupNameLabel || labelInTexts || labelInHeaders
        val extracted = normalizeUiText(info.groupNameRowValue).ifEmpty { null }
            ?: texts.firstNotNullOfOrNull(::parseCombinedGroupName)
            ?: headers.firstNotNullOfOrNull(::parseCombinedGroupName)
            ?: run {
                val index = texts.indexOfFirst(::isGroupNameLabelText)
                if (index >= 0) texts.getOrNull(index + 1) else null
            }
        val valueLength = extracted?.length ?: 0
        val placeholder = isGroupNamePlaceholder(extracted)
        fun outcome(
            ok: Boolean,
            error: String?,
            marker: Boolean,
            exact: Boolean,
        ) = GroupChatInfoResult(
            ok = ok,
            errorCode = error,
            hasGroupMarker = marker,
            hasExactGroupName = exact,
            memberCount = memberCount,
            hasGroupNameLabel = labeled,
            groupNameValueLength = valueLength,
            groupNameValuePlaceholder = placeholder,
        )

        if (sawOneMember || !hasGroupMarker) {
            return outcome(false, "not_group_chat", hasGroupMarker, false)
        }
        if (labeled) {
            // 有群名标签时只认行内提取值或锚点后一项；占位词和其他群名直接拒绝，不做全页扫描。
            val matched = !extracted.isNullOrEmpty() &&
                extracted == cleanExpected &&
                !placeholder &&
                cleanExpected.isNotEmpty()
            if (!matched) return outcome(false, "confirm_mismatch", true, false)
            return outcome(true, null, true, true)
        }
        val headerMatched = headers.any { exactGroupHeaderMatches(listOf(it), cleanExpected) }
        if (!headerMatched || cleanExpected.isEmpty()) {
            return outcome(false, "confirm_mismatch", true, false)
        }
        return outcome(true, null, true, true)
    }

    /** 零 PII 的聊天信息页诊断。只输出旗标和长度，不输出群名或界面原文。 */
    fun summarizeGroupChatInfoDiag(
        tapped: Boolean,
        opened: Boolean,
        nodeCount: Int,
        result: GroupChatInfoResult?,
        errorCode: String,
    ): String {
        val err = if (result?.ok == true) "none" else errorCode
        return "info_tap=${if (tapped) 1 else 0}|info_open=${if (opened) 1 else 0}|info_nodes=$nodeCount" +
            "|info_gm=${if (result?.hasGroupMarker == true) 1 else 0}" +
            "|info_name=${if (result?.hasExactGroupName == true) 1 else 0}" +
            "|info_mc=${result?.memberCount ?: 0}" +
            "|info_ok=${if (result?.ok == true) 1 else 0}" +
            "|info_err=$err" +
            "|info_lbl=${if (result?.hasGroupNameLabel == true) 1 else 0}" +
            "|info_vlen=${result?.groupNameValueLength ?: 0}" +
            "|info_vph=${if (result?.groupNameValuePlaceholder == true) 1 else 0}"
    }

    /** 顶栏已出现带人数的其他群标题时，不再进入聊天信息页。 */
    fun hasConflictingGroupHeader(
        headerTexts: List<String>,
        topBarTexts: List<String>,
        expectedChat: String,
    ): Boolean {
        val cleanExpected = normalizeUiText(expectedChat)
        return (headerTexts + topBarTexts).map(::normalizeUiText).any { text ->
            val match = COUNTED_TITLE.find(text) ?: return@any false
            val count = match.groupValues[2].toIntOrNull() ?: return@any false
            val stem = normalizeUiText(match.groupValues[1])
            count >= 2 && stem.isNotEmpty() && stem != cleanExpected && stem != "聊天信息" && !stem.equals("Chat Info", ignoreCase = true)
        }
    }

    private fun isIgnorableReturnedHeader(text: String): Boolean = isBenignHeaderNoise(text)

    /** 聊天信息页返回后的安全稳定态判定，严格复用群冲突和已核验顶栏证据。 */
    fun isSettledGroupChatInfoReturn(
        snapshot: WindowSnapshot,
        expectedChat: String,
        verifiedPreHeaders: Set<String>,
    ): Boolean {
        if (snapshot.packageName != WECHAT_PACKAGE) return false
        if (hasConflictingGroupHeader(snapshot.headerTexts, snapshot.topBarTexts, expectedChat)) return false
        val cleanChat = normalizeUiText(expectedChat)
        val normalizedPre = verifiedPreHeaders.map(::normalizeUiText).filter { it.isNotEmpty() }.toSet()
        val headers = snapshot.headerTexts.map(::normalizeUiText).filter { it.isNotEmpty() }
        if (exactGroupHeaderMatches(headers, cleanChat)) return true
        return headers.all { isIgnorableReturnedHeader(it) || it in normalizedPre }
    }

    /**
     * 群聊语音定窗核验。仅当命令显式 `is_group=true` 时调用。
     * 标题带必须精确等于目标群名，并带 N>=2 的人数后缀；不走截短前缀，也不走头像兜底。
     * [verifiedViaChatInfo] 仅在刚完成聊天信息页核验并返回原窗口后使用。
     */
    fun verifyGroupChatWindow(
        snapshot: WindowSnapshot,
        expectedChat: String,
        expectedWindowId: Int? = null,
        verifiedViaChatInfo: Boolean = false,
        verifiedWindowId: Int? = null,
        verifiedPreHeaders: Set<String> = emptySet(),
    ) {
        val cleanChat = normalizeUiText(expectedChat)
        if (cleanChat.isEmpty()) {
            throw CmdError("chat_not_allowed", "prepare_voice_chat 的 chat 不能为空")
        }
        val pkg = snapshot.packageName
        if (pkg == "com.android.launcher3" || pkg != WECHAT_PACKAGE) {
            throw CmdError(
                "not_target_app",
                "前台应用不是微信 ($WECHAT_PACKAGE)，当前：${pkg ?: "empty"}"
            )
        }
        if (verifiedViaChatInfo) {
            if (verifiedWindowId == null || snapshot.windowId != verifiedWindowId) {
                throw CmdError(
                    "confirm_mismatch",
                    "聊天信息页核验后窗口编号不一致（期望 ${verifiedWindowId ?: -1}，实际 ${snapshot.windowId}）"
                )
            }
            if (hasConflictingGroupHeader(snapshot.headerTexts, snapshot.topBarTexts, cleanChat)) {
                throw CmdError("confirm_mismatch", "返回聊天页后顶栏出现其他群标题，已中止")
            }
            val normalizedPre = verifiedPreHeaders.map(::normalizeUiText).filter { it.isNotEmpty() }.toSet()
            val normalizedHeaders = snapshot.headerTexts.map(::normalizeUiText)
                .filter { it.isNotEmpty() }
            if (normalizedHeaders.any { !isIgnorableReturnedHeader(it) && it !in normalizedPre }) {
                throw CmdError("confirm_mismatch", "返回聊天页后顶栏出现未核验文本，已中止")
            }
            val conflict = snapshot.headerTexts.map(::normalizeUiText).any { text ->
                text.isNotEmpty() &&
                    !isIgnorableReturnedHeader(text) &&
                    text != cleanChat &&
                    !exactGroupHeaderMatches(listOf(text), cleanChat) &&
                    text !in normalizedPre
            }
            if (conflict) {
                throw CmdError("confirm_mismatch", "返回聊天页后顶栏出现冲突标题，已中止")
            }
            return
        }
        if (expectedWindowId != null && expectedWindowId >= 0 && snapshot.windowId != expectedWindowId) {
            throw CmdError(
                "confirm_mismatch",
                "语音定窗校验期间窗口编号已变化（期望 $expectedWindowId，实际 ${snapshot.windowId}）"
            )
        }
        val cleanHeaders = snapshot.headerTexts.map(::normalizeUiText)
            .filter { it.isNotEmpty() && !isNavigationOrUnreadBadge(it) }
        val titleBand = if (cleanHeaders.isNotEmpty()) {
            cleanHeaders
        } else {
            snapshot.topBarTexts.map(::normalizeUiText).filter { it.isNotEmpty() && !isNavigationOrUnreadBadge(it) }
        }
        if (titleBand.isEmpty()) {
            throw CmdError("not_group_chat", "群聊顶栏没有可读标题，已中止")
        }
        if (!exactGroupHeaderMatches(titleBand, cleanChat)) {
            val onlySameChat = titleBand.all { title ->
                val text = normalizeUiText(title)
                text == cleanChat ||
                    text == "$cleanChat(1)" ||
                    text == "$cleanChat（1）" ||
                    text == "(1)" ||
                    text == "（1）"
            }
            if (onlySameChat) {
                throw CmdError("not_group_chat", "当前窗口不是带人数后缀的目标群聊「$cleanChat」，已中止")
            }
            throw CmdError("confirm_mismatch", "无法确认当前窗口为目标群聊「$cleanChat」，已中止")
        }
    }

    fun verifyVoiceChatWindow(
        snapshot: WindowSnapshot,
        expectedChat: String,
        expectedWindowId: Int? = null,
        isGroup: Boolean = false,
        verifiedViaChatInfo: Boolean = false,
        verifiedWindowId: Int? = null,
        verifiedPreHeaders: Set<String> = emptySet(),
    ) {
        if (isGroup) {
            verifyGroupChatWindow(
                snapshot,
                expectedChat,
                expectedWindowId,
                verifiedViaChatInfo = verifiedViaChatInfo,
                verifiedWindowId = verifiedWindowId,
                verifiedPreHeaders = verifiedPreHeaders,
            )
        } else {
            verifyPrivateChatWindow(
                snapshot,
                expectedChat,
                expectedWindowId,
                chatInfoVerified = verifiedViaChatInfo,
                chatInfoWindowId = verifiedWindowId ?: -1,
                verifiedPreHeaders = verifiedPreHeaders,
            )
        }
    }

    fun buildReceipt(
        verifiedTitle: String,
        packageName: String,
        holdBounds: UiBounds,
        windowId: Int,
        nowMs: Long,
        isGroup: Boolean = false,
    ): PreparedVoiceReceipt {
        val cleanTitle = verifiedTitle.trim()
        if (cleanTitle.isEmpty()) {
            throw CmdError("chat_not_allowed", "verified_title 不能为空")
        }
        if (packageName != WECHAT_PACKAGE) {
            throw CmdError("not_target_app", "回执包名必须是 $WECHAT_PACKAGE")
        }
        if (holdBounds.isEmpty || holdBounds.centerX <= 0 || holdBounds.centerY <= 0) {
            throw CmdError("voice_button_not_found", "「按住 说话」按钮坐标无效")
        }
        return PreparedVoiceReceipt(
            verifiedTitle = cleanTitle,
            packageName = packageName,
            isGroup = isGroup,
            holdX = holdBounds.centerX,
            holdY = holdBounds.centerY,
            windowId = windowId,
            preparedAtSec = nowMs / 1000.0,
        )
    }

    /**
     * 执行完整的 `prepare_voice_chat` 受控定窗状态机：
     * 参数校验 -> 打开私聊 -> 核验窗口 -> 若非语音态则点切换并最多等 2000ms -> 二次核验 -> 输出回执。
     */
    fun prepare(
        chat: String,
        app: String = WECHAT_PACKAGE,
        isGroup: Boolean = false,
        switchTimeoutMs: Long = DEFAULT_SWITCH_TIMEOUT_MS,
        openChat: (cleanChat: String, cleanApp: String) -> Int,
        readWindow: (expectedWindowId: Int) -> WindowSnapshot?,
        clickNode: (ComposerNode) -> Boolean,
        waitForHold: (timeoutMs: Long, probe: () -> ComposerNode?) -> ComposerNode?,
        nowMs: () -> Long,
        chatInfoVerified: () -> Boolean = { false },
        chatInfoWindowId: () -> Int? = { null },
        chatInfoPreHeaders: () -> Set<String> = { emptySet() },
        groupInfoReturnRetryCount: Int = DEFAULT_GROUP_INFO_RETURN_RETRY_COUNT,
        groupInfoReturnRetryDelayMs: Long = DEFAULT_GROUP_INFO_RETURN_RETRY_DELAY_MS,
        groupInfoReturnDelay: (Long) -> Unit = { Thread.sleep(it) },
        verifyViaChatInfo: ((Int) -> Boolean)? = null,
    ): PreparedVoiceReceipt {
        validateCommandArgs(chat = chat, app = app, isGroup = isGroup)
        val cleanChat = chat.trim()
        val cleanApp = app.trim().ifEmpty { WECHAT_PACKAGE }
        val openedWindowId = openChat(cleanChat, cleanApp)
        var viaChatInfo = isGroup && chatInfoVerified()
        var lockedWindowId = if (viaChatInfo) chatInfoWindowId() else openedWindowId
        var preHeaders = if (viaChatInfo) chatInfoPreHeaders() else emptySet()

        val initialSnap = readWindow(openedWindowId)
            ?: throw CmdError("not_target_app", "打开会话后未读取到微信窗口")
        fun verifyInitialWithSettling(first: WindowSnapshot): WindowSnapshot {
            try {
                verifyVoiceChatWindow(
                    first,
                    expectedChat = cleanChat,
                    expectedWindowId = openedWindowId,
                    isGroup = isGroup,
                    verifiedViaChatInfo = viaChatInfo,
                    verifiedWindowId = lockedWindowId,
                    verifiedPreHeaders = preHeaders,
                )
                return first
            } catch (firstError: CmdError) {
                if (!viaChatInfo && firstError.code == "confirm_mismatch" &&
                    first.packageName == WECHAT_PACKAGE && first.windowId == openedWindowId &&
                    (if (isGroup) !hasConflictingGroupHeader(first.headerTexts, first.topBarTexts, cleanChat)
                     else !hasConflictingPrivateHeader(first.headerTexts, first.topBarTexts, cleanChat)) &&
                    verifyViaChatInfo != null
                ) {
                    val verified = runCatching { verifyViaChatInfo(openedWindowId) }.getOrDefault(false)
                    if (verified) {
                        viaChatInfo = true
                        lockedWindowId = chatInfoWindowId()
                        preHeaders = chatInfoPreHeaders()
                        val refreshed = readWindow(openedWindowId)
                            ?: throw CmdError("confirm_mismatch", "聊天信息页核验后未读取到原聊天窗口")
                        verifyVoiceChatWindow(
                            refreshed,
                            expectedChat = cleanChat,
                            expectedWindowId = openedWindowId,
                            isGroup = isGroup,
                            verifiedViaChatInfo = true,
                            verifiedWindowId = lockedWindowId,
                            verifiedPreHeaders = preHeaders,
                        )
                        return refreshed
                    }
                }
                if (!viaChatInfo || firstError.code != "confirm_mismatch") throw firstError
                if (first.packageName != WECHAT_PACKAGE ||
                    first.windowId != openedWindowId ||
                    (if (isGroup) hasConflictingGroupHeader(first.headerTexts, first.topBarTexts, cleanChat)
                     else hasConflictingPrivateHeader(first.headerTexts, first.topBarTexts, cleanChat))
                ) {
                    throw firstError
                }
                var lastError = firstError
                repeat(groupInfoReturnRetryCount.coerceAtMost(DEFAULT_GROUP_INFO_RETURN_RETRY_COUNT).coerceAtLeast(0)) {
                    groupInfoReturnDelay(groupInfoReturnRetryDelayMs.coerceAtLeast(0L))
                    val retry = readWindow(openedWindowId)
                        ?: return@repeat
                    if (retry.packageName != WECHAT_PACKAGE || retry.windowId != openedWindowId ||
                        (if (isGroup) hasConflictingGroupHeader(retry.headerTexts, retry.topBarTexts, cleanChat)
                         else hasConflictingPrivateHeader(retry.headerTexts, retry.topBarTexts, cleanChat))
                    ) {
                        throw CmdError("confirm_mismatch", "聊天信息页核验后窗口或群标题发生变化，已中止")
                    }
                    try {
                        verifyVoiceChatWindow(
                            retry,
                            expectedChat = cleanChat,
                            expectedWindowId = openedWindowId,
                            isGroup = isGroup,
                            verifiedViaChatInfo = viaChatInfo,
                            verifiedWindowId = lockedWindowId,
                            verifiedPreHeaders = preHeaders,
                        )
                        return retry
                    } catch (retryError: CmdError) {
                        if (retryError.code != "confirm_mismatch") throw retryError
                        lastError = retryError
                    }
                }
                throw lastError
            }
        }
        val settledInitialSnap = verifyInitialWithSettling(initialSnap)

        val existingHold = findVoiceHoldNode(
            settledInitialSnap.composerNodes,
            settledInitialSnap.screenHeight,
            settledInitialSnap.screenWidth,
        )
        if (existingHold == null) {
            val switchBtn = findSwitchToVoiceNode(
                settledInitialSnap.composerNodes,
                settledInitialSnap.screenWidth,
                settledInitialSnap.screenHeight,
            ) ?: throw CmdError("voice_switch_failed", "未找到左下角「切换到按住说话」按钮")

            if (!clickNode(switchBtn)) {
                throw CmdError("voice_switch_failed", "点击「切换到按住说话」失败")
            }

            val appeared = waitForHold(switchTimeoutMs) {
                val cur = readWindow(openedWindowId) ?: return@waitForHold null
                if (cur.packageName != WECHAT_PACKAGE || cur.windowId != openedWindowId) {
                    return@waitForHold null
                }
                findVoiceHoldNode(cur.composerNodes, cur.screenHeight, cur.screenWidth)
            }
            if (appeared == null) {
                throw CmdError(
                    "voice_button_not_found",
                    "切换语音模式后 ${switchTimeoutMs}ms 内未找到「按住 说话」按钮"
                )
            }
        }

        // 最终二次核验：确认切换期间未串窗，且窗口仍是命令指定的私聊或群聊。
        val finalSnap = readWindow(openedWindowId)
            ?: throw CmdError("not_target_app", "二次核验时前台已离开微信窗口")
        verifyVoiceChatWindow(
            finalSnap,
            expectedChat = cleanChat,
            expectedWindowId = openedWindowId,
            isGroup = isGroup,
            verifiedViaChatInfo = viaChatInfo,
            verifiedWindowId = lockedWindowId,
            verifiedPreHeaders = preHeaders,
        )

        val finalHold = findVoiceHoldNode(
            finalSnap.composerNodes,
            finalSnap.screenHeight,
            finalSnap.screenWidth,
        ) ?: throw CmdError("voice_button_not_found", "二次核验时未找到「按住 说话」按钮")

        return buildReceipt(
            verifiedTitle = cleanChat,
            packageName = WECHAT_PACKAGE,
            holdBounds = finalHold.bounds,
            windowId = finalSnap.windowId,
            nowMs = nowMs(),
            isGroup = isGroup,
        )
    }

    /**
     * `CommandRunner.finally` 退回主屏策略：
     * - `prepare_voice_chat` 只要失败（`!succeeded`），无论 `touchedUi` 或 `return_home` 如何，一律返回 `true` 退回主屏/待命页；
     * - `prepare_voice_chat` 成功时默认停留在已核验的语音窗（`false`），除非显式传 `return_home=true`；
     * - 其他指令保持既有默认行为（`touchedUi` 且默认 `true`）。
     */
    fun shouldReturnHome(
        commandType: String,
        touchedUi: Boolean,
        succeeded: Boolean,
        explicitReturnHome: Boolean?,
    ): Boolean {
        if (commandType == "prepare_voice_chat") {
            return if (!succeeded) true else (explicitReturnHome ?: false)
        }
        if (!touchedUi) return false
        return explicitReturnHome ?: true
    }
}
