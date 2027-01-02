package io.github.tonieeie.sparedroid

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.app.PendingIntent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.util.concurrent.ThreadLocalRandom

class CmdError(val code: String, message: String) : Exception(message)

/**
 * 比对消息用的规范化：企业微信在 @名字 后面插不换行空格，换行和多个空格也不稳定，
 * 下面列出的空白字符连续多个折成一个普通空格，去掉首尾。
 *
 * 必须和服务器 rules.py 的 NORM_WS / norm() 一字不差。不能用 Kotlin 的 \s：
 * 它不认全角空格 　，而 Python 认，两边结果会对不上。
 */
const val NORM_WS = " \t\n\r\u000C\u000B 　    "
// 每个字符写成 \uXXXX 放进字符类，避免任何字符在正则里被当成特殊符号
private val NORM_RE = Regex("[" + NORM_WS.map { "\\u%04x".format(it.code) }.joinToString("") + "]+")

fun norm(s: String): String = NORM_RE.replace(s, " ").trim(' ')

/**
 * 手机上唯一会"动"企业微信的地方。只做三个原子动作，全都尽量不依赖控件 ID
 * （企业微信的资源 ID 是混淆过的，每个版本都可能变）：
 *
 *  - [openChat]：触发通知自带的点击意图打开会话，再核对标题栏确实是这个会话
 *  - [readScreen]：把当前界面所有文字按顺序读出来
 *  - [sendText]：找"唯一的可编辑输入框" → 填字 → 点文字为"发送"的按钮 → 确认输入框被清空
 *
 * 认不出来时一律报错停手，绝不猜着点 —— 发错群比不发严重得多。
 */
class BotAccessibilityService : AccessibilityService() {

    internal val ownerFlow = OwnerFlow(this)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var cfg: Config
    private var lastAutoDumpAt = 0L
    private val foregroundTracker = ForegroundChatTracker(ForegroundChatObserver.sharedDeduper)
    @Volatile private var foregroundScanPending = false
    @Volatile private var foregroundScanFirstQueuedAt = 0L
    private val foregroundScanRunnable = Runnable {
        foregroundScanPending = false
        foregroundScanFirstQueuedAt = 0L
        runCatching { scanForegroundWechatChat() }
    }

    override fun onServiceConnected() {
        cfg = Config(this)
        instance = this
        Status.accessibilityConnected = true
        Uploader.start(this)
        // 进程被系统杀掉后，无障碍服务会被重新绑定 —— 常驻服务从这里跟着起来
        KeepAliveService.ensureRunning(this)
    }

    override fun onDestroy() {
        markDisconnected()
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        markDisconnected()
        return super.onUnbind(intent)
    }

    private fun markDisconnected() {
        resetForegroundObservation()
        ownerFlow.disconnect()
        if (instance === this) instance = null
        Status.accessibilityConnected = false
        Status.error("无障碍服务被关闭")
    }

    override fun onInterrupt() {
        resetForegroundObservation()
        ownerFlow.disconnect()
    }

    fun notifyCommandBusy() {
        cancelForegroundScan()
        foregroundTracker.onCommandBusy()
        resetPrivateChatInfoVerification()
    }

    fun notifyCommandFinished() {
        cancelForegroundScan()
        foregroundTracker.reset()
    }

    private fun resetForegroundObservation() {
        cancelForegroundScan()
        foregroundTracker.onForegroundLeft()
        resetPrivateChatInfoVerification()
    }

    private fun cancelForegroundScan() {
        main.removeCallbacks(foregroundScanRunnable)
        foregroundScanPending = false
        foregroundScanFirstQueuedAt = 0L
    }

    private fun scheduleForegroundScan() {
        val now = System.currentTimeMillis()
        if (foregroundScanPending && (now - foregroundScanFirstQueuedAt) >= 1_200L) {
            return
        }
        main.removeCallbacks(foregroundScanRunnable)
        if (!foregroundScanPending) {
            foregroundScanFirstQueuedAt = now
        }
        foregroundScanPending = true
        main.postDelayed(foregroundScanRunnable, 650L)
    }

    private fun scanForegroundWechatChat() {
        if (!::cfg.isInitialized) return
        if (CommandRunner.busy || OwnerCapture.active || OwnerLane.local.active) {
            foregroundTracker.onCommandBusy()
            return
        }
        if (PrivateShare.WECHAT !in cfg.apps) {
            resetForegroundObservation()
            return
        }
        val selected = selectForegroundTargetWindow(PrivateShare.WECHAT)
        if (selected == null) {
            resetForegroundObservation()
            return
        }
        val root = selected.first
        if (!isChatComposerReady(root)) {
            resetForegroundObservation()
            return
        }
        val frame = buildForegroundChatFrame(root)
        val emissions = foregroundTracker.observe(frame, cfg.botName, System.currentTimeMillis())
        for (emission in emissions) {
            val payload = JSONObject().apply {
                put("source", "foreground_a11y")
                put("foreground_verified", true)
                put("foreground_seq", emission.seq)
                if (emission.sessionId.isNotEmpty()) {
                    put("foreground_session_id", emission.sessionId)
                }
                put("package", PrivateShare.WECHAT)
                put("post_time", emission.observedAtMs)
                put("chat", emission.chat)
                put("title", emission.chat)
                put("text", emission.text)
                put("is_group", emission.isGroup)
                put("mentioned", emission.mentioned)
                put("can_reply", false)
                put("can_quick_reply", false)
            }
            EventQueue.get(this).enqueue("notification", payload, cfg.deviceId)
        }
    }

    private fun buildForegroundChatFrame(root: AccessibilityNodeInfo): ForegroundChatFrame {
        val m = resources.displayMetrics
        val headerBottom = voiceSnapshotHeaderBottom(root)
        var composerTop = (m.heightPixels * 0.85).toInt()
        val rect = Rect()
        findEditable(root)?.let { ed ->
            ed.getBoundsInScreen(rect)
            if (rect.top > headerBottom) composerTop = minOf(composerTop, rect.top)
        }
        findVoiceHoldButton(root)?.let { hold ->
            hold.getBoundsInScreen(rect)
            if (rect.top > headerBottom) composerTop = minOf(composerTop, rect.top)
        }
        val snap = snapshotVoiceWindow(root).first
        val visibleNodes = mutableListOf<ChatTextNode>()
        val allOnScreenNodes = mutableListOf<ChatTextNode>()
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            val txt = n.text?.toString()
            val desc = n.contentDescription?.toString()
            if (txt.isNullOrBlank() && desc.isNullOrBlank()) return@walk
            n.getBoundsInScreen(rect)
            if (!isOnScreenBounds(rect)) return@walk
            if (rect.centerY() !in headerBottom until composerTop) return@walk
            val item = ChatTextNode(
                text = txt,
                contentDescription = desc,
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom,
                editable = n.isEditable,
                clickable = n.isClickable,
            )
            allOnScreenNodes.add(item)
            if (n.isVisibleToUser) visibleNodes.add(item)
        }
        val verifiedPrivateChat = if (
            lastPrivateChatInfoVerified &&
            lastPrivateChatInfoWindowId == root.windowId &&
            !lastPrivateChatInfoChat.isNullOrBlank()
        ) {
            lastPrivateChatInfoChat
        } else {
            null
        }
        return ForegroundChatFrame(
            windowId = root.windowId,
            packageName = root.packageName?.toString(),
            composerReady = true,
            screenWidth = m.widthPixels,
            screenHeight = m.heightPixels,
            headerBottom = headerBottom,
            composerTop = composerTop,
            headerTexts = snap.headerTexts,
            topBarTexts = snap.topBarTexts,
            nodes = visibleNodes.ifEmpty { allOnScreenNodes },
            verifiedPrivateChat = verifiedPrivateChat,
        )
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        // 系统回调里抛出的异常会让整个 App 崩掉，有的手机会顺手把崩过的无障碍服务关掉。
        try {
            onEvent(e)
        } catch (t: Throwable) {
            Status.error("无障碍事件处理出错：$t")
        }
    }

    private fun onEvent(e: AccessibilityEvent) {
        if (OwnerCapture.active || OwnerLane.local.active) {
            cancelForegroundScan()
            foregroundTracker.onCommandBusy()
            resetPrivateChatInfoVerification()
            runCatching { ownerFlow.event(e) }.onFailure { ownerFlow.disconnect() }
            return
        }
        val pkg = e.packageName?.toString()
        val isWindowStateChanged = e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isContentOrScrollChanged =
            e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED

        if (pkg !in cfg.apps) {
            val action = ForegroundChatObserver.classifyAccessibilityEvent(
                packageName = pkg,
                controlledApps = cfg.apps,
                isWindowStateChanged = isWindowStateChanged,
                isContentOrScrollChanged = isContentOrScrollChanged,
                wechatWindowPresent = if (isWindowStateChanged) {
                    appRoots().any { it.packageName?.toString() == PrivateShare.WECHAT }
                } else {
                    true
                },
            )
            if (action == ForegroundEventAction.RESET_BASELINE) {
                resetForegroundObservation()
            }
            return
        }
        Status.lastWeComEventAt = System.currentTimeMillis()

        if (CommandRunner.busy) {
            cancelForegroundScan()
            foregroundTracker.onCommandBusy()
            return
        }

        val action = ForegroundChatObserver.classifyAccessibilityEvent(
            packageName = pkg,
            controlledApps = cfg.apps,
            isWindowStateChanged = isWindowStateChanged,
            isContentOrScrollChanged = isContentOrScrollChanged,
            wechatWindowPresent = if (pkg != PrivateShare.WECHAT && !isWindowStateChanged) {
                appRoots().any { it.packageName?.toString() == PrivateShare.WECHAT }
            } else {
                true
            },
        )
        when (action) {
            ForegroundEventAction.RESET_BASELINE -> resetForegroundObservation()
            ForegroundEventAction.SCHEDULE_SCAN -> {
                if (isWindowStateChanged) {
                    val cls = e.className?.toString().orEmpty()
                    val nonChatWechatActivity = cls.startsWith("${PrivateShare.WECHAT}.") &&
                        !cls.contains("Chatting", ignoreCase = true)
                    val activeWechat = selectForegroundTargetWindow(PrivateShare.WECHAT)?.first
                    if (nonChatWechatActivity || activeWechat == null || !isChatComposerReady(activeWechat)) {
                        resetForegroundObservation()
                    } else {
                        if (lastPrivateChatInfoVerified && activeWechat.windowId != lastPrivateChatInfoWindowId) {
                            resetPrivateChatInfoVerification()
                        }
                        scheduleForegroundScan()
                    }
                } else {
                    scheduleForegroundScan()
                }
            }
            ForegroundEventAction.NONE -> Unit
        }

        // 侦察模式：每换一个界面，等内容加载完再导出整棵树。执行指令期间不导，免得刷屏。
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            cfg.dumpMode && !CommandRunner.busy
        ) {
            val now = System.currentTimeMillis()
            if (now - lastAutoDumpAt < 2_000) return
            lastAutoDumpAt = now
            val activity = e.className?.toString()
            main.postDelayed({ runCatching { enqueueDump("auto", activity) } }, 1_000)
        }
    }

    fun enqueueDump(reason: String, activity: String? = null) {
        if (OwnerCapture.active || OwnerLane.local.active) return
        val root = appRoot() ?: return
        val payload = JSONObject().apply {
            put("reason", reason)
            put("package", root.packageName?.toString())
            put("activity", activity)
            put("screen", screenSize())
            put("tree", TreeDumper.tree(root))
        }
        EventQueue.get(this).enqueue("ui_dump", payload, cfg.deviceId)
    }

    @Volatile private var lastGroupChatInfoVerified = false
    @Volatile private var lastGroupChatInfoWindowId = -1
    @Volatile private var lastGroupChatInfoPreHeaders: Set<String> = emptySet()
    @Volatile private var lastPrivateChatInfoVerified = false
    @Volatile private var lastPrivateChatInfoWindowId = -1
    @Volatile private var lastPrivateChatInfoPreHeaders: Set<String> = emptySet()
    @Volatile private var lastPrivateChatInfoChat: String? = null
    @Volatile private var lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(
        tapped = false,
        opened = false,
        nodeCount = 0,
        result = null,
        errorCode = "none",
    )

    // ---------- 以下供 CommandRunner 在后台线程调用 ----------

    /**
     * [app] 是服务器指定的聊天应用（企业微信 / 微信）。给了就只认那个应用里的这个会话，
     * 免得企业微信群和微信群同名时进错地方；没给（旧服务器）就先认企业微信，再认任何应用。
     *
     * 默认仅使用 [ChatRegistry] 中缓存的同类型通知意图；仅当服务器显式下发
     * [allowSearch]=true（如白名单定时群推且最近无通知或 App 刚重启）时，才允许
     * 拉起目标应用首页并在聊天列表/搜索结果中精确唯一匹配目标会话，打开后仍强制执行
     * [titleMatches] 顶栏群名与成员数校验，歧义或标题不符一律中止。
     */
    fun openChat(
        chat: String,
        app: String = "",
        expectedGroup: Boolean? = null,
        allowSearch: Boolean = false,
        allowGroupChatInfoVerify: Boolean = false,
    ): Int {
        resetPrivateChatInfoVerification()
        resetGroupChatInfoVerification()
        if (allowGroupChatInfoVerify && expectedGroup == true) {
            val current = appRoots().firstOrNull {
                it.packageName?.toString() == PrivateShare.WECHAT && isChatComposerReady(it)
            }
            if (current != null) {
                val (snap, _) = snapshotVoiceWindow(current)
                if (VoiceChatPrepare.isGroupChatFastPathReady(snap, chat, composerReady = true)) {
                    return current.windowId
                }
                if (VoiceChatPrepare.shouldVerifyGroupChatInfoFromPrecheck(
                        snapshot = snap,
                        expectedChat = chat,
                        composerReady = true,
                        titleMatched = titleMatches(current, chat, expectedGroup),
                    )
                ) {
                    try {
                        val verified = verifyOpenedGroupViaChatInfo(chat)
                        if (verified >= 0) return verified
                    } catch (_: CmdError) {
                        resetGroupChatInfoVerification()
                    }
                }
            }
        }
        if (expectedGroup == false && (app.isEmpty() || app == PrivateShare.WECHAT)) {
            val current = appRoots().firstOrNull { it.packageName?.toString() == PrivateShare.WECHAT && isChatComposerReady(it) }
            if (current != null) {
                if (titleMatches(current, chat, false)) {
                    return current.windowId
                }
                val snap = snapshotVoiceWindow(current).first
                if (!(snap.headerTexts + snap.topBarTexts).any(::hasGroupMemberCount) &&
                    !VoiceChatPrepare.hasConflictingPrivateHeader(snap.headerTexts, snap.topBarTexts, chat) &&
                    snap.leftAvatarOwners.all { normalizeUiText(it) == normalizeUiText(chat) }
                ) {
                    val verified = runCatching { verifyOpenedPrivateViaChatInfo(chat) }
                        .onFailure { resetPrivateChatInfoVerification() }
                        .getOrDefault(-1)
                    if (verified >= 0) return verified
                }
            }
        }
        val entry = (if (app.isNotEmpty()) ChatRegistry.get(chat, app, expectedGroup)
                     else ChatRegistry.get(chat, WEWORK_PACKAGE, expectedGroup)
                         ?: ChatRegistry.get(chat, null, expectedGroup))

        if (entry == null) {
            if (!allowSearch) {
                throw CmdError(
                    "no_route",
                    "最近没有收到「$chat」对应类型的通知，打不开这个会话（App 重启后要等对方再发一条）"
                )
            }
            return openChatViaLauncherSearch(chat, app, expectedGroup, allowGroupChatInfoVerify)
        }

        val opts: Bundle? = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                ).toBundle()
        } else null

        // On Android 14–16 a notification PendingIntent can wake the process before
        // the target chat Activity finishes attaching; retry the same intent if the
        // first attempt does not surface a matching chat root.
        var matchedWindowId = -1
        repeat(3) { attempt ->
            if (matchedWindowId >= 0) return@repeat
            try {
                entry.intent.send(this, 0, null, null, null, null, opts)
            } catch (e: PendingIntent.CanceledException) {
                if (allowSearch) {
                    return openChatViaLauncherSearch(chat, app, expectedGroup, allowGroupChatInfoVerify)
                }
                if (attempt == 0) {
                    throw CmdError("intent_canceled", "「$chat」的通知已失效，等对方再发一条")
                }
            }
            matchedWindowId = waitFor(if (attempt == 0) 4_000 else 3_000) {
                appRoots().firstOrNull {
                    val ready = isChatComposerReady(it)
                    if (!ready) return@firstOrNull false
                    if (allowGroupChatInfoVerify && expectedGroup == true) {
                        val (snap, _) = snapshotVoiceWindow(it)
                        VoiceChatPrepare.isGroupChatFastPathReady(snap, chat, composerReady = true)
                    } else {
                        titleMatches(it, chat, expectedGroup)
                    }
                }?.windowId
            } ?: -1
        }
        if (matchedWindowId < 0 && allowGroupChatInfoVerify && expectedGroup == true) {
            matchedWindowId = verifyOpenedGroupViaChatInfo(chat)
        }
        if (matchedWindowId < 0 && expectedGroup == false) {
            val current = appRoots().firstOrNull { it.packageName?.toString() == PrivateShare.WECHAT && isChatComposerReady(it) }
            if (current != null && !titleMatches(current, chat, false)) {
                matchedWindowId = runCatching { verifyOpenedPrivateViaChatInfo(chat) }
                    .onFailure { resetPrivateChatInfoVerification() }
                    .getOrDefault(-1)
            }
        }
        if (matchedWindowId < 0) {
            if (allowSearch) {
                return openChatViaLauncherSearch(chat, app, expectedGroup, allowGroupChatInfoVerify)
            }
            throw CmdError(
                "chat_not_opened",
                "打开后没认出「$chat」的聊天界面（标题/会话类型不符或没有输入框），已停止，不发送"
            )
        }
        return matchedWindowId
    }

    private fun findChatInfoButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val m = resources.displayMetrics
        val topLimit = (m.heightPixels * 0.15).toInt()
        val minCenterX = (m.widthPixels * 0.72).toInt()
        val r = Rect()
        var visibleClickable: AccessibilityNodeInfo? = null
        var visibleAny: AccessibilityNodeInfo? = null
        var fallback: AccessibilityNodeInfo? = null
        TreeDumper.walk(root) { n ->
            if (visibleClickable != null || n.isEditable) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r) || r.top >= topLimit || r.centerX() <= minCenterX) return@walk
            if (!isChatInfoControlLabel(n.text?.toString()) && !isChatInfoControlLabel(n.contentDescription?.toString())) return@walk
            if (n.isVisibleToUser && n.isClickable && visibleClickable == null) visibleClickable = n
            if (n.isVisibleToUser && visibleAny == null) visibleAny = n
            if (fallback == null) fallback = n
        }
        return visibleClickable ?: visibleAny ?: fallback
    }

    private fun chatInfoHasGroupNameLabel(root: AccessibilityNodeInfo): Boolean {
        var hit = false
        val r = Rect()
        TreeDumper.walk(root) { n ->
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            if (VoiceChatPrepare.nodeShowsGroupNameLabel(n.text?.toString(), n.contentDescription?.toString())) {
                hit = true
            }
        }
        return hit
    }

    private fun chatInfoPageFallbackVisible(root: AccessibilityNodeInfo): Boolean {
        var hit = false
        val r = Rect()
        TreeDumper.walk(root) { n ->
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            if (VoiceChatPrepare.isChatInfoFallbackText(n.text?.toString()) ||
                VoiceChatPrepare.isChatInfoFallbackText(n.contentDescription?.toString())
            ) {
                hit = true
            }
        }
        return hit
    }

    private fun resetGroupChatInfoVerification() {
        lastGroupChatInfoVerified = false
        lastGroupChatInfoWindowId = -1
        lastGroupChatInfoPreHeaders = emptySet()
    }

    private fun resetPrivateChatInfoVerification() {
        lastPrivateChatInfoVerified = false
        lastPrivateChatInfoWindowId = -1
        lastPrivateChatInfoPreHeaders = emptySet()
        lastPrivateChatInfoChat = null
    }

    private fun privateChatInfoTitleVisible(root: AccessibilityNodeInfo): Boolean {
        var found = false
        TreeDumper.walk(root) { node ->
            val values = listOf(node.text?.toString(), node.contentDescription?.toString())
            if (values.any { raw ->
                    val text = normalizeUiText(raw).trimEnd(',', '，', '、', ':', '：').trim()
                    text.equals("聊天信息", ignoreCase = true) || text.equals("Chat Info", ignoreCase = true)
                }
            ) found = true
        }
        return found
    }

    private fun collectChatInfoNodes(root: AccessibilityNodeInfo): List<VoiceChatPrepare.GroupChatInfoNode> {
        val nodes = mutableListOf<VoiceChatPrepare.GroupChatInfoNode>()
        val r = Rect()
        TreeDumper.walk(root) { node ->
            if (node.isEditable) return@walk
            node.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            nodes += VoiceChatPrepare.GroupChatInfoNode(
                text = node.text?.toString().orEmpty(),
                contentDescription = node.contentDescription?.toString().orEmpty(),
                left = r.left, top = r.top, right = r.right, bottom = r.bottom,
            )
        }
        return nodes
    }

    private fun verifyOpenedPrivateViaChatInfo(chat: String): Int {
        resetPrivateChatInfoVerification()
        val root = appRoots().firstOrNull {
            it.packageName?.toString() == PrivateShare.WECHAT && isChatComposerReady(it)
        } ?: return -1
        val snap = snapshotVoiceWindow(root).first
        if ((snap.headerTexts + snap.topBarTexts).any(::hasGroupMemberCount) ||
            snap.leftAvatarOwners.any { normalizeUiText(it) != normalizeUiText(chat) }
        ) throw CmdError("confirm_mismatch", "当前窗口存在冲突私聊或群聊证据")
        val preHeaders = snap.headerTexts.map(::normalizeUiText).filter { it.isNotEmpty() && !isBenignHeaderNoise(it) }.toSet()
        val windowId = root.windowId
        val button = findChatInfoButton(root) ?: throw CmdError("chat_not_opened", "未找到右上角聊天信息按钮")
        val tapped = click(button)
        if (!tapped) throw CmdError("click_failed", "点击聊天信息按钮失败")
        var opened = false
        try {
            val infoRoot = waitFor(2_500) { currentWechatRoot(::privateChatInfoTitleVisible) }
                ?: throw CmdError("confirm_mismatch", "点击后未进入私聊聊天信息页")
            opened = true
            val result = VoiceChatPrepare.verifyPrivateChatInfoPage(collectChatInfoNodes(infoRoot), chat)
            if (!result.ok) throw CmdError(result.errorCode ?: "confirm_mismatch", "聊天信息页未能确认目标私聊")
        } finally {
            if (opened || tapped) performGlobalAction(GLOBAL_ACTION_BACK)
        }
        fun settled(): AccessibilityNodeInfo? = appRoots().firstOrNull {
            if (it.packageName?.toString() != PrivateShare.WECHAT || it.windowId != windowId ||
                !isChatComposerReady(it) || privateChatInfoTitleVisible(it) || chatInfoPageFallbackVisible(it)
            ) return@firstOrNull false
            val returned = snapshotVoiceWindow(it).first
            returned.packageName == PrivateShare.WECHAT &&
                !(returned.headerTexts + returned.topBarTexts).any(::hasGroupMemberCount) &&
                returned.leftAvatarOwners.all { owner -> normalizeUiText(owner) == normalizeUiText(chat) } &&
                returned.headerTexts.all { text ->
                    val clean = normalizeUiText(text)
                    clean.isEmpty() || isBenignHeaderNoise(clean) || clean in preHeaders
                }
        }
        if (waitFor(2_500) { settled() } == null) {
            resetPrivateChatInfoVerification()
            throw CmdError("confirm_mismatch", "私聊聊天信息页核验后未回到稳定窗口")
        }
        Thread.sleep(150)
        val back = settled() ?: run {
            resetPrivateChatInfoVerification()
            throw CmdError("confirm_mismatch", "私聊聊天信息页返回过渡未稳定")
        }
        lastPrivateChatInfoVerified = true
        lastPrivateChatInfoWindowId = back.windowId
        lastPrivateChatInfoPreHeaders = preHeaders
        lastPrivateChatInfoChat = normalizeUiText(chat)
        return back.windowId
    }

    private fun currentWechatRoot(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        return appRoots().firstOrNull { it.packageName?.toString() == PrivateShare.WECHAT && predicate(it) }
    }

    private fun collectGroupChatInfo(root: AccessibilityNodeInfo): VoiceChatPrepare.GroupChatInfoSnapshot {
        val m = resources.displayMetrics
        val headerBottom = VoiceChatPrepare.computeHeaderBottom(m.heightPixels, locateMoreInfoBottom(root, (m.heightPixels * 0.15).toInt()))
        val nodes = mutableListOf<VoiceChatPrepare.GroupChatInfoNode>()
        val r = Rect()
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            nodes.add(
                VoiceChatPrepare.GroupChatInfoNode(
                    text = n.text?.toString().orEmpty(),
                    contentDescription = n.contentDescription?.toString().orEmpty(),
                    left = r.left,
                    top = r.top,
                    right = r.right,
                    bottom = r.bottom,
                ),
            )
        }
        return VoiceChatPrepare.assembleGroupChatInfo(
            packageName = root.packageName?.toString().orEmpty(),
            nodes = nodes,
            headerBottom = headerBottom,
        )
    }

    /**
     * 群语音顶栏隐藏时的聊天信息页核验。未进入聊天页返回 -1；核验失败抛错。
     * 只要打开过信息页，返回前都先 BACK。
     */
    private fun verifyOpenedGroupViaChatInfo(chat: String): Int {
        val root = appRoots().firstOrNull {
            it.packageName?.toString() == PrivateShare.WECHAT && isChatComposerReady(it)
        } ?: return -1
        val snap = snapshotVoiceWindow(root).first
        if (VoiceChatPrepare.hasConflictingGroupHeader(snap.headerTexts, snap.topBarTexts, chat)) {
            lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(false, false, 0, null, "confirm_mismatch")
            throw CmdError("confirm_mismatch", "顶栏已出现其他群标题，未进入聊天信息页")
        }
        val preHeaders = snap.headerTexts.map(::normalizeUiText)
            .filter { it.isNotEmpty() && !isNavigationOrUnreadBadge(it) }
            .toSet()
        val chatWindowId = root.windowId
        val button = findChatInfoButton(root)
        if (button == null) {
            lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(false, false, 0, null, "chat_not_opened")
            throw CmdError("chat_not_opened", "未找到右上角聊天信息按钮")
        }
        val tapped = click(button)
        if (!tapped) {
            lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(false, false, 0, null, "click_failed")
            throw CmdError("click_failed", "点击聊天信息按钮失败")
        }
        var opened = false
        var result: VoiceChatPrepare.GroupChatInfoResult? = null
        var nodeCount = 0
        try {
            val labeledRoot = waitFor(2_500) { currentWechatRoot(::chatInfoHasGroupNameLabel) }
            val infoRoot = if (labeledRoot != null) {
                Thread.sleep(250)
                currentWechatRoot { chatInfoHasGroupNameLabel(it) || chatInfoPageFallbackVisible(it) } ?: labeledRoot
            } else {
                currentWechatRoot(::chatInfoPageFallbackVisible)
            }
            if (infoRoot == null) {
                lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(true, false, 0, null, "confirm_mismatch")
                throw CmdError("confirm_mismatch", "点击后未进入聊天信息页")
            }
            opened = true
            val infoSnap = collectGroupChatInfo(infoRoot)
            nodeCount = infoSnap.texts.size
            result = VoiceChatPrepare.verifyGroupChatInfoPage(infoSnap, chat)
        } finally {
            if (opened || tapped) performGlobalAction(GLOBAL_ACTION_BACK)
        }
        val checked = result
        val err = checked?.errorCode ?: "confirm_mismatch"
        lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(
            tapped = true,
            opened = opened,
            nodeCount = nodeCount,
            result = checked,
            errorCode = err,
        )
        if (checked == null || !checked.ok) {
            throw CmdError(err, "聊天信息页未能确认目标群聊")
        }
        fun settledBackRoot(): AccessibilityNodeInfo? = appRoots().firstOrNull {
            if (it.packageName?.toString() != PrivateShare.WECHAT ||
                it.windowId != chatWindowId ||
                !isChatComposerReady(it) ||
                chatInfoHasGroupNameLabel(it) ||
                chatInfoPageFallbackVisible(it)
            ) {
                return@firstOrNull false
            }
            val returned = snapshotVoiceWindow(it).first
            VoiceChatPrepare.isSettledGroupChatInfoReturn(returned, chat, preHeaders)
        }
        val firstBackRoot = waitFor(2_500) { settledBackRoot() }
        if (firstBackRoot == null) {
            throw CmdError("confirm_mismatch", "聊天信息页核验后未回到稳定的原聊天窗口")
        }
        Thread.sleep(150)
        val backRoot = settledBackRoot()
            ?: throw CmdError("confirm_mismatch", "聊天信息页核验后原聊天窗口过渡未稳定")
        lastGroupChatInfoVerified = true
        lastGroupChatInfoWindowId = backRoot.windowId
        lastGroupChatInfoPreHeaders = preHeaders
        return backRoot.windowId
    }

    private fun isOnScreenBounds(r: Rect): Boolean {
        if (r.isEmpty) return false
        val m = resources.displayMetrics
        return r.right > 0 && r.bottom > 0 &&
            r.left < m.widthPixels && r.top < m.heightPixels &&
            r.centerX() in 0 until m.widthPixels &&
            r.centerY() in 0 until m.heightPixels
    }

    /** 返回 `(isVisibleToUser 文本节点数, 屏内全部合法 bounds 文本节点数)`。 */
    private fun countTextNodes(root: AccessibilityNodeInfo): Pair<Int, Int> {
        var visibleTextCount = 0
        var onScreenTextCount = 0
        val r = Rect()
        TreeDumper.walk(root) { n ->
            if (n.text.isNullOrBlank() && n.contentDescription.isNullOrBlank()) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            onScreenTextCount++
            if (n.isVisibleToUser) visibleTextCount++
        }
        return visibleTextCount to onScreenTextCount
    }

    private fun isOnWechatHomeScreen(root: AccessibilityNodeInfo): Boolean {
        val m = resources.displayMetrics
        val minTabTop = (m.heightPixels * 0.85).toInt()
        val r = Rect()
        fun detect(requireVisible: Boolean): Boolean {
            var hasWechatTab = false
            var hasContactsTab = false
            TreeDumper.walk(root) { n ->
                if (requireVisible && !n.isVisibleToUser) return@walk
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t != "微信" && t != "Chats" && t != "通讯录" && t != "Contacts") return@walk
                n.getBoundsInScreen(r)
                if (isOnScreenBounds(r) && r.top >= minTabTop) {
                    if (t == "微信" || t == "Chats") hasWechatTab = true
                    if (t == "通讯录" || t == "Contacts") hasContactsTab = true
                }
            }
            return hasWechatTab && hasContactsTab
        }
        return detect(requireVisible = true) || detect(requireVisible = false)
    }

    /**
     * 遍历所有无障碍窗口（优先 `TYPE_APPLICATION`，同时检查 `rootInActiveWindow`），
     * 收集全部 `packageName == targetPkg` 的非空候选窗口根并按节点丰富度与真实微信 UI 控件评分选出主窗口。
     *
     * Android 14–16 上 `rootInActiveWindow` 常滞后指向 `com.android.systemui` 或 `launcher3`，
     * 且微信 8.x 前台常同时存在多层 `TYPE_APPLICATION` 窗口（空壳/浮层 + 主窗）；
     * 因此绝不因 `rootInActiveWindow` 为其他包而短路，仅当不存在任何已渲染的 `targetPkg` 窗口时返回 `null`。
     */
    private fun selectForegroundTargetWindow(
        targetPkg: String,
        chat: String? = null,
        expectedGroup: Boolean? = null,
        allowGroupChatInfoVerify: Boolean = false,
    ): Pair<AccessibilityNodeInfo, VoiceChatPrepare.LaunchWindowState>? {
        data class RawEntry(
            val root: AccessibilityNodeInfo,
            val isApplicationWindow: Boolean,
            val isActiveOrFocused: Boolean,
            val nodeCount: Int,
        )

        val rawEntries = mutableListOf<RawEntry>()
        windows.forEach { w ->
            val r = w.root ?: return@forEach
            runCatching { r.refresh() }
            if (r.packageName?.toString() != targetPkg) return@forEach
            val nodes = countNodes(r)
            if (nodes <= 0) return@forEach
            rawEntries.add(
                RawEntry(
                    root = r,
                    isApplicationWindow = w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                    isActiveOrFocused = w.isActive || w.isFocused,
                    nodeCount = nodes,
                )
            )
        }
        rootInActiveWindow?.let { activeRoot ->
            runCatching { activeRoot.refresh() }
            if (activeRoot.packageName?.toString() == targetPkg) {
                val nodes = countNodes(activeRoot)
                if (nodes > 0) {
                    rawEntries.add(
                        RawEntry(
                            root = activeRoot,
                            isApplicationWindow = true,
                            isActiveOrFocused = true,
                            nodeCount = nodes,
                        )
                    )
                }
            }
        }
        if (rawEntries.isEmpty()) return null

        val deduped = rawEntries
            .groupBy { it.root.windowId }
            .values
            .map { sameWin ->
                sameWin.maxWith(
                    compareBy<RawEntry>(
                        { if (it.isApplicationWindow) 1 else 0 },
                        { it.nodeCount },
                        { if (it.isActiveOrFocused) 1 else 0 },
                    )
                )
            }

        val candidates = deduped.mapIndexed { idx, entry ->
            val r = entry.root
            val (visibleTexts, onScreenTexts) = countTextNodes(r)
            val composerReady = isChatComposerReady(r)
            val targetReady = !chat.isNullOrEmpty() && composerReady && if (allowGroupChatInfoVerify && expectedGroup == true) {
                val (snap, _) = snapshotVoiceWindow(r)
                VoiceChatPrepare.isGroupChatFastPathReady(snap, chat, composerReady = true)
            } else {
                titleMatches(r, chat, expectedGroup)
            }
            val onHome = isOnWechatHomeScreen(r)
            val interactive = composerReady || onHome || findSearchEntry(r) != null
            VoiceChatPrepare.WindowCandidate(
                index = idx,
                windowId = r.windowId,
                packageName = r.packageName?.toString(),
                isApplicationWindow = entry.isApplicationWindow,
                isActiveOrFocused = entry.isActiveOrFocused,
                nodeCount = entry.nodeCount,
                visibleTextCount = visibleTexts,
                isTargetChatReady = targetReady,
                isOnWechatHome = onHome,
                hasInteractiveUi = interactive,
                onScreenTextCount = onScreenTexts,
            )
        }

        val best = VoiceChatPrepare.selectBestTargetWindow(candidates, targetPkg) ?: return null
        return deduped[best.index].root to best.toLaunchState()
    }

    private fun foregroundAppRoot(
        targetPkg: String,
        chat: String? = null,
        expectedGroup: Boolean? = null,
        allowGroupChatInfoVerify: Boolean = false,
    ): AccessibilityNodeInfo? =
        selectForegroundTargetWindow(targetPkg, chat, expectedGroup, allowGroupChatInfoVerify)?.first

    /**
     * 脱敏窗口诊断摘要（仅包含窗口总数、包名集合与各窗口类型/焦点/节点数，绝不包含任何聊天正文、联系人名或凭据）。
     */
    fun voiceWindowDiagnostics(): String {
        val allWindows = runCatching { windows }.getOrDefault(emptyList())
        val pkgs = linkedSetOf<String>()
        val wechatSummaries = mutableListOf<String>()
        for (w in allWindows) {
            val r = w.root ?: continue
            val pkg = r.packageName?.toString()?.trim().orEmpty()
            if (pkg.isNotEmpty()) pkgs.add(pkg)
            if (pkg == PrivateShare.WECHAT) {
                val nodes = runCatching { countNodes(r) }.getOrDefault(-1)
                val (visTexts, allTexts) = runCatching { countTextNodes(r) }.getOrDefault(-1 to -1)
                wechatSummaries.add("w${w.id}(t=${w.type},act=${w.isActive},foc=${w.isFocused},n=$nodes,vt=$visTexts,at=$allTexts)")
            }
        }
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: "null"
        return "windows=${allWindows.size} active_pkg=$activePkg visible_pkgs=${pkgs.sorted()} wechat=$wechatSummaries"
    }

    /**
     * 供 `CommandRunner` 写入失败回执 `diag` 字段的紧凑无 PII 诊断串（绝不含聊天名/联系人/正文/凭据）。
     */
    fun voiceDiagSummary(
        targetChat: String? = null,
        expectedGroup: Boolean? = null,
    ): String {
        val allWindows = runCatching { windows }.getOrDefault(emptyList())
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: "null"
        var targetWins = 0
        var maxNodes = 0
        var maxVisTexts = 0
        var maxAllTexts = 0
        fun inspect(r: AccessibilityNodeInfo) {
            if (r.packageName?.toString() != PrivateShare.WECHAT) return
            targetWins++
            val nodes = runCatching { countNodes(r) }.getOrDefault(0)
            val (visTexts, allTexts) = runCatching { countTextNodes(r) }.getOrDefault(0 to 0)
            if (nodes > maxNodes) maxNodes = nodes
            if (visTexts > maxVisTexts) maxVisTexts = visTexts
            if (allTexts > maxAllTexts) maxAllTexts = allTexts
        }
        for (w in allWindows) {
            w.root?.let(::inspect)
        }
        if (targetWins == 0) {
            runCatching { rootInActiveWindow }.getOrNull()?.let(::inspect)
        }
        val targetRoot = runCatching {
            appRoots().filter { it.packageName?.toString() == PrivateShare.WECHAT }
                .maxByOrNull { countNodes(it) }
        }.getOrNull()
        val cleanChat = targetChat?.trim().orEmpty()
        val titleEval = targetRoot?.let { evaluateTitleMatch(it, cleanChat, expectedGroup) }
            ?: TitleMatchEvaluation(false, if (cleanChat.isEmpty()) "rej_no_top_text" else "rej_not_wechat", 0, -1, -1, 0, false, 0)
        val titleOk = titleEval.matched
        val editable = targetRoot?.let { runCatching { findEditable(it) != null }.getOrDefault(false) } ?: false
        val holdFound = targetRoot?.let { runCatching { findVoiceHoldButton(it) != null }.getOrDefault(false) } ?: false
        val bottom = targetRoot?.let { runCatching { voiceBottomControlDiagnostics(it) }.getOrDefault(emptyList()) }
            ?: emptyList()
        return buildString {
            append("root_pkg=$activePkg|wins=${allWindows.size}|target_wins=$targetWins")
            append("|max_nodes=$maxNodes|vis_texts=$maxVisTexts|all_texts=$maxAllTexts")
            append("|title_ok=${if (titleOk) 1 else 0}|editable=${if (editable) 1 else 0}")
            append("|hold_found=${if (holdFound) 1 else 0}|bottom_cnt=${bottom.size}")
            append("|title_step=${titleEval.step}|top_text_cnt=${titleEval.topTextCount}")
            append("|top_y_min=${titleEval.topYMin}|top_y_max=${titleEval.topYMax}")
            append("|avatar_cnt=${titleEval.avatarCount}|avatar_bad=${if (titleEval.avatarBad) 1 else 0}")
            if (bottom.isNotEmpty()) append("|bottom=${bottom.joinToString(",")}")
            append('|')
            append(snapshotVerifyDiag(targetRoot, cleanChat, expectedGroup == true))
            append('|')
            append(headerShapeDiag(targetRoot, cleanChat))
            append('|')
            append(lastGroupChatInfoDiag)
        }
    }

    /** 只输出标题带结构位，绝不写入聊天名或界面原文。 */
    private fun headerShapeDiag(targetRoot: AccessibilityNodeInfo?, cleanChat: String): String {
        if (targetRoot == null) {
            return VoiceChatPrepare.summarizeHeaderShape(emptyList(), emptyList(), cleanChat)
        }
        return runCatching {
            val snap = snapshotVoiceWindow(targetRoot).first
            VoiceChatPrepare.summarizeHeaderShape(snap.headerTexts, snap.topBarTexts, cleanChat)
        }.getOrElse {
            VoiceChatPrepare.summarizeHeaderShape(emptyList(), emptyList(), cleanChat)
        }
    }

    /**
     * 对同一 targetRoot 复跑 snapshot + verify，只输出整数与固定错误码，绝不写入聊天名或界面原文。
     */
    private fun snapshotVerifyDiag(targetRoot: AccessibilityNodeInfo?, cleanChat: String, isGroup: Boolean): String {
        if (targetRoot == null) {
            return "snap_hdr_bottom=-1|snap_hdr_cnt=0|snap_top_cnt=0|snap_av=0|snap_verify_ok=0|snap_err=null_snapshot"
        }
        return runCatching {
            val headerBottom = voiceSnapshotHeaderBottom(targetRoot)
            val snap = snapshotVoiceWindow(targetRoot).first
            val hdrCnt = snap.headerTexts.size
            val topCnt = snap.topBarTexts.size
            val avCnt = snap.leftAvatarOwners.size
            try {
                VoiceChatPrepare.verifyVoiceChatWindow(
                    snap,
                    expectedChat = cleanChat,
                    isGroup = isGroup,
                    verifiedViaChatInfo = isGroup && lastGroupChatInfoVerified,
                    verifiedWindowId = lastGroupChatInfoWindowId.takeIf { it >= 0 },
                    verifiedPreHeaders = if (isGroup && lastGroupChatInfoVerified) lastGroupChatInfoPreHeaders else emptySet(),
                )
                "snap_hdr_bottom=$headerBottom|snap_hdr_cnt=$hdrCnt|snap_top_cnt=$topCnt|snap_av=$avCnt|snap_verify_ok=1|snap_err=none"
            } catch (e: CmdError) {
                "snap_hdr_bottom=$headerBottom|snap_hdr_cnt=$hdrCnt|snap_top_cnt=$topCnt|snap_av=$avCnt|snap_verify_ok=0|snap_err=${e.code}"
            }
        }.getOrElse { t ->
            val code = if (t is CmdError) t.code else "exception_${t.javaClass.simpleName}"
            "snap_hdr_bottom=-1|snap_hdr_cnt=0|snap_top_cnt=0|snap_av=0|snap_verify_ok=0|snap_err=$code"
        }
    }

    private data class TitleMatchEvaluation(
        val matched: Boolean,
        val step: String,
        val topTextCount: Int,
        val topYMin: Int,
        val topYMax: Int,
        val avatarCount: Int,
        val avatarBad: Boolean,
        val nonNavHeaderCount: Int,
    )

    private fun evaluateTitleMatch(
        root: AccessibilityNodeInfo,
        chat: String,
        expectedGroup: Boolean?,
    ): TitleMatchEvaluation {
        val m = resources.displayMetrics
        val limit = (m.heightPixels * 0.15).toInt()
        val r = Rect()
        val top = mutableListOf<Pair<String, Int>>()
        val avatars = mutableListOf<String>()
        return try {
            TreeDumper.walk(root) { n ->
                if (n.isEditable) return@walk
                n.getBoundsInScreen(r)
                if (!isOnScreenBounds(r) || r.top >= limit) return@walk
                listOf(n.text?.toString(), n.contentDescription?.toString()).forEach { raw ->
                    normalizeUiText(raw).takeIf { it.isNotEmpty() }?.let { top += it to r.top }
                }
                if (r.centerX() < m.widthPixels / 2) {
                    extractAvatarOwner(n.contentDescription?.toString())?.let { avatars += normalizeUiText(it) }
                }
            }
            val topTexts = top.map { it.first }
            val yMin = top.minOfOrNull { it.second } ?: -1
            val yMax = top.maxOfOrNull { it.second } ?: -1
            if (expectedGroup == false && dmHeaderRejectsGroup(topTexts)) return TitleMatchEvaluation(false, "rej_group_all_onscreen", top.size, yMin, yMax, avatars.size, avatars.any { it != normalizeUiText(chat) }, 0)
            val matched = titleMatchesLegacy(root, chat, expectedGroup)
            val avatarBad = avatars.any { it != normalizeUiText(chat) }
            val step = when {
                matched -> "matched_tier1"
                expectedGroup == true -> "rej_group_title_mismatch"
                avatarBad -> "rej_avatar_mismatch"
                else -> "rej_title_mismatch"
            }
            TitleMatchEvaluation(matched, step, top.size, yMin, yMax, avatars.size, avatarBad, 0)
        } catch (t: Throwable) {
            TitleMatchEvaluation(false, "rej_exception_${t.javaClass.simpleName}", top.size, top.minOfOrNull { it.second } ?: -1, top.maxOfOrNull { it.second } ?: -1, avatars.size, avatars.any { it != normalizeUiText(chat) }, 0)
        }
    }

    private fun voiceTitleDiagnostics(
        root: AccessibilityNodeInfo,
        chat: String,
        expectedGroup: Boolean?,
    ): Sextuple<String, Int, Int, Int, Int, Boolean> {
        val m = resources.displayMetrics
        val limit = (m.heightPixels * 0.15).toInt()
        val r = Rect()
        val texts = mutableListOf<Pair<String, Int>>()
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r) || r.top >= limit) return@walk
            listOf(n.text?.toString(), n.contentDescription?.toString()).forEach { raw ->
                val t = normalizeUiText(raw)
                if (t.isNotEmpty()) texts += t to r.top
            }
        }
        val topTexts = texts.map { it.first }
        if (expectedGroup == false && dmHeaderRejectsGroup(topTexts)) return Sextuple("group_marker", texts.size, texts.minOfOrNull { it.second } ?: -1, texts.maxOfOrNull { it.second } ?: -1, 0, false)
        val avatars = mutableListOf<String>()
        TreeDumper.walk(root) { n ->
            n.getBoundsInScreen(r)
            if (isOnScreenBounds(r) && r.centerX() < m.widthPixels / 2) extractAvatarOwner(n.contentDescription?.toString())?.let { avatars += normalizeUiText(it) }
        }
        val avatarBad = avatars.any { it != normalizeUiText(chat) }
        val titleOk = runCatching { titleMatches(root, chat, expectedGroup) }.getOrDefault(false)
        val reason = when {
            titleOk -> "ok"
            expectedGroup == false && dmHeaderRejectsGroup(topTexts) -> "group_marker"
            avatars.isNotEmpty() && avatarBad -> "avatar_mismatch"
            texts.isEmpty() -> "no_top_text"
            else -> "title_mismatch"
        }
        return Sextuple(reason, texts.size, texts.minOfOrNull { it.second } ?: -1, texts.maxOfOrNull { it.second } ?: -1, avatars.size, avatarBad)
    }

    private data class Sextuple<A, B, C, D, E, F>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E, val sixth: F)

    /**
     * Return only bounded, fixed-label metadata for the bottom composer controls.
     * Raw text and content descriptions are deliberately never included in diagnostics.
     */
    private fun voiceBottomControlDiagnostics(root: AccessibilityNodeInfo): List<String> {
        val m = resources.displayMetrics
        if (m.widthPixels <= 0 || m.heightPixels <= 0) return emptyList()
        val out = mutableListOf<String>()
        val bounds = Rect()
        TreeDumper.walk(root) { n ->
            if (out.size >= 4) return@walk
            n.getBoundsInScreen(bounds)
            if (!isOnScreenBounds(bounds) || bounds.top < (m.heightPixels * 0.80).toInt()) return@walk
            val labels = listOf(n.text?.toString(), n.contentDescription?.toString())
            val label = when {
                labels.any { VoiceChatPrepare.isVoiceHoldLabel(it) } -> "hold"
                labels.any { VoiceChatPrepare.isSwitchToVoiceLabel(it) } -> "to_voice"
                labels.any { VoiceChatPrepare.isSwitchToKeyboardLabel(it) } -> "to_kb"
                else -> "other"
            }
            val parentClickable = n.parent?.isClickable == true
            val parentLongClickable = n.parent?.isLongClickable == true
            if (label == "other" && !n.isClickable && !n.isLongClickable && !parentClickable && !parentLongClickable) {
                return@walk
            }
            val className = n.className?.toString()?.substringAfterLast('.')?.ifBlank { "Unknown" } ?: "Unknown"
            val yPct = (bounds.top * 100 / m.heightPixels).coerceIn(0, 100)
            val wPct = (bounds.width() * 100 / m.widthPixels).coerceIn(0, 100)
            out += "$className:c=${if (n.isClickable) 1 else 0}:lc=${if (n.isLongClickable) 1 else 0}:pc=${if (parentClickable) 1 else 0}:yPct=$yPct:wPct=$wPct:label=$label"
        }
        return out
    }

    private fun launchPackageToForeground(targetPkg: String, usePendingIntent: Boolean) {
        val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        } ?: throw CmdError("not_installed", "未安装目标聊天应用：$targetPkg")

        if (!usePendingIntent) {
            startActivity(launchIntent)
            return
        }
        val opts: Bundle? = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                ).toBundle()
        } else null
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        pi.send(this, 0, null, null, null, null, opts)
    }

    /**
     * 受控兜底开聊：拉起目标聊天应用主界面并等待前台首屏渲染就绪 → 优先在首页消息列表精确唯一匹配，
     * 否则点击顶部搜索按钮并按分区精确唯一匹配；打开后再次强校验顶栏标题与会话类型。
     */
    private fun openChatViaLauncherSearch(
        chat: String,
        app: String,
        expectedGroup: Boolean?,
        allowGroupChatInfoVerify: Boolean = false,
    ): Int {
        val targetPkg = app.ifEmpty {
            if (PrivateShare.WECHAT in cfg.apps) PrivateShare.WECHAT else cfg.apps.firstOrNull().orEmpty()
        }
        if (targetPkg.isEmpty() || targetPkg !in cfg.apps) {
            throw CmdError("not_allowed_app", "目标应用不在受控应用列表中：$targetPkg")
        }

        val m = resources.displayMetrics
        val minRowTop = (m.heightPixels * 0.11).toInt()

        fun bringTargetToForeground(): VoiceChatPrepare.LaunchWindowState =
            VoiceChatPrepare.ensureAppInForeground(
                targetPackage = targetPkg,
                primaryLaunch = {
                    runCatching { launchPackageToForeground(targetPkg, usePendingIntent = false) }
                        .onFailure { if (it is CmdError) throw it }
                },
                fallbackLaunch = { launchPackageToForeground(targetPkg, usePendingIntent = true) },
                readForegroundState = {
                    selectForegroundTargetWindow(
                        targetPkg,
                        chat,
                        expectedGroup,
                        allowGroupChatInfoVerify,
                    )?.second
                },
                waitForReady = { timeoutMs, probe -> waitFor(timeoutMs) { probe() } },
            )

        val readyState = bringTargetToForeground()
        if (readyState.isTargetChatReady) {
            return readyState.windowId
        }
        if (allowGroupChatInfoVerify && expectedGroup == true) {
            val current = appRoots().firstOrNull {
                it.packageName?.toString() == targetPkg &&
                    isChatComposerReady(it)
            }
            if (current != null) {
                val (snap, _) = snapshotVoiceWindow(current)
                if (VoiceChatPrepare.shouldVerifyGroupChatInfoFromPrecheck(
                        snapshot = snap,
                        expectedChat = chat,
                        composerReady = true,
                        titleMatched = titleMatches(current, chat, expectedGroup),
                    )
                ) {
                    try {
                        val verified = verifyOpenedGroupViaChatInfo(chat)
                        if (verified >= 0) return verified
                    } catch (_: CmdError) {
                        resetGroupChatInfoVerification()
                    }
                }
            }
        }

        // Brief settle if LauncherUI just appeared so bottom tabs finish laying out before any BACK press.
        if (!readyState.isOnWechatHome) {
            humanPause(350, 550)
        }

        // Step back up to 3 levels to return to the home chat list if we landed in another screen.
        repeat(3) {
            val curSelected = waitFor(1_500) {
                selectForegroundTargetWindow(targetPkg, chat, expectedGroup, allowGroupChatInfoVerify)
            }
            if (curSelected == null) {
                // If an earlier BACK exited WeChat back to launcher, bring WeChat back cleanly.
                val recovered = bringTargetToForeground()
                if (recovered.isTargetChatReady) return recovered.windowId
                return@repeat
            }
            val curState = curSelected.second
            if (curState.isTargetChatReady) {
                return curState.windowId
            }
            if (!VoiceChatPrepare.shouldStepBackToHome(curState, targetPkg)) {
                return@repeat
            }
            performGlobalAction(GLOBAL_ACTION_BACK)
            humanPause(500, 800)
        }

        // Ensure WeChat is actively in foreground on the home chat list (recover once if BACK exited it).
        val homeRootInitial = waitFor(2_500) {
            foregroundAppRoot(targetPkg, chat, expectedGroup, allowGroupChatInfoVerify)
        } ?: run {
            val recovered = bringTargetToForeground()
            if (recovered.isTargetChatReady) return recovered.windowId
            waitFor(2_500) {
                foregroundAppRoot(targetPkg, chat, expectedGroup, allowGroupChatInfoVerify)
            }
        }

        // Ensure the "微信" (Chats) tab is selected on home.
        homeRootInitial?.let { homeRoot ->
            fun findChatsTab(requireVisible: Boolean): AccessibilityNodeInfo? {
                var hit: AccessibilityNodeInfo? = null
                val r = Rect()
                TreeDumper.walk(homeRoot) { n ->
                    if (hit != null || (requireVisible && !n.isVisibleToUser)) return@walk
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    if (t != "微信" && t != "Chats") return@walk
                    n.getBoundsInScreen(r)
                    if (isOnScreenBounds(r) && r.top >= (m.heightPixels * 0.85).toInt()) {
                        hit = n
                    }
                }
                return hit
            }
            (findChatsTab(requireVisible = true) ?: findChatsTab(requireVisible = false))
                ?.let { click(it); humanPause(350, 600) }
        }

        fun collectRows(root: AccessibilityNodeInfo): Pair<List<ChatSearchMatch.RowItem>, List<AccessibilityNodeInfo>> {
            fun scan(requireVisible: Boolean): Pair<List<ChatSearchMatch.RowItem>, List<AccessibilityNodeInfo>> {
                val items = mutableListOf<ChatSearchMatch.RowItem>()
                val nodes = mutableListOf<AccessibilityNodeInfo>()
                val r = Rect()
                TreeDumper.walk(root) { n ->
                    if (n.isEditable || (requireVisible && !n.isVisibleToUser)) return@walk
                    val t = n.text?.toString()?.trim().orEmpty()
                    if (t.isEmpty()) return@walk
                    n.getBoundsInScreen(r)
                    if (!isOnScreenBounds(r) || r.top < minRowTop) return@walk
                    val idx = nodes.size
                    nodes.add(n)
                    items.add(ChatSearchMatch.RowItem(idx, t, r.top, r.bottom))
                }
                return items to nodes
            }
            val visibleRows = scan(requireVisible = true)
            return if (visibleRows.first.isNotEmpty()) visibleRows else scan(requireVisible = false)
        }

        fun clickAndVerify(node: AccessibilityNodeInfo): Int {
            if (!click(node)) throw CmdError("click_failed", "点击目标会话「$chat」失败")
            val openedWin = waitFor(4_500) {
                appRoots().firstOrNull {
                    it.packageName?.toString() == targetPkg &&
                        isChatComposerReady(it) &&
                        if (allowGroupChatInfoVerify && expectedGroup == true) {
                            val (snap, _) = snapshotVoiceWindow(it)
                            VoiceChatPrepare.isGroupChatFastPathReady(snap, chat, composerReady = true)
                        } else {
                            titleMatches(it, chat, expectedGroup)
                        }
                }?.windowId
            } ?: -1
            if (openedWin < 0 && allowGroupChatInfoVerify && expectedGroup == true) {
                return verifyOpenedGroupViaChatInfo(chat)
            }
            if (openedWin < 0 && expectedGroup == false) {
                val current = appRoots().firstOrNull { it.packageName?.toString() == PrivateShare.WECHAT && isChatComposerReady(it) }
                if (current != null && !titleMatches(current, chat, false)) {
                    val verified = runCatching { verifyOpenedPrivateViaChatInfo(chat) }
                        .onFailure { resetPrivateChatInfoVerification() }.getOrDefault(-1)
                    if (verified >= 0) return verified
                }
            }
            if (openedWin < 0) {
                throw CmdError(
                    "chat_not_opened",
                    "点进候选会话后未通过顶栏核验（标题/群类型不符或无输入框），已停止，不发送"
                )
            }
            return openedWin
        }

        // First try an exact, unambiguous match on the visible home chat list.
        val homeNow = waitFor(3_000) {
            foregroundAppRoot(targetPkg, chat, expectedGroup, allowGroupChatInfoVerify)
        }
            ?: run {
                android.util.Log.i("SpareDroidVoice", "openChatViaLauncherSearch homeNow=null ${voiceWindowDiagnostics()}")
                throw CmdError("not_target_app", "目标聊天应用未在前台：$targetPkg，${voiceWindowDiagnostics()}")
            }
        val (homeItems, homeNodes) = collectRows(homeNow)
        when (val pickHome = ChatSearchMatch.pick(homeItems, chat, expectedGroup, minTop = minRowTop)) {
            is ChatSearchMatch.PickOutcome.Unique -> return clickAndVerify(homeNodes[pickHome.index])
            is ChatSearchMatch.PickOutcome.Ambiguous -> throw CmdError(
                "chat_ambiguous",
                "首页消息列表发现 ${pickHome.count} 个与「$chat」同名的候选会话，已停止，不发送"
            )
            ChatSearchMatch.PickOutcome.NotFound -> Unit
        }

        // Fallback to in-app top search button -> exact section-filtered unique match.
        val searchBtn = findSearchEntry(homeNow)
            ?: throw CmdError("no_search", "首页未找到「$chat」且未定位到顶部搜索入口")
        if (!searchBtn.isEditable) {
            if (!click(searchBtn)) throw CmdError("click_failed", "点击顶部搜索按钮失败")
            humanPause(600, 950)
        }
        val box = waitFor(3_500) {
            appRoots().firstOrNull { it.packageName?.toString() == targetPkg }?.let { findEditable(it) }
        } ?: throw CmdError("no_search", "点击搜索后未出现搜索输入框")

        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        humanPause(250, 450)
        if (!box.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, chat) }
            )
        ) {
            throw CmdError("set_text_failed", "向搜索框填入群名失败")
        }

        var finalPick: ChatSearchMatch.PickOutcome = ChatSearchMatch.PickOutcome.NotFound
        var finalNodes: List<AccessibilityNodeInfo> = emptyList()
        var stableHits = 0
        var prevOutcome: ChatSearchMatch.PickOutcome? = null
        repeat(15) {
            Thread.sleep(320)
            val cur = appRoots().firstOrNull { it.packageName?.toString() == targetPkg } ?: return@repeat
            val (items, nodes) = collectRows(cur)
            val outcome = ChatSearchMatch.pick(items, chat, expectedGroup, minTop = minRowTop)
            finalPick = outcome
            finalNodes = nodes
            if (outcome == prevOutcome && outcome !is ChatSearchMatch.PickOutcome.NotFound) {
                stableHits++
                if (stableHits >= 2) return@repeat
            } else {
                stableHits = 0
                prevOutcome = outcome
            }
        }

        return when (val res = finalPick) {
            is ChatSearchMatch.PickOutcome.Unique -> clickAndVerify(finalNodes[res.index])
            is ChatSearchMatch.PickOutcome.Ambiguous -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                throw CmdError("chat_ambiguous", "搜索到 ${res.count} 个同名会话「$chat」，存在误投风险，已停止")
            }
            ChatSearchMatch.PickOutcome.NotFound -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                throw CmdError("chat_not_found", "搜索未找到精确匹配的「$chat」（expectedGroup=$expectedGroup），已停止")
            }
        }
    }

    /**
     * 受控打开并锁定指定微信会话的语音发送态（「按住 说话」），返回经二次核验的回执。
     * `isGroup=false` 走私聊红线；`isGroup=true` 走精确群名与人数后缀核验。任一校验失败直接抛 [CmdError]，由 [CommandRunner] 立即退回主屏。
     */
    fun prepareVoiceChat(
        chat: String,
        app: String = PrivateShare.WECHAT,
        allowSearch: Boolean = true,
        isGroup: Boolean = false,
    ): JSONObject {
        val cleanApp = app.trim().ifEmpty { PrivateShare.WECHAT }
        VoiceChatPrepare.validateCommandArgs(chat = chat, app = cleanApp, isGroup = isGroup)
        if (cleanApp !in cfg.apps) {
            throw CmdError("not_allowed_app", "$cleanApp 不在受控应用列表中")
        }

        lastGroupChatInfoVerified = false
        lastGroupChatInfoWindowId = -1
        lastGroupChatInfoPreHeaders = emptySet()
        lastGroupChatInfoDiag = VoiceChatPrepare.summarizeGroupChatInfoDiag(false, false, 0, null, "none")
        resetPrivateChatInfoVerification()
        var lastNodes: List<AccessibilityNodeInfo> = emptyList()
        val receipt = try {
            VoiceChatPrepare.prepare(
                chat = chat,
                app = cleanApp,
                isGroup = isGroup,
                switchTimeoutMs = VoiceChatPrepare.DEFAULT_SWITCH_TIMEOUT_MS,
                openChat = { cleanChat, targetApp ->
                    openChat(
                        cleanChat,
                        targetApp,
                        expectedGroup = isGroup,
                        allowSearch = allowSearch,
                        allowGroupChatInfoVerify = isGroup,
                    )
                },
                chatInfoVerified = { if (isGroup) lastGroupChatInfoVerified else
                    lastPrivateChatInfoVerified && lastPrivateChatInfoChat == normalizeUiText(chat) },
                chatInfoWindowId = { if (isGroup) lastGroupChatInfoWindowId.takeIf { it >= 0 } else lastPrivateChatInfoWindowId.takeIf { it >= 0 } },
                chatInfoPreHeaders = { if (isGroup) lastGroupChatInfoPreHeaders else lastPrivateChatInfoPreHeaders },
                verifyViaChatInfo = { expectedWindowId ->
                    runCatching {
                        if (isGroup) verifyOpenedGroupViaChatInfo(chat) == expectedWindowId
                        else verifyOpenedPrivateViaChatInfo(chat) == expectedWindowId
                    }.getOrDefault(false)
                },
                readWindow = { expectedWindowId ->
                    fun findTargetRoot(): AccessibilityNodeInfo? {
                        val roots = appRoots()
                        return roots.firstOrNull {
                            it.packageName?.toString() == PrivateShare.WECHAT && it.windowId == expectedWindowId
                        } ?: foregroundAppRoot(PrivateShare.WECHAT, chat, isGroup)
                            ?: roots.firstOrNull { it.packageName?.toString() == PrivateShare.WECHAT }
                    }
                    val targetRoot = findTargetRoot() ?: waitFor(1_500) { findTargetRoot() }
                    if (targetRoot == null) {
                        lastNodes = emptyList()
                        null
                    } else {
                        val (snapshot, nodes) = snapshotVoiceWindow(targetRoot)
                        lastNodes = nodes
                        snapshot
                    }
                },
                clickNode = { node ->
                    val target = lastNodes.getOrNull(node.index) ?: return@prepare false
                    click(target)
                },
                waitForHold = { timeoutMs, probe ->
                    waitFor(timeoutMs) { probe() }
                },
                nowMs = { System.currentTimeMillis() },
            )
        } catch (e: CmdError) {
            android.util.Log.i(
                "SpareDroidVoice",
                "prepareVoiceChat failed code=${e.code} ${voiceWindowDiagnostics()}"
            )
            throw e
        }

        return JSONObject().apply {
            put("verified_title", receipt.verifiedTitle)
            put("package", receipt.packageName)
            put("is_group", receipt.isGroup)
            put("hold_x", receipt.holdX)
            put("hold_y", receipt.holdY)
            put("hold_coords", receipt.holdCoords)
            put("window_id", receipt.windowId)
            put("prepared_at", receipt.preparedAtSec)
        }
    }

    fun readScreen(): JSONObject {
        val root = appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用（见设置页的应用列表）")
        return JSONObject().apply {
            put("screen", screenSize())
            put("nodes", TreeDumper.flat(root))
        }
    }

    fun dumpTree(): JSONObject {
        val root = appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用（见设置页的应用列表）")
        return JSONObject().apply {
            put("screen", screenSize())
            put("tree", TreeDumper.tree(root))
        }
    }

    private fun humanPause(minMs: Long, maxMs: Long) {
        val lo = minMs.coerceAtLeast(0L)
        val hi = maxMs.coerceAtLeast(lo)
        val delay = if (hi > lo) ThreadLocalRandom.current().nextLong(lo, hi + 1) else lo
        if (delay > 0L) Thread.sleep(delay)
    }

    fun sendText(
        text: String,
        sendLabel: String = "发送",
        expectedChat: String? = null,
        expectedGroup: Boolean? = null,
        expectedWindowId: Int = -1,
    ) {
        fun verifyTarget(r: AccessibilityNodeInfo) {
            if (expectedWindowId >= 0 && r.windowId != expectedWindowId) {
                throw CmdError("target_changed", "发送前聊天窗口编号已变化，已停止，不发送")
            }
            if (!expectedChat.isNullOrEmpty() && !titleMatches(r, expectedChat, expectedGroup)) {
                if (expectedGroup == false && lastPrivateChatInfoVerified &&
                    lastPrivateChatInfoChat == normalizeUiText(expectedChat)
                ) {
                    val (snap, _) = snapshotVoiceWindow(r)
                    VoiceChatPrepare.verifyPrivateChatWindow(
                        snap,
                        expectedChat,
                        expectedWindowId,
                        chatInfoVerified = true,
                        chatInfoWindowId = lastPrivateChatInfoWindowId,
                        verifiedPreHeaders = lastPrivateChatInfoPreHeaders,
                    )
                } else {
                    throw CmdError("target_changed", "发送前聊天标题或会话类型已变化，已停止，不发送")
                }
            }
        }

        // 打开聊天页后先自然停留片刻，模拟人眼扫一眼消息再点输入框。
        humanPause(900, 1_900)

        val root = appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用（见设置页的应用列表）")
        verifyTarget(root)
        val input = ensureEditableForTextSend(root, ::verifyTarget)
            ?: throw CmdError("no_input", "没找到输入框（语音模式自动切回键盘失败或无输入框）")

        input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        humanPause(350, 750)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw CmdError("set_text_failed", "往输入框填字失败")
        }

        // 填字后"发送"按钮才会出现（空输入框时那个位置是"+"）。
        waitFor(3_000) { appRoot()?.let { findByExactText(it, sendLabel) } }
            ?: throw CmdError("no_send_button", "填字后没出现「$sendLabel」按钮")

        // 按字数增加拟人输入/核对停顿，避免“瞬贴秒发”触发风控；停顿后重新获取按钮节点并二次复核目标。
        val baseReviewMs = (1_400L + text.length.toLong() * 24L).coerceIn(1_600L, 5_200L)
        humanPause((baseReviewMs * 0.8).toLong(), (baseReviewMs * 1.25).toLong())

        val liveRoot = appRoot() ?: throw CmdError("not_target_app", "点击发送前前台已离开受控应用，已停止")
        verifyTarget(liveRoot)
        val sendBtn = findByExactText(liveRoot, sendLabel)
            ?: throw CmdError("no_send_button", "填字后没出现「$sendLabel」按钮")
        if (!click(sendBtn)) throw CmdError("click_failed", "点「$sendLabel」失败")

        // 发出去的判据：输入框被清空。没清空就如实报"不确定"，交给人看，不重试（防重复发送）。
        waitFor(3_000) {
            val r = appRoot() ?: return@waitFor null
            val e = findEditable(r) ?: return@waitFor null
            val now = e.text?.toString().orEmpty()
            if (now != text) true else null
        } ?: throw CmdError("send_unconfirmed", "点了发送但输入框没清空，不确定是否发出 —— 请人工看一眼")

        // 发送完成后在聊天页自然停留几秒，避免发完 50ms 内直接切走。
        humanPause(2_500, 5_500)
    }

    /**
     * 在已核验并锁定 [expectedWindowId] 的微信聊天窗口内，通过底部「+ → 相册 / 文件」发送图片或文档。
     * - 避免外部 ACTION_SEND「选择聊天」同名误投风险；
     * - 点击「+」前与最终点击「发送」前均做受控应用/窗口/标题复核；
     * - 任何一步不明确立即返回并抛错，绝不猜测或重试。
     */
    fun sendChatMedia(
        expectedChat: String,
        expectedGroup: Boolean?,
        expectedWindowId: Int,
        kind: String,
        stagedDisplayName: String,
        sendLabel: String = "发送",
    ) {
        fun verifyPinnedChat(): AccessibilityNodeInfo {
            val r = appRoots().firstOrNull {
                it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
            } ?: throw CmdError("target_changed", "发送附件前聊天窗口或标题已变化，已停止")
            return r
        }

        humanPause(800, 1_500)
        val root = verifyPinnedChat()
        val m = resources.displayMetrics
        val composerMinTop = (m.heightPixels * 0.72).toInt()
        val rect = Rect()

        // Find the bottom-right "+" (更多功能) composer button.
        var plusBtn: AccessibilityNodeInfo? = null
        TreeDumper.walk(root) { n ->
            if (plusBtn != null || !n.isVisibleToUser || n.isEditable) return@walk
            val desc = (n.contentDescription ?: n.text)?.toString()?.trim().orEmpty()
            n.getBoundsInScreen(rect)
            if (rect.top >= composerMinTop && (
                    desc == "更多功能按钮" || desc == "更多功能" ||
                        desc == "More function buttons" || desc == "Attach" ||
                        desc.contains("更多功能")
                )
            ) {
                plusBtn = n
            }
        }
        val plus = plusBtn ?: throw CmdError("no_plus_button", "聊天底栏没找到「+」更多功能按钮")
        if (!click(plus)) throw CmdError("click_failed", "点击聊天底栏「+」失败")
        humanPause(600, 1_000)

        if (kind == "image") {
            val albumBtn = waitFor(3_000) {
                findInAllWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    t == "相册" || t == "Album" || t == "Photos"
                }
            } ?: throw CmdError("no_album_entry", "更多功能面板没找到「相册」入口")
            if (!click(albumBtn)) throw CmdError("click_failed", "点击「相册」失败")
            humanPause(1_000, 1_500)

            // Wait for WeChat gallery grid and pick the newest (top-left) staged thumbnail.
            val pickedNode = waitFor(4_000) {
                val r = appRoot() ?: return@waitFor null
                var best: AccessibilityNodeInfo? = null
                var bestScore = Long.MAX_VALUE
                val br = Rect()
                TreeDumper.walk(r) { n ->
                    if (!n.isVisibleToUser) return@walk
                    val desc = n.contentDescription?.toString()?.trim().orEmpty()
                    n.getBoundsInScreen(br)
                    val isCheckbox = (desc.contains("未选中") || desc.contains("选择") ||
                        n.className?.toString()?.endsWith("CheckBox") == true) &&
                        br.top in (m.heightPixels * 0.10).toInt()..(m.heightPixels * 0.55).toInt()
                    if (isCheckbox) {
                        val score = br.top.toLong() * 10_000L + br.left.toLong()
                        if (score < bestScore) { best = n; bestScore = score }
                    }
                }
                best
            } ?: throw CmdError("no_gallery_item", "相册中未定位到新暂存图片的勾选框，已停止")
            if (!click(pickedNode)) throw CmdError("click_failed", "勾选新暂存图片失败")
            humanPause(600, 1_000)
        } else {
            val allowedPickerPkgs = cfg.apps + setOf(
                "com.google.android.documentsui",
                "com.android.documentsui",
                "com.android.externalstorage",
            )
            fun findInPickerWindows(pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
                val roots = buildList {
                    windows
                        .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                        .sortedByDescending { it.isFocused || it.isActive }
                        .forEach { it.root?.let(::add) }
                    rootInActiveWindow?.let(::add)
                }.filter { it.packageName?.toString() in allowedPickerPkgs }
                for (r in roots) {
                    var hit: AccessibilityNodeInfo? = null
                    TreeDumper.walk(r) { n -> if (hit == null && n.isVisibleToUser && pred(n)) hit = n }
                    if (hit != null) return hit
                }
                return null
            }

            fun findExactStagedNode(): AccessibilityNodeInfo? =
                findInPickerWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    !n.isEditable && (t == stagedDisplayName || t.contains(stagedDisplayName))
                }

            fun findVisibleFileEntry(): AccessibilityNodeInfo? =
                findInAllWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    t == "文件" || t == "File" || t == "Files"
                }

            var fileBtn = findVisibleFileEntry()
            var panelSwipes = 0
            while (fileBtn == null && panelSwipes < 2) {
                panelSwipes++
                // "文件" lives on page 2 of WeChat's "+" panel; swipe left on the bottom panel.
                val y = (m.heightPixels * 0.80).toInt()
                swipe((m.widthPixels * 0.85).toInt(), y, (m.widthPixels * 0.15).toInt(), y, 280)
                humanPause(500, 800)
                fileBtn = findVisibleFileEntry()
            }
            val targetFileBtn = fileBtn ?: throw CmdError("no_file_entry", "更多功能面板翻页后仍没找到「文件」入口")
            if (!click(targetFileBtn)) throw CmdError("click_failed", "点击「文件」失败")
            humanPause(1_000, 1_500)

            // WeChat 8.x FileSelectorUI opens on "聊天中的文件" by default.
            // Never tap bottom-left "展开" (that opens the selected-files drawer).
            // Instead, tap the top-bar source dropdown ("选择文件" / "聊天中的文件") to reveal "手机文件".
            if (findExactStagedNode() == null) {
                val sourceLabels = setOf(
                    "手机文件", "手机存储", "本地文件", "所有文件", "设备文件", "其他文件",
                    "文件管理", "手机", "Phone files", "Device files", "Local files", "Internal storage",
                )
                var sourceBtn = findInPickerWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    t in sourceLabels
                }
                if (sourceBtn == null) {
                    val topSwitcher = findInAllWindows { n ->
                        val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                        val r = Rect().also { n.getBoundsInScreen(it) }
                        r.top < (m.heightPixels * 0.22).toInt() && (
                            t == "聊天中的文件" || t == "微信文件" || t == "选择文件" ||
                                t == "Chat files" || t == "Select file"
                            )
                    }
                    if (topSwitcher != null && click(topSwitcher)) {
                        humanPause(700, 1_100)
                        sourceBtn = waitFor(2_500) {
                            findInPickerWindows { n ->
                                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                                t in sourceLabels
                            }
                        }
                    }
                }
                // WeChat 8.x FileSelectorUI renders 4 horizontal tabs (聊天 / 收藏 / 手机相册 / 手机文件)
                // using an obfuscated custom View without text/contentDescription.
                // Locate the 4 aligned clickable tabs below the top bar and pick the 4th tab (手机文件).
                if (sourceBtn == null) {
                    val rootNow = appRoot()
                    if (rootNow != null) {
                        val tabRow = mutableListOf<Pair<Rect, AccessibilityNodeInfo>>()
                        val r = Rect()
                        TreeDumper.walk(rootNow) { n ->
                            if (!n.isVisibleToUser || !n.isClickable) return@walk
                            n.getBoundsInScreen(r)
                            val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                            val h = r.height()
                            val w = r.width()
                            if (t.isEmpty() &&
                                r.top in (m.heightPixels * 0.08).toInt()..(m.heightPixels * 0.16).toInt() &&
                                h in 70..220 && w in 100..420
                            ) {
                                tabRow.add(Rect(r) to n)
                            }
                        }
                        val sortedTabs = tabRow
                            .sortedBy { it.first.left }
                            .filterIndexed { idx, cur ->
                                idx == 0 || kotlin.math.abs(cur.first.top - tabRow.first().first.top) <= 30
                            }
                        if (sortedTabs.size >= 4) {
                            sourceBtn = sortedTabs[3].second
                        }
                    }
                }
                val chosenSource = sourceBtn
                if (chosenSource != null && click(chosenSource)) {
                    humanPause(1_000, 1_400)
                }
                // On Android 11+, WeChat's 4th tab shows "你需要从手机中选择文件" with a "选取" button
                // that launches Android's system DocumentsUI picker.
                waitFor(2_000) {
                    findInAllWindows { n ->
                        val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                        t == "选取" || t == "去选取" || t == "Select" || t == "Choose"
                    }
                }?.let { pickFromPhoneBtn ->
                    if (click(pickFromPhoneBtn)) {
                        humanPause(1_200, 1_600)
                    }
                }
            }

            // Inside system DocumentsUI or WeChat phone-file browser: check current list first,
            // then step into Download / SpareDroid if visible.
            var fileNode = waitFor(2_500) { findExactStagedNode() }
            if (fileNode == null) {
                for (folderName in listOf("下载", "Download", "Downloads", "SpareDroid")) {
                    if (fileNode != null) break
                    findInPickerWindows { n ->
                        val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                        !n.isEditable && (t == folderName)
                    }?.let { folder ->
                        if (click(folder)) {
                            humanPause(800, 1_200)
                            fileNode = findExactStagedNode()
                        }
                    }
                }
            }
            if (fileNode == null) {
                findInPickerWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    n.isEditable || t == "搜索" || t == "Search" || t.startsWith("搜索")
                }?.let { searchBtn ->
                    if (!searchBtn.isEditable) {
                        click(searchBtn)
                        humanPause(600, 900)
                    }
                    waitFor(2_500) {
                        findInPickerWindows { it.isEditable }
                    }?.let { box ->
                        box.performAction(
                            AccessibilityNodeInfo.ACTION_SET_TEXT,
                            Bundle().apply {
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, stagedDisplayName)
                            }
                        )
                        humanPause(1_000, 1_400)
                    }
                }
                fileNode = waitFor(3_500) { findExactStagedNode() }
            }
            val pickedFile = fileNode
                ?: run {
                    val topNodes = mutableListOf<String>()
                    appRoot()?.let { r ->
                        val nr = Rect()
                        TreeDumper.walk(r) { n ->
                            if (!n.isVisibleToUser || topNodes.size >= 18) return@walk
                            n.getBoundsInScreen(nr)
                            if (nr.top < 450 && (n.isClickable || !n.text.isNullOrEmpty() || !n.contentDescription.isNullOrEmpty())) {
                                val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()
                                val lbl = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                                topNodes.add("$cls[$lbl]@(${nr.left},${nr.top},${nr.right},${nr.bottom})")
                            }
                        }
                    }
                    throw CmdError(
                        "staged_file_not_found",
                        "文件选择器里未找到精确暂存文件「$stagedDisplayName」，fg=${describeForeground().take(160)} | top=${topNodes.joinToString(";").take(140)}"
                    )
                }
            if (!click(pickedFile)) throw CmdError("click_failed", "勾选文件「$stagedDisplayName」失败")
            humanPause(800, 1_200)
        }

        // Wait briefly to return to controlled chat app (e.g. after system DocumentsUI selection).
        val liveRoot = waitFor(4_000) { appRoot() }
            ?: throw CmdError("not_target_app", "点击发送前已离开微信，已停止")
        if (liveRoot.packageName?.toString() !in cfg.apps) {
            throw CmdError("target_changed", "发送前前台应用变化，已停止")
        }
        // Some system file pickers return straight to a confirmation dialog or directly send into chat.
        val alreadyBackInChat = appRoots().any {
            it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup) &&
                findEditable(it) != null
        } && findInAllWindows { n ->
            val t = n.text?.toString()?.trim().orEmpty()
            t == sendLabel || t.startsWith("$sendLabel(") || t.startsWith("$sendLabel（") ||
                t == "Send" || t.startsWith("Send(")
        } == null
        if (!alreadyBackInChat) {
            val sendBtn = waitFor(3_500) {
                findInAllWindows { n ->
                    val t = n.text?.toString()?.trim().orEmpty()
                    t == sendLabel || t.startsWith("$sendLabel(") || t.startsWith("$sendLabel（") ||
                        t == "Send" || t.startsWith("Send(")
                }
            } ?: throw CmdError("no_send_button", "选择附件后未找到「$sendLabel」按钮，已停止")
            if (!click(sendBtn)) throw CmdError("click_failed", "点击附件「$sendLabel」失败")
        }

        // Verify we returned to the exact pinned chat window.
        waitFor(5_000) {
            appRoots().firstOrNull {
                it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
            }
        } ?: throw CmdError("send_unconfirmed", "点击发送附件后未确认回到原聊天窗口，请人工核对，绝不重试")
        humanPause(2_000, 4_000)
    }

    fun goHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /**
     * 回到本 App 的页面待命（前台待命开着时代替回桌面）。
     * 从无障碍服务里拉起页面是系统允许的（普通后台服务不行）。拉不起来就退回到回桌面。
     */
    fun backToStandby() {
        try {
            startActivity(
                android.content.Intent(this, MainActivity::class.java).addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            )
        } catch (e: Exception) {
            Status.error("回到待命页面失败：${e.message}")
            goHome()
        }
    }

    private var screenLock: android.os.PowerManager.WakeLock? = null

    /**
     * 动界面之前把屏幕点亮，并在指令执行期间一直亮着。
     *
     * 真机上踩过：屏幕黑着的时候，无障碍服务**读得到**界面（控件树还在），
     * 但往输入框填字会被系统拒绝（set_text_failed）。就算手机设了"永不熄屏"，
     * 省电策略、误碰电源键也会让它黑掉，所以不能指望屏幕自己亮着。
     *
     * 返回 true 表示这次是我们把屏幕点亮的。指令做完调 [releaseScreen]，之后按系统设置自己熄屏。
     * 碰到锁屏（密码 / 滑动解锁）就停手：无障碍服务解不了锁，硬做只会得到一个看不懂的失败。
     */
    fun wakeScreen(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val wasOff = !pm.isInteractive
        @Suppress("DEPRECATION")
        val lock = screenLock ?: pm.newWakeLock(
            android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "sparedroid:ui"
        ).also { it.setReferenceCounted(false); screenLock = it }
        lock.acquire(2 * 60_000L) // 兜底：万一忘了放，两分钟后系统自己收回
        if (wasOff) {
            waitFor(3_000) { if (pm.isInteractive) true else null }
            Thread.sleep(800) // 亮屏后目标应用的窗口要一点时间恢复成可操作状态
        }
        val km = getSystemService(KEYGUARD_SERVICE) as android.app.KeyguardManager
        if (km.isKeyguardLocked) {
            releaseScreen()
            throw CmdError("screen_locked", "手机停在锁屏界面，无障碍服务解不了锁 —— 请把锁屏方式改成「无」")
        }
        return wasOff
    }

    fun releaseScreen() {
        screenLock?.let { if (it.isHeld) it.release() }
    }

    /**
     * 在当前会话里找到原消息并点"引用"，让接下来 [sendText] 发出的内容挂在它下面。
     *
     * [key] 是原消息文字的规范化形式（见 [norm]），由服务器从当初的会话快照里取出 ——
     * 跟屏幕上读到的是同一个来源，所以用"完全相等"比对，不靠前缀猜。
     * 当前屏幕没有就往上翻，最多翻 [maxPages] 页。同样的文字出现多次时取最下面（最新）那条。
     *
     * 返回 null 表示已点上"引用"；否则返回没做成的原因（界面已恢复，可以直接普通发送）。
     * 长按菜单里只点文字恰好是"引用"的那一项 —— 旁边就是"撤回""删除"，点错不可挽回。
     */
    fun quoteMessage(key: String, maxPages: Int, quoteLabel: String = "引用"): String? {
        var bubble = findBubble(key)
        var pages = 0
        while (bubble == null && pages < maxPages) {
            if (!scrollMessagesUp()) break
            Thread.sleep(700)
            bubble = findBubble(key)
            pages++
        }
        if (bubble == null) return "not_found"

        if (!longClick(bubble)) return "long_click_failed"
        val item = waitFor(2_000) { findInAllWindows { it.text?.toString()?.trim() == quoteLabel } }
        if (item == null) {
            performGlobalAction(GLOBAL_ACTION_BACK) // 关掉长按菜单
            Thread.sleep(400)
            return "no_quote_menu"
        }
        if (!click(item)) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            Thread.sleep(400)
            return "click_quote_failed"
        }
        Thread.sleep(500)
        return null
    }

    /**
     * 把文件分享到企业微信的某个会话 —— 跟人在文件管理器里点"分享 → 企业微信 → 选群 → 发送"一样。
     *
     * 不依赖通知入口（[ChatRegistry]）：文件往往隔很久才要发（比如几天后才出来的合同、发票），，
     * 那时手机多半重启过、入口早没了。企业微信自己的"选择聊天"界面不管多久以后都能用。
     *
     * 选群的规矩：名字**完全一致**（允许带人数后缀"群名(8)"）的恰好一个才点；
     * 一个都没有、或有重名的，一律停手。确认弹窗里再核对一次群名才点"发送"。
     * [caption] 填进确认弹窗的留言框（有的话），跟文件一起发出。
     */
    fun shareFile(file: java.io.File, chat: String, caption: String?,
                  pkg: String, sendLabel: String, checkRoute: () -> Unit): JSONObject {
        if (pkg !in cfg.apps) throw CmdError("not_allowed_app", "$pkg 不在受控应用列表里")
        val detail = JSONObject()
        val uri = FileShareProvider.uriFor(file)
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = FileShareProvider.mimeOf(file.name)
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newRawUri(file.name, uri)
            setPackage(pkg)
            addFlags(
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
            )
        }

        // 企业微信可能注册了好几个"分享"入口（发给同事 / 存微盘 / 发到邮件…）。只指定包名时，
        // 系统会先弹一个让人选的菜单 —— 那个菜单不属于企业微信，机器人就卡住了。
        // 所以把入口全列出来，挑"发给聊天"的那个，直接指名启动。
        val targets = packageManager.queryIntentActivities(intent, 0)
        detail.put("share_targets", org.json.JSONArray(targets.map {
            "${it.loadLabel(packageManager)} | ${it.activityInfo.name}"
        }))
        // Only use the direct contact share entry. Never fall back to a generic WeChat activity.
        val chosen = (if (pkg == "com.tencent.mm") {
            targets.singleOrNull {
                it.activityInfo.packageName == pkg &&
                    it.loadLabel(packageManager).toString().trim() in
                        setOf("发送给朋友", "发送给好友", "Send to Chat", "Send to a friend")
            }
        } else pickChatShareTarget(targets))
            ?: throw CmdError("no_share_target", "$pkg 没有可以「发给聊天」的分享入口（朋友圈、收藏等不会选）：${detail.optJSONArray("share_targets")}")
        detail.put("share_target", chosen.activityInfo.name)
        intent.setClassName(chosen.activityInfo.packageName, chosen.activityInfo.name)

        checkRoute()
        try {
            startActivity(intent)
        } catch (e: Exception) {
            throw CmdError("share_start_failed", "拉起企业微信分享失败：${e.message}")
        }

        // 1. 等"选择聊天"界面出来：能看到这个群名，或者至少有搜索入口
        waitFor(8_000) {
            appRoot()?.let { r ->
                if (chatMatches(r, chat).isNotEmpty() || findSearchEntry(r) != null) true else null
            }
        } ?: throw CmdError(
            "picker_not_shown",
            "没等到企业微信的「选择聊天」界面。用的入口=${chosen.activityInfo.name}；" +
                "全部入口=${detail.optJSONArray("share_targets")}；当前屏幕：${describeForeground()}"
        )

        // 2. 先在最近聊天里找；没有再搜
        checkRoute()
        var hits = appRoot()?.let { chatMatches(it, chat) } ?: emptyList()
        detail.put("found_in", "recent")
        if (hits.isEmpty()) {
            detail.put("found_in", "search")
            hits = searchChat(chat, checkRoute)
        }
        if (hits.isEmpty()) throw CmdError("chat_not_found", "「选择聊天」里找不到名为「$chat」的会话，未发送")
        if (hits.size > 1) throw CmdError("chat_ambiguous", "有 ${hits.size} 个会话都叫「$chat」，分不清，未发送")
        if (pkg == "com.tencent.mm" && (hits[0].packageName?.toString() != pkg ||
                hits[0].text?.toString() != chat)) {
            throw CmdError("chat_ambiguous", "无法确认微信私聊目标，未发送")
        }
        val picked = Rect().also { hits[0].getBoundsInScreen(it) }
        if (pkg == PrivateShare.WECHAT && (cfg.mediaOwner != chat || pkg !in cfg.apps ||
                !PrivateShare.notices.matches(chat, System.currentTimeMillis()))) {
            throw CmdError("invalid_private_route", "附件私聊授权已失效")
        }
        checkRoute()
        if (!click(hits[0])) throw CmdError("click_failed", "点选「$chat」失败")

        // 3. 确认弹窗：核对群名，填留言，点发送
        val sendBtn = waitFor(5_000) { findInAllWindows { it.text?.toString()?.trim() == sendLabel } }
            ?: throw CmdError("no_confirm_dialog", "点选后没出现「发送」确认")
        // 只在弹窗自己那个窗口里核对；背后的会话列表里也有这个群名，搜全部窗口会被它蒙混过关。
        // 万一弹窗跟列表在同一个窗口，就排除掉刚才点的那一条（按屏幕位置）。
        val dialogRoot = sendBtn.window?.root ?: appRoot()
        val dialogShowsChat = dialogRoot != null && chatMatches(dialogRoot, chat).any { n ->
            (pkg != "com.tencent.mm" || (n.text?.toString() == chat &&
                sendBtn.packageName?.toString() == pkg && n.packageName?.toString() == pkg)) &&
                Rect().also { n.getBoundsInScreen(it) } != picked
        }
        if (!dialogShowsChat) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            throw CmdError("confirm_mismatch", "确认弹窗里没看到「$chat」，已取消，未发送")
        }

        if (pkg == PrivateShare.WECHAT) {
            // A matching label does not distinguish namesakes. Never click WeChat Send.
            // Keep the serial worker busy while the operator verifies the destination.
            waitFor(60_000) {
                if (findInAllWindows { it.packageName?.toString() == pkg &&
                        it.text?.toString()?.trim() == sendLabel } == null) true else null
            } ?: throw CmdError("send_unconfirmed", "未确认附件发送")
            return detail
        }

        if (!caption.isNullOrBlank()) {
            // 留言框只在弹窗里找，别填进背后列表的搜索框
            var box: AccessibilityNodeInfo? = null
            TreeDumper.walk(dialogRoot!!) { n -> if (box == null && n.isEditable && n.isVisibleToUser) box = n }
            val ok = box?.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, caption)
                }
            ) == true
            detail.put("caption_attached", ok)
        }
        if (!click(sendBtn)) throw CmdError("click_failed", "点「发送」失败")

        // 4. 弹窗消失 = 已提交给企业微信发送
        waitFor(5_000) {
            if (findInAllWindows { it.text?.toString()?.trim() == sendLabel && it.isClickable } == null) true else null
        } ?: throw CmdError("send_unconfirmed", "点了发送但确认弹窗没关，不确定是否发出 —— 请人工看一眼")
        return detail
    }

    /**
     * 在企业微信的分享入口里挑"发给聊天"的那个。按名称关键词打分，拿不准就选第一个
     * （失败时 detail.share_targets 会把全部入口报给服务器，下一版据此修正）。
     */
    private fun pickChatShareTarget(
        targets: List<android.content.pm.ResolveInfo>,
    ): android.content.pm.ResolveInfo? {
        if (targets.isEmpty()) return null
        fun score(r: android.content.pm.ResolveInfo): Int {
            val label = r.loadLabel(packageManager).toString()
            val name = r.activityInfo.name
            var s = 0
            // 企业微信：「企业微信」「发给同事」；微信：「发送给朋友」
            if (label == "企业微信" || label.contains("同事") || label.contains("聊天") || label.contains("发送给朋友")) s += 10
            if (name.contains("Share", ignoreCase = true) || name.contains("Forward", ignoreCase = true)) s += 3
            // 微信的「朋友圈」「添加到微信收藏」绝不能选：发到朋友圈是公开的
            if (listOf("微盘", "收藏", "邮件", "日程", "文档", "打印", "笔记", "朋友圈").any { label.contains(it) }) s -= 20
            return s
        }
        // 只剩朋友圈 / 收藏这类入口时宁可不发（发到朋友圈是公开的），也不能退而求其次
        return targets.maxByOrNull(::score)?.takeIf { score(it) >= 0 }
    }

    /** 不管前台是哪个 App，说出它是谁、屏幕上有哪些字 —— 卡住时报给服务器排查用。 */
    fun describeForeground(): String {
        val root = rootInActiveWindow ?: return "（读不到前台窗口）"
        val texts = mutableListOf<String>()
        TreeDumper.walk(root) { n ->
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (!t.isNullOrEmpty() && texts.size < 40) texts.add(t)
        }
        return "${root.packageName}：" + texts.joinToString(" | ")
    }

    /** 屏幕上名字跟 [chat] 完全一致的会话条目（排除输入框）。 */
    private fun chatMatches(root: AccessibilityNodeInfo, chat: String): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        TreeDumper.walk(root) { n ->
            if (n.isEditable || !n.isVisibleToUser) return@walk
            val t = n.text?.toString()?.trim() ?: return@walk
            if (t == chat || Regex("^" + Regex.escape(chat) + "[(（]\\d+[)）]$").matches(t)) out.add(n)
        }
        return out
    }

    private fun findSearchEntry(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        fun search(requireVisible: Boolean): AccessibilityNodeInfo? {
            var hit: AccessibilityNodeInfo? = null
            val r = Rect()
            TreeDumper.walk(root) { n ->
                if (hit != null || (requireVisible && !n.isVisibleToUser)) return@walk
                val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@walk
                if (!(n.isEditable || label == "搜索" || label.startsWith("搜索"))) return@walk
                n.getBoundsInScreen(r)
                if (isOnScreenBounds(r)) hit = n
            }
            return hit
        }
        return search(requireVisible = true) ?: search(requireVisible = false)
    }

    private fun searchChat(chat: String, checkRoute: () -> Unit): List<AccessibilityNodeInfo> {
        val root = appRoot() ?: return emptyList()
        val entry = findSearchEntry(root) ?: throw CmdError("no_search", "「选择聊天」里没找到搜索框")
        if (!entry.isEditable) {
            checkRoute()
            click(entry)
            Thread.sleep(600)
        }
        val box = waitFor(3_000) { appRoot()?.let { findEditable(it) } }
            ?: throw CmdError("no_search", "点了搜索但没出现输入框")
        checkRoute()
        box.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, chat) }
        )
        // 搜索结果是异步出来的；等它稳定一下再数
        var last = -1
        var stable = 0
        for (i in 0 until 15) {
            Thread.sleep(300)
            val n = appRoot()?.let { chatMatches(it, chat).size } ?: 0
            if (n == last && n > 0) stable++ else stable = 0
            last = n
            if (stable >= 2) break
        }
        return appRoot()?.let { chatMatches(it, chat) } ?: emptyList()
    }

    private fun findBubble(key: String): AccessibilityNodeInfo? {
        val root = appRoot() ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestTop = Int.MIN_VALUE
        val r = Rect()
        TreeDumper.walk(root) { n ->
            val t = n.text?.toString() ?: return@walk
            if (n.isEditable || !n.isVisibleToUser || norm(t) != key) return@walk
            n.getBoundsInScreen(r)
            if (r.top > bestTop) { best = n; bestTop = r.top }
        }
        return best
    }

    /** 消息列表 = 面积最大的可滚动控件。往上翻一页（看更早的消息）。 */
    private fun scrollMessagesUp(): Boolean {
        val root = appRoot() ?: return false
        var list: AccessibilityNodeInfo? = null
        var area = 0
        val r = Rect()
        TreeDumper.walk(root) { n ->
            if (!n.isScrollable) return@walk
            n.getBoundsInScreen(r)
            val a = r.width() * r.height()
            if (a > area) { list = n; area = a }
        }
        return list?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
    }

    private fun longClick(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 5) {
            if (n.isLongClickable) return n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            n = n.parent
            hops++
        }
        return false
    }

    /** 长按菜单常是单独的弹出窗口，不在 rootInActiveWindow 里，要遍历所有窗口找。 */
    private fun findInAllWindows(pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        for (root in appRoots()) {
            var hit: AccessibilityNodeInfo? = null
            TreeDumper.walk(root) { n -> if (hit == null && n.isVisibleToUser && pred(n)) hit = n }
            if (hit != null) return hit
        }
        return null
    }

    // ---------- 通用动作：对任何受控应用都能用 ----------

    /** 打开一个受控应用，等它到前台。 */
    fun launch(pkg: String) {
        if (pkg !in cfg.apps) throw CmdError("not_allowed_app", "$pkg 不在受控应用列表里")
        val intent = packageManager.getLaunchIntentForPackage(pkg)
            ?: throw CmdError("not_installed", "手机上没装 $pkg，或它没有可启动的界面")
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            throw CmdError("launch_failed", "打开 $pkg 失败：${e.message}")
        }
        waitFor(8_000) { if (appRoots().any { it.packageName?.toString() == pkg }) true else null }
            ?: throw CmdError("launch_timeout", "$pkg 没有到前台。当前屏幕：${describeForeground()}")
    }

    /** 点一个控件：按文字 / 无障碍描述找（默认完全相等，contains=true 时包含即可）。只在受控应用里找。 */
    fun tapText(label: String, contains: Boolean) {
        val node = waitFor(3_000) {
            findInAllWindows { n ->
                val t = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@findInAllWindows false
                if (contains) t.contains(label) else t == label
            }
        } ?: throw CmdError("not_found", "屏幕上没找到「$label」")
        if (!click(node)) throw CmdError("click_failed", "点「$label」失败")
    }

    /** 点屏幕坐标。前台必须是受控应用。 */
    fun tapAt(x: Int, y: Int) {
        appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用")
        val path = android.graphics.Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60)).build()
        if (!dispatchGesture(gesture, null, null)) throw CmdError("click_failed", "点击 ($x,$y) 失败")
        Thread.sleep(150)
    }

    /** 往输入框里填字：屏幕上唯一的输入框，或当前有焦点的那个。 */
    fun inputText(text: String) {
        val root = appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用")
        val box = findEditable(root) ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: throw CmdError("no_input", "没找到输入框（屏幕上没有，或有多个且都没焦点）")
        val ok = box.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        )
        if (!ok) throw CmdError("set_text_failed", "往输入框填字失败")
    }

    /** 滚动最大的可滚动区域。down = 看后面的内容。 */
    fun scroll(down: Boolean) {
        val root = appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用")
        var list: AccessibilityNodeInfo? = null
        var area = 0
        val r = Rect()
        TreeDumper.walk(root) { n ->
            if (!n.isScrollable) return@walk
            n.getBoundsInScreen(r)
            if (r.width() * r.height() > area) { list = n; area = r.width() * r.height() }
        }
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (list?.performAction(action) != true) throw CmdError("scroll_failed", "没有可滚动的区域，或已经到头")
    }

    fun back() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /** 当前前台应用的包名（给结果里带上，方便服务器确认读的是谁）。 */
    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString()

    // ---------- 第一批新增：长按、滑动、等文字、截图、通知按钮、快捷回复 ----------

    fun longPressText(label: String, contains: Boolean) {
        val node = waitFor(3_000) {
            findInAllWindows { n ->
                val t = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@findInAllWindows false
                if (contains) t.contains(label) else t == label
            }
        } ?: throw CmdError("not_found", "屏幕上没找到「$label」")
        if (!longClick(node)) throw CmdError("click_failed", "长按「$label」失败")
    }

    /** 从 (x1,y1) 滑到 (x2,y2)，用 [ms] 毫秒。前台必须是受控应用。 */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) {
        appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用")
        val path = android.graphics.Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, ms.coerceIn(50, 3_000))).build()
        if (!dispatchGesture(gesture, null, null)) throw CmdError("gesture_failed", "滑动失败")
        Thread.sleep(ms.coerceIn(50, 3_000) + 200)
    }

    /** 等某段文字出现在受控应用的屏幕上（页面加载、消息发出后常用）。 */
    fun waitForText(label: String, contains: Boolean, timeoutMs: Long) {
        waitFor(timeoutMs.coerceIn(100, 30_000)) {
            findInAllWindows { n ->
                val t = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@findInAllWindows false
                if (contains) t.contains(label) else t == label
            }
        } ?: throw CmdError("not_found", "等了 ${timeoutMs / 1000} 秒，屏幕上没出现「$label」")
    }

    /**
     * 截图（Android 11+）。只在前台是受控应用时才截 —— 防止把别的应用（银行、私聊）的画面传出去。
     * 返回 JPEG 的 base64，宽度缩到 [maxWidth] 以内，控制传输大小。
     */
    fun screenshot(maxWidth: Int = 1080, quality: Int = 70): JSONObject {
        if (Build.VERSION.SDK_INT < 30) throw CmdError("unsupported", "截图需要 Android 11 及以上")
        appRoot() ?: throw CmdError("not_target_app", "当前前台不是受控应用，不截图")
        return captureOnAndroid11(maxWidth, quality)
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private fun captureOnAndroid11(maxWidth: Int, quality: Int): JSONObject {
        val done = java.util.concurrent.CountDownLatch(1)
        var bitmap: android.graphics.Bitmap? = null
        var failure = 0
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    bitmap = android.graphics.Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                        ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    r.hardwareBuffer.close()
                    done.countDown()
                }
                override fun onFailure(code: Int) { failure = code; done.countDown() }
            })
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        val bmp = bitmap ?: throw CmdError("screenshot_failed", "截图失败（系统返回 $failure；两次截图至少间隔 1 秒）")
        val scaled = if (bmp.width > maxWidth)
            android.graphics.Bitmap.createScaledBitmap(bmp, maxWidth, bmp.height * maxWidth / bmp.width, true) else bmp
        val out = java.io.ByteArrayOutputStream()
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 95), out)
        return JSONObject().apply {
            put("format", "jpeg")
            put("width", scaled.width)
            put("height", scaled.height)
            put("data", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP))
        }
    }

    /**
     * 按需抓取当前已核验聊天窗口内最近可见的图片气泡（最多 3 张）。
     * - 仅在 Android 11+ 上运行；若当前屏幕无图片气泡，零点击直接返回空数组。
     * - 每次点击气泡前与返回后均复核 windowId 与标题/会话类型，防止切窗误采。
     */
    fun captureChatImages(
        expectedChat: String,
        expectedGroup: Boolean?,
        expectedWindowId: Int,
        maxImages: Int = 2,
    ): org.json.JSONArray {
        val out = org.json.JSONArray()
        if (Build.VERSION.SDK_INT < 30) return out
        val root = appRoots().firstOrNull {
            it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
        } ?: return out

        val m = resources.displayMetrics
        var headerBottom = (m.heightPixels * 0.13).toInt()
        var composerTop = (m.heightPixels * 0.88).toInt()
        val rect = Rect()
        findEditable(root)?.let { ed ->
            ed.getBoundsInScreen(rect)
            if (rect.top > headerBottom) composerTop = rect.top
        }
        TreeDumper.walk(root) { n ->
            if (!n.isVisibleToUser) return@walk
            val desc = n.contentDescription?.toString()?.trim()
            if (isChatInfoControlLabel(desc)) {
                n.getBoundsInScreen(rect)
                if (rect.bottom > 0 && rect.bottom < m.heightPixels * 0.25) {
                    headerBottom = maxOf(headerBottom, rect.bottom)
                }
            }
        }

        val candidates = mutableListOf<MediaBubble.Candidate>()
        TreeDumper.walk(root) { n ->
            if (!n.isVisibleToUser || n.isEditable) return@walk
            n.getBoundsInScreen(rect)
            if (MediaBubble.isImageBubble(
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                    className = n.className?.toString(),
                    contentDescription = n.contentDescription?.toString(),
                    clickable = n.isClickable,
                    screenWidth = m.widthPixels,
                    headerBottom = headerBottom,
                    composerTop = composerTop,
                )
            ) {
                candidates.add(
                    MediaBubble.Candidate(
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        kind = MediaBubble.Kind.IMAGE,
                        label = n.contentDescription?.toString()?.trim().orEmpty().ifEmpty { "图片" },
                    )
                )
            }
        }

        val selected = MediaBubble.selectRecent(candidates, maxImages.coerceIn(1, 3))
        if (selected.isEmpty()) return out

        var lastShotAt = 0L
        for ((idx, cand) in selected.withIndex()) {
            val verifiedRoot = appRoots().firstOrNull {
                it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
            } ?: break
            if (verifiedRoot.packageName?.toString() !in cfg.apps) break

            val cx = (cand.left + cand.right) / 2
            val cy = (cand.top + cand.bottom) / 2
            if (runCatching { tapAt(cx, cy) }.isFailure) continue
            humanPause(750, 1_100)

            val now = System.currentTimeMillis()
            val waitMore = 1_150L - (now - lastShotAt)
            if (lastShotAt > 0L && waitMore > 0L) Thread.sleep(waitMore)

            val shot = runCatching { screenshot(maxWidth = 1080, quality = 80) }.getOrNull()
            lastShotAt = System.currentTimeMillis()

            if (shot != null) {
                val b64 = shot.optString("data")
                if (b64.isNotEmpty()) {
                    val rawBytes = runCatching {
                        android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    }.getOrNull()
                    if (rawBytes != null && rawBytes.isNotEmpty()) {
                        val sha = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(rawBytes).joinToString("") { "%02x".format(it) }
                        out.put(
                            JSONObject().apply {
                                put("kind", "image")
                                put("ext", "jpg")
                                put("filename", "chat_img_${idx + 1}.jpg")
                                put("mime", "image/jpeg")
                                put("sha256", sha)
                                put("width", shot.optInt("width"))
                                put("height", shot.optInt("height"))
                                put("data_b64", b64)
                            }
                        )
                    }
                }
            }

            // Return from full-screen image viewer back to the exact pinned chat window.
            back()
            var returned = waitFor(3_000) {
                appRoots().firstOrNull {
                    it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
                }
            }
            if (returned == null) {
                back()
                returned = waitFor(2_000) {
                    appRoots().firstOrNull {
                        it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
                    }
                }
            }
            if (returned == null) break
            humanPause(300, 600)
        }
        return out
    }

    /**
     * 按需抓取当前已核验聊天窗口内最近可见的文档气泡（最多 3 份）。
     * - 优先通过单次一次性令牌（MediaCaptureSession）经「… → 用其他应用打开 → 保存到 SpareDroid」读取原始文件字节；
     * - 若微信预览页无法外部打开，则降级截取最多 2 页预览截图供多模态阅读；
     * - 每次处理前后均复核并退回原 pinned windowId 聊天窗口。
     */
    fun captureChatDocuments(
        expectedChat: String,
        expectedGroup: Boolean?,
        expectedWindowId: Int,
        maxDocuments: Int = 2,
    ): org.json.JSONArray {
        val out = org.json.JSONArray()
        val root = appRoots().firstOrNull {
            it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
        } ?: return out

        val m = resources.displayMetrics
        var headerBottom = (m.heightPixels * 0.13).toInt()
        var composerTop = (m.heightPixels * 0.88).toInt()
        val rect = Rect()
        findEditable(root)?.let { ed ->
            ed.getBoundsInScreen(rect)
            if (rect.top > headerBottom) composerTop = rect.top
        }
        TreeDumper.walk(root) { n ->
            if (!n.isVisibleToUser) return@walk
            val desc = n.contentDescription?.toString()?.trim()
            if (isChatInfoControlLabel(desc)) {
                n.getBoundsInScreen(rect)
                if (rect.bottom > 0 && rect.bottom < m.heightPixels * 0.25) {
                    headerBottom = maxOf(headerBottom, rect.bottom)
                }
            }
        }

        val candidates = mutableListOf<MediaBubble.Candidate>()
        TreeDumper.walk(root) { n ->
            if (!n.isVisibleToUser || n.isEditable) return@walk
            val label = n.text?.toString()?.trim() ?: return@walk
            if (!MediaBubble.isDocumentLabel(label)) return@walk
            n.getBoundsInScreen(rect)
            if (rect.isEmpty || rect.top < headerBottom || rect.bottom > composerTop) return@walk
            candidates.add(
                MediaBubble.Candidate(
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                    kind = MediaBubble.Kind.DOCUMENT,
                    label = label,
                )
            )
        }

        val selected = MediaBubble.selectRecent(candidates, maxDocuments.coerceIn(1, 3))
        if (selected.isEmpty()) return out

        fun findAnyWindowNode(pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            val roots = buildList {
                // Only inspect real application/chooser windows (never status bar / system UI / SpareDroid itself).
                windows
                    .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                    .sortedByDescending { it.isFocused || it.isActive }
                    .forEach { it.root?.let(::add) }
                rootInActiveWindow?.let { add(it) }
            }.filter { r ->
                val pkg = r.packageName?.toString().orEmpty()
                pkg.isNotEmpty() && pkg != packageName && pkg != "com.android.systemui"
            }
            val nr = Rect()
            for (r in roots) {
                var hit: AccessibilityNodeInfo? = null
                TreeDumper.walk(r) { n ->
                    if (hit != null || !n.isVisibleToUser) return@walk
                    n.getBoundsInScreen(nr)
                    if (nr.isEmpty || nr.top < headerBottom) return@walk
                    if (pred(n)) hit = n
                }
                if (hit != null) return hit
            }
            return null
        }

        var lastShotAt = 0L
        for (cand in selected) {
            val verifiedRoot = appRoots().firstOrNull {
                it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
            } ?: break
            if (verifiedRoot.packageName?.toString() !in cfg.apps) break

            val cx = (cand.left + cand.right) / 2
            val cy = (cand.top + cand.bottom) / 2
            if (runCatching { tapAt(cx, cy) }.isFailure) continue

            // Wait for WeChat's document preview (AppAttachNewDownloadUI) slide-in transition to settle.
            waitFor(4_500) {
                val r = appRoot() ?: return@waitFor null
                if (r.windowId != expectedWindowId) return@waitFor true
                findInAllWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    t == "查看原文件" || t == "用其他应用打开" || t == "下载" || t.startsWith("文件大小")
                }?.let { true }
            }
            humanPause(900, 1_300)

            // Trigger download/open inside WeChat preview if the file is not yet cached locally.
            findInAllWindows { n ->
                val t = n.text?.toString()?.trim().orEmpty()
                t == "查看原文件" || t == "下载" || t == "继续下载" ||
                    t == "Download" || t == "View Original File"
            }?.let { dlBtn ->
                if (click(dlBtn)) {
                    humanPause(800, 1_200)
                    waitFor(25_000) {
                        val directOpen = findInAllWindows { n ->
                            val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                            t == "用其他应用打开" || t == "Open with Other Apps" || t == "其他应用打开"
                        }
                        if (directOpen != null) return@waitFor true
                        val stillBusy = findInAllWindows { n ->
                            val t = n.text?.toString()?.trim().orEmpty()
                            t == "查看原文件" || t == "下载" || t.contains("下载中") ||
                                t.contains("正在下载") || t.contains("取消下载")
                        }
                        if (stillBusy == null) true else null
                    }
                    humanPause(800, 1_200)
                }
            }

            var capturedDoc: MediaCaptureSession.CapturedDocument? = null
            val ticket = MediaCaptureSession.begin(
                chat = expectedChat,
                isGroup = expectedGroup == true,
                expectedFilename = cand.label,
                ttlMs = 20_000L,
            )
            try {
                // First look for a direct "用其他应用打开" button on the landing card;
                // otherwise open top-right menu ("更多"/"更多信息"/"…") -> "用其他应用打开".
                var openOther = findInAllWindows { n ->
                    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                    t == "用其他应用打开" || t == "更多打开方式" || t == "Open with Other Apps" || t == "其他应用打开"
                }
                if (openOther == null) {
                    val moreBtn = findInAllWindows { n ->
                        val t = (n.contentDescription ?: n.text)?.toString()?.trim().orEmpty()
                        t == "更多" || t == "更多信息" || t == "More" || t == "…" || t == "菜单"
                    }
                    if (moreBtn != null && click(moreBtn)) {
                        humanPause(600, 900)
                        openOther = waitFor(3_000) {
                            findInAllWindows { n ->
                                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                                t == "用其他应用打开" || t == "更多打开方式" || t == "Open with Other Apps" || t == "其他应用打开"
                            }
                        }
                    }
                }
                if (openOther != null && click(openOther)) {
                    humanPause(700, 1_100)
                    fun findSpareDroidTarget(): AccessibilityNodeInfo? =
                        findAnyWindowNode { n ->
                            val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                            t == "保存到 SpareDroid" || t == "SpareDroid"
                        }

                    fun scrollChooserForward() {
                        // Prefer native ACTION_SCROLL_FORWARD on the focused dialog list; fallback to swipe.
                        val scrollable = findAnyWindowNode { it.isScrollable }
                        if (scrollable == null || !scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                            val sx = m.widthPixels / 2
                            val y1 = (m.heightPixels * 0.80).toInt()
                            val y2 = (m.heightPixels * 0.38).toInt()
                            val path = android.graphics.Path().apply {
                                moveTo(sx.toFloat(), y1.toFloat())
                                lineTo(sx.toFloat(), y2.toFloat())
                            }
                            val gesture = android.accessibilityservice.GestureDescription.Builder()
                                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 320))
                                .build()
                            dispatchGesture(gesture, null, null)
                        }
                    }

                    // On WeChat 8.x, "选择手机中的应用" jumps straight to the native Android app chooser.
                    findAnyWindowNode { n ->
                        val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                        t == "选择手机中的应用" || t.contains("选择手机中的应用")
                    }?.let { sysBtn ->
                        if (click(sysBtn)) humanPause(900, 1_300)
                    }

                    var pickTarget = findSpareDroidTarget()
                    var scrollAttempt = 0
                    while (pickTarget == null && scrollAttempt < 5) {
                        scrollAttempt++
                        scrollChooserForward()
                        humanPause(550, 800)
                        pickTarget = findSpareDroidTarget()
                    }
                    val target = pickTarget
                    if (target != null) {
                        click(target)
                        // Handle Android chooser "仅此一次" if shown.
                        waitFor(1_800) {
                            findAnyWindowNode { n ->
                                val t = n.text?.toString()?.trim().orEmpty()
                                t == "仅此一次" || t == "Just once"
                            }
                        }?.let { click(it) }
                        capturedDoc = ticket.await(8_000L)
                    }
                }
            } finally {
                MediaCaptureSession.cancel(ticket)
            }

            if (capturedDoc != null) {
                val b64 = android.util.Base64.encodeToString(capturedDoc.bytes, android.util.Base64.NO_WRAP)
                out.put(
                    JSONObject().apply {
                        put("kind", "document")
                        put("ext", capturedDoc.ext)
                        put("filename", capturedDoc.filename)
                        put("mime", capturedDoc.mime)
                        put("sha256", capturedDoc.sha256)
                        put("data_b64", b64)
                    }
                )
            } else if (Build.VERSION.SDK_INT >= 30 && appRoot() != null) {
                // Fallback: capture preview screenshot of the document page inside WeChat.
                val waitMore = 1_150L - (System.currentTimeMillis() - lastShotAt)
                if (lastShotAt > 0L && waitMore > 0L) Thread.sleep(waitMore)
                val shot = runCatching { screenshot(maxWidth = 1080, quality = 80) }.getOrNull()
                lastShotAt = System.currentTimeMillis()
                val b64 = shot?.optString("data").orEmpty()
                if (b64.isNotEmpty()) {
                    val rawBytes = runCatching {
                        android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    }.getOrNull()
                    if (rawBytes != null && rawBytes.isNotEmpty()) {
                        val sha = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(rawBytes).joinToString("") { "%02x".format(it) }
                        out.put(
                            JSONObject().apply {
                                put("kind", "image")
                                put("ext", "jpg")
                                put("filename", "${cand.label}_preview.jpg")
                                put("mime", "image/jpeg")
                                put("sha256", sha)
                                put("data_b64", b64)
                            }
                        )
                    }
                }
            }

            // Return cleanly back to the exact pinned chat window.
            var returned: AccessibilityNodeInfo? = null
            repeat(3) {
                if (returned != null) return@repeat
                returned = appRoots().firstOrNull {
                    it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
                }
                if (returned == null) {
                    back()
                    returned = waitFor(2_000) {
                        appRoots().firstOrNull {
                            it.windowId == expectedWindowId && titleMatches(it, expectedChat, expectedGroup)
                        }
                    }
                }
            }
            if (returned == null) break
            humanPause(300, 600)
        }
        return out
    }

    /** 点某个会话最近一条通知上的按钮（按文字，如「标为已读」）。不用开屏。 */
    fun notificationAction(chat: String, label: String) {
        val entry = ChatRegistry.get(chat) ?: throw CmdError("no_route", "最近没有收到「$chat」的通知")
        val action = entry.actions.firstOrNull { it.title?.toString()?.trim() == label }
            ?: throw CmdError("not_found", "「$chat」的通知上没有「$label」按钮（有：${entry.actions.joinToString { it.title.toString() }}）")
        try {
            action.actionIntent.send()
        } catch (e: PendingIntent.CanceledException) {
            throw CmdError("intent_canceled", "那条通知已失效")
        }
    }

    // ---------- 界面识别小工具 ----------

    private fun countNodes(root: AccessibilityNodeInfo): Int {
        var nodes = 0
        TreeDumper.walk(root) { nodes++ }
        return nodes
    }

    /**
     * Collect every controlled-app root across interactive windows and the active
     * window, refresh each root, and keep the most populated tree per windowId.
     * On Android 14–16 rootInActiveWindow can lag behind or expose a stale shell
     * while the real chat hierarchy lives in a secondary window root.
     */
    private fun appRoots(): List<AccessibilityNodeInfo> {
        val candidates = buildList {
            windows.forEach { it.root?.let(::add) }
            rootInActiveWindow?.let { add(it) }
        }
            .filter { it.packageName?.toString() in cfg.apps }
            .onEach { runCatching { it.refresh() } }
        return candidates
            .groupBy { it.windowId }
            .values
            .map { sameWindow -> sameWindow.maxBy { countNodes(it) } }
    }

    private fun appRoot(): AccessibilityNodeInfo? =
        appRoots().maxByOrNull { countNodes(it) }

    private fun screenSize(): String {
        val m = resources.displayMetrics
        return "${m.widthPixels}x${m.heightPixels}"
    }

    /**
     * 标题栏（屏幕顶部 15% 内）有一行字是会话名，允许带成员数后缀 "群名(8)"，
     * 也允许被企业微信截短的长群名，规则见 [titleNameMatches]。
     *
     * 微信 8.0.52+ 在 1:1 单聊页常隐藏顶栏标题 TextView（顶栏只剩「更多信息」按钮），
     * 此时在确认顶栏无其他冲突标题文字的前提下，用左侧来信头像（"<chat>头像"）兜底核验。
     */
    private fun titleMatches(root: AccessibilityNodeInfo, chat: String, expectedGroup: Boolean? = null): Boolean =
        evaluateTitleMatch(root, chat, expectedGroup).matched

    private fun titleMatchesLegacy(
        root: AccessibilityNodeInfo,
        chat: String,
        expectedGroup: Boolean? = null,
    ): Boolean {
        val m = resources.displayMetrics
        val limit = m.heightPixels * 0.15
        val r = Rect()
        val isWechat = root.packageName?.toString() == PrivateShare.WECHAT

        // 安全红线：群人数后缀检测扫描全部屏内顶栏文本，防止双层遮挡掩盖群聊特征。
        val allOnScreenTopBar = mutableListOf<String>()
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r) || r.top >= limit) return@walk
            val txt = normalizeUiText(n.text?.toString())
            if (!txt.isNullOrEmpty()) allOnScreenTopBar.add(txt)
            val descText = normalizeUiText(n.contentDescription?.toString())
            if (!descText.isNullOrEmpty() && descText != txt) allOnScreenTopBar.add(descText)
        }
        if (expectedGroup == false && dmHeaderRejectsGroup(allOnScreenTopBar)) {
            return false
        }

        fun checkTier(requireVisible: Boolean): Boolean {
            val nodes = mutableListOf<TopBarCandidateNode>()
            TreeDumper.walk(root) { n ->
                if ((requireVisible && !n.isVisibleToUser) || n.isEditable) return@walk
                val txt = n.text?.toString()
                val desc = n.contentDescription?.toString()
                if (txt.isNullOrBlank() && desc.isNullOrBlank()) return@walk
                n.getBoundsInScreen(r)
                if (!isOnScreenBounds(r)) return@walk
                nodes.add(TopBarCandidateNode(txt, desc, r.left, r.top, r.right, r.bottom))
            }
            return evaluateTitleMatchTier(
                nodes = nodes,
                chat = chat,
                expectedGroup = expectedGroup,
                isWechat = isWechat,
                screenWidth = m.widthPixels,
                screenHeight = m.heightPixels,
            )
        }

        return checkTier(requireVisible = true) || checkTier(requireVisible = false)
    }

    /** 屏幕上恰好一个屏内可编辑框才算数；优先 `isVisibleToUser=true`，遮挡态回退到屏内合法 bounds 节点。 */
    private fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val visible = mutableListOf<AccessibilityNodeInfo>()
        val onScreen = mutableListOf<AccessibilityNodeInfo>()
        val r = Rect()
        TreeDumper.walk(root) { n ->
            if (!n.isEditable) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            onScreen.add(n)
            if (n.isVisibleToUser) visible.add(n)
        }
        return if (visible.isNotEmpty()) visible.singleOrNull() else onScreen.singleOrNull()
    }

    private fun collectComposerNodes(
        root: AccessibilityNodeInfo,
    ): Pair<List<VoiceChatPrepare.ComposerNode>, List<AccessibilityNodeInfo>> {
        val items = mutableListOf<VoiceChatPrepare.ComposerNode>()
        val rawNodes = mutableListOf<AccessibilityNodeInfo>()
        val r = Rect()
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            val text = n.text?.toString()
            val desc = n.contentDescription?.toString()
            if (text.isNullOrBlank() && desc.isNullOrBlank()) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            val idx = rawNodes.size
            rawNodes.add(n)
            items.add(
                VoiceChatPrepare.ComposerNode(
                    index = idx,
                    packageName = n.packageName?.toString(),
                    text = text,
                    contentDescription = desc,
                    bounds = VoiceChatPrepare.UiBounds(r.left, r.top, r.right, r.bottom),
                    editable = n.isEditable,
                    visible = n.isVisibleToUser,
                    clickable = n.isClickable,
                    parentClickable = n.parent?.isClickable == true,
                    longClickable = n.isLongClickable,
                    parentLongClickable = n.parent?.isLongClickable == true,
                    className = n.className?.toString(),
                )
            )
        }
        return items to rawNodes
    }

    /** 查找底栏「按住 说话」/「按住说话」按钮。 */
    private fun findVoiceHoldButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val m = resources.displayMetrics
        val (items, rawNodes) = collectComposerNodes(root)
        val hit = VoiceChatPrepare.findVoiceHoldNode(items, m.heightPixels, m.widthPixels) ?: return null
        return rawNodes.getOrNull(hit.index)
    }

    /** 查找左下角「切换到按住说话」按钮（严格区分「切换到键盘」）。 */
    private fun findSwitchToVoiceButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val m = resources.displayMetrics
        val (items, rawNodes) = collectComposerNodes(root)
        val hit = VoiceChatPrepare.findSwitchToVoiceNode(items, m.widthPixels, m.heightPixels) ?: return null
        return rawNodes.getOrNull(hit.index)
    }

    /** 查找左下角「切换到键盘」按钮（严格区分「切换到按住说话」）。 */
    private fun findSwitchToKeyboardButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val m = resources.displayMetrics
        val (items, rawNodes) = collectComposerNodes(root)
        val hit = VoiceChatPrepare.findSwitchToKeyboardNode(items, m.widthPixels, m.heightPixels) ?: return null
        return rawNodes.getOrNull(hit.index)
    }

    /**
     * 发送文字前获取输入框：若聊天停留在「按住 说话」语音态，自动点左下角「切换到键盘」
     * 并轮询等待最多 1500ms 重新获取可编辑输入框（期间复核窗口/标题不漂移）。
     */
    private fun ensureEditableForTextSend(
        initialRoot: AccessibilityNodeInfo,
        verifyTarget: (AccessibilityNodeInfo) -> Unit,
    ): AccessibilityNodeInfo? {
        val m = resources.displayMetrics
        var latestRawNodes: List<AccessibilityNodeInfo> = emptyList()
        var firstRead = true
        return VoiceChatPrepare.ensureTextInputMode(
            findEditableNow = {
                val cur = if (firstRead) {
                    firstRead = false
                    initialRoot
                } else {
                    appRoot() ?: return@ensureTextInputMode null
                }
                verifyTarget(cur)
                findEditable(cur)
            },
            readComposerState = {
                val cur = appRoot() ?: initialRoot
                verifyTarget(cur)
                val (items, rawNodes) = collectComposerNodes(cur)
                latestRawNodes = rawNodes
                Triple(items, m.widthPixels, m.heightPixels)
            },
            clickNode = { node ->
                val target = latestRawNodes.getOrNull(node.index) ?: return@ensureTextInputMode false
                click(target)
            },
            waitForEditable = { timeoutMs, probe ->
                waitFor(timeoutMs) { probe() }
            },
            timeoutMs = VoiceChatPrepare.DEFAULT_KEYBOARD_SWITCH_TIMEOUT_MS,
        )
    }

    /** 聊天下行就绪判定：已有可编辑输入框或已处于「按住 说话」语音态。 */
    private fun isChatComposerReady(root: AccessibilityNodeInfo): Boolean =
        findEditable(root) != null || findVoiceHoldButton(root) != null

    /** 仅在顶栏带 `r.top < 0.15 * H` 内定位右上角「更多信息 / 聊天信息 / Chat info」，供 headerBottom 计算。 */
    private fun locateMoreInfoBottom(root: AccessibilityNodeInfo, topBarLimit: Int): Int? {
        val m = resources.displayMetrics
        val r = Rect()
        val topNodes = mutableListOf<TopBarCandidateNode>()
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            val txt = n.text?.toString()
            val desc = n.contentDescription?.toString()
            if (txt.isNullOrBlank() && desc.isNullOrBlank()) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r) || r.top >= topBarLimit || r.bottom <= 0) return@walk
            topNodes.add(TopBarCandidateNode(txt, desc, r.left, r.top, r.right, r.bottom))
        }
        return locateChatInfoControlBottom(topNodes, m.widthPixels, m.heightPixels)
    }

    private fun voiceSnapshotHeaderBottom(root: AccessibilityNodeInfo): Int {
        val screenHeight = resources.displayMetrics.heightPixels
        val topBarLimit = (screenHeight * 0.15).toInt()
        return VoiceChatPrepare.computeHeaderBottom(screenHeight, locateMoreInfoBottom(root, topBarLimit))
    }

    private fun snapshotVoiceWindow(
        root: AccessibilityNodeInfo,
    ): Pair<VoiceChatPrepare.WindowSnapshot, List<AccessibilityNodeInfo>> {
        val m = resources.displayMetrics
        val topBarLimit = (m.heightPixels * 0.15).toInt()
        val halfWidth = m.widthPixels / 2
        val headerBottom = VoiceChatPrepare.computeHeaderBottom(
            m.heightPixels,
            locateMoreInfoBottom(root, topBarLimit),
        )
        val r = Rect()

        val visibleHeaders = mutableListOf<String>()
        val occludedHeaders = mutableListOf<String>()
        val visibleTopBarTexts = mutableListOf<String>()
        val occludedTopBarTexts = mutableListOf<String>()
        val visibleAvatars = mutableListOf<String>()
        val occludedAvatars = mutableListOf<String>()

        // 单次遍历：顶栏文本与消息区左侧头像分开采集。
        // 绝不能在此处用 r.top >= topBarLimit 早退，否则消息区来信头像会被全部丢掉。
        TreeDumper.walk(root) { n ->
            if (n.isEditable) return@walk
            n.getBoundsInScreen(r)
            if (!isOnScreenBounds(r)) return@walk
            val visible = n.isVisibleToUser

            if (r.top < topBarLimit) {
                val topTarget = if (visible) visibleTopBarTexts else occludedTopBarTexts
                val headerTarget = if (visible) visibleHeaders else occludedHeaders
                val txt = normalizeUiText(n.text?.toString())
                val descText = normalizeUiText(n.contentDescription?.toString())
                if (txt.isNotEmpty()) {
                    topTarget.add(txt)
                    if (isInHeaderBand(r.centerY(), r.bottom, headerBottom) && !isBenignHeaderNoise(txt)) {
                        headerTarget.add(txt)
                    }
                }
                if (descText.isNotEmpty() && descText != txt) {
                    topTarget.add(descText)
                    if (isInHeaderBand(r.centerY(), r.bottom, headerBottom) && !isBenignHeaderNoise(descText)) {
                        headerTarget.add(descText)
                    }
                }
            }

            if (r.centerY() >= headerBottom && r.centerX() < halfWidth) {
                extractAvatarOwner(n.contentDescription?.toString())?.let { owner ->
                    if (visible) visibleAvatars.add(owner) else occludedAvatars.add(owner)
                }
            }
        }

        val selected = VoiceChatPrepare.selectSnapshotEvidence(
            visibleHeaders = visibleHeaders,
            occludedHeaders = occludedHeaders,
            visibleTopBarTexts = visibleTopBarTexts,
            occludedTopBarTexts = occludedTopBarTexts,
            visibleAvatars = visibleAvatars,
            occludedAvatars = occludedAvatars,
        )

        val (composerNodes, rawNodes) = collectComposerNodes(root)
        val snapshot = VoiceChatPrepare.WindowSnapshot(
            windowId = root.windowId,
            packageName = root.packageName?.toString(),
            headerTexts = selected.headerTexts,
            topBarTexts = selected.topBarTexts,
            leftAvatarOwners = selected.leftAvatarOwners,
            composerNodes = composerNodes,
            screenWidth = m.widthPixels,
            screenHeight = m.heightPixels,
        )
        return snapshot to rawNodes
    }

    private fun findByExactText(root: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        TreeDumper.walk(root) { n ->
            if (hit == null && n.isVisibleToUser && n.text?.toString()?.trim() == text) hit = n
        }
        return hit
    }

    /**
     * 文字节点本身常常不可点，往上找第一个可点的父节点。
     * 有的列表（如企业微信分享时的"最近聊天"）整行都不标"可点"，是靠触摸事件响应的 ——
     * 那就在文字的屏幕位置模拟一次手指点击。
     */
    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 8) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            hops++
        }
        return tapCenter(node)
    }

    private fun tapCenter(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        node.getBoundsInScreen(r)
        val m = resources.displayMetrics
        if (r.isEmpty || r.centerX() !in 0 until m.widthPixels || r.centerY() !in 0 until m.heightPixels) {
            return false
        }
        val path = android.graphics.Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val done = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: android.accessibilityservice.GestureDescription?) {
                ok = true; done.countDown()
            }
            override fun onCancelled(g: android.accessibilityservice.GestureDescription?) {
                done.countDown()
            }
        }, null)
        if (!dispatched) return false
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return ok
    }

    private fun <T> waitFor(timeoutMs: Long, probe: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                probe()?.let { return it }
            } catch (_: Exception) {
                // 界面切换瞬间节点可能失效，下一轮再取
            }
            Thread.sleep(200)
        }
        return null
    }

    companion object {
        @Volatile var instance: BotAccessibilityService? = null
    }
}
