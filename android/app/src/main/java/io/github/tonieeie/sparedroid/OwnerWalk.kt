package io.github.tonieeie.sparedroid

/** A one-shot local observation. Neither completion nor a window number is a send permit. */
internal class OwnerWalk(private val start: Long, private val timeout: Long = 45000L) {
    enum class Page { CHAT, INFO, PROFILE }
    enum class Action { MENU, CONTACT, CHECK, BACK, FINISHED, STOP }
    private val pages = listOf(Page.CHAT, Page.INFO, Page.PROFILE, Page.INFO,
        Page.CHAT, Page.INFO, Page.PROFILE, Page.INFO, Page.CHAT)
    private val actions = listOf(Action.MENU, Action.CONTACT, Action.CHECK, Action.BACK,
        Action.MENU, Action.CONTACT, Action.CHECK, Action.BACK, Action.FINISHED)
    private var step = 0
    private var chat = -1
    private var info = -1
    private var last = start
    private var checking = false
    private var closed = false
    val expected get() = pages.getOrNull(step)
    val stage get() = step + 1

    fun stop(): Action { closed = true; return Action.STOP }

    fun observe(page: Page, window: Int, now: Long): Action {
        if (closed || checking || now < last || now - start > timeout || window < 0 ||
            expected != page) return stop()
        when (page) {
            Page.CHAT -> {
                if (chat >= 0 && window != chat) return stop()
                chat = window
            }
            Page.INFO -> {
                if (window == chat || (step == 3 || step == 7) && window != info) return stop()
                info = window
            }
            Page.PROFILE -> if (window == chat || window == info) return stop()
        }
        last = now
        val action = actions[step++]
        checking = action == Action.CHECK
        if (action == Action.FINISHED) closed = true
        return action
    }

    fun verified(observation: OwnerIdentity.Observation?, now: Long, match: (String) -> Boolean): Action {
        if (closed || !checking || observation == null || observation.start < last ||
            now - start > timeout || now - observation.end !in 0L..1500L ||
            !runCatching { match(observation.id) }.getOrDefault(false)) return stop()
        last = now
        checking = false
        return Action.BACK
    }
}

/** Structural evidence is valid only across consecutive scans of the same surface. */
internal class ChatSurface {
    private var first = -1L
    private var window = -1
    private var anchor = ""
    private var eventClass = ""
    var detail = "等待首帧"
        private set
    fun reset() { first = -1L; window = -1; anchor = ""; eventClass = "" }

    fun event(id: Int, chatClass: String?) {
        if (id >= 0 && id == window && !chatClass.isNullOrBlank() && eventClass == chatClass) return
        reset()
        eventClass = chatClass.orEmpty()
        detail = "窗口事件打断"
    }

    fun observe(id: Int, shape: String?, eventWindow: Int?, now: Long): Boolean {
        if (id < 0 || now < 0 || shape.isNullOrEmpty() || eventWindow != null && eventWindow != id) {
            reset()
            return false
        }
        if (id != window || shape != anchor || now - first !in 0L..1800L) {
            detail = when {
                first < 0 -> "仅收到首帧"
                id != window -> "窗口切换"
                shape != anchor -> "控件位置变化"
                else -> "采样间隔过长"
            }
            if (window >= 0 && id != window) eventClass = ""
            first = now
            window = id
            anchor = shape
            return false
        }
        return now - first >= 300
    }
}

/** No names or account data in diagnostics. A bare avatar is not an identified card. */
internal fun infoBlock(title: Boolean, labelled: Int, bare: Int, targets: Int): String? = when {
    !title -> "I1 缺少聊天信息标题"
    bare != 0 -> "I2 存在无名称头像"
    labelled == 0 -> "I3 未识别头像标签"
    labelled != 1 -> "I4 多个头像标签"
    targets == 0 -> "I5 头像无合规点击区域"
    targets != 1 -> "I6 多个可点击卡片"
    else -> null
}

/** Navigation hints only. Neither toolbar controls nor a card grant a send. */
internal object WalkControls {
    fun composer(editors: Int, modes: Int, emoji: Int, more: Int): Boolean =
        editors in 0..1 && modes in 0..1 && emoji in 0..1 && more in 0..1 &&
            (editors == 1 || modes == 1 && emoji == 1 && more == 1)

    fun singleCard(singleInfo: Boolean, title: Boolean, labelled: Int, bare: Int,
                   cards: Int, photos: Int, captions: Int, actions: Int): Boolean =
        singleInfo && title && labelled == 0 && bare in 0..1 && cards == 1 &&
            photos == 1 && captions == 1 && actions == 0
}

/** Two separate click targets can share one compact contact cell. Never pick by order. */
internal fun splitPhoto(single: Boolean, title: Boolean, sharedCell: Boolean,
                        action: Boolean, dx: Int, gap: Int): Boolean =
    single && title && sharedCell && !action && dx in -50..50 && gap in -8..70

/** Only a transient gap during the first inspection can be rescanned. */
internal class InfoScan {
    private var retried = false
    fun retry(missing: Boolean, sameWindow: Boolean, beforeDeadline: Boolean): Boolean {
        if (retried) return false
        retried = true
        return missing && sameWindow && beforeDeadline
    }

    fun fault(count: Int, depth: Int, sameWindow: Boolean, wechat: Boolean): String? = when {
        !sameWindow -> "T1 控件窗口改变"
        !wechat -> "T2 控件来源不符"
        count > 900 -> "T3 节点超限"
        depth > 42 -> "T4 层级超限"
        else -> null
    }
}

/** Same-window ChattingUI events after structural entry are equivalent to sameSurface. */
internal fun sameStructuralChat(
    expected: OwnerWalk.Page?, actual: OwnerWalk.Page?,
    previousId: Int, currentId: Int, activity: String, pending: Boolean
): Boolean = activity == "structure" && previousId >= 0 && currentId == previousId &&
    actual == OwnerWalk.Page.CHAT && (pending || expected == OwnerWalk.Page.INFO)

/**
 * A closing or background WeChat window (e.g. LauncherUI behind ChattingMainUI)
 * can emit TYPE_WINDOW_STATE_CHANGED after the chat window is already active.
 * Ignore it only while waiting to enter INFO, never during receipt wait or send,
 * and only when the tracked chat window is still the active focused root while
 * the event window is neither active nor focused.
 */
internal fun backgroundWechatEvent(
    expected: OwnerWalk.Page?, actual: OwnerWalk.Page?,
    previousId: Int, eventId: Int, waitingReply: Boolean,
    rootMatchesTracked: Boolean, eventWindowActiveOrFocused: Boolean
): Boolean = !waitingReply && expected == OwnerWalk.Page.INFO && actual != expected &&
    previousId >= 0 && eventId >= 0 && eventId != previousId &&
    rootMatchesTracked && !eventWindowActiveOrFocused

/** Diagnostic only. Never turn an unclassified window event into permission to proceed. */
internal fun transitionFault(
    expected: OwnerWalk.Page?, actual: OwnerWalk.Page?, previousId: Int, currentId: Int,
    pending: Boolean, waitingReply: Boolean, widget: Boolean
): String? = when {
    currentId < 0 -> "W1 事件缺少窗口编号"
    pending && currentId != previousId -> "W2 复核期间窗口编号改变"
    pending && waitingReply -> "W3 等待回执时窗口事件冲突"
    actual == null && widget -> "W4 未识别控件事件"
    actual == null -> "W5 未识别页面事件"
    pending -> "W6 动作前出现另一页面事件"
    actual != expected -> "W7 页面顺序不符"
    else -> null
}
