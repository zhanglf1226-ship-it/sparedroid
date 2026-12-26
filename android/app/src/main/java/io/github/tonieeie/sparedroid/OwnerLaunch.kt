package io.github.tonieeie.sparedroid

/** Volatile prefilter, never a sender identity or a grant. */
internal class OwnerLaunch {
    private var opened = false
    private var start = -1L
    private var destination = -1
    fun claim(now: Long, local: String?, title: String?, other: String?,
              foreground: Boolean, activity: Boolean): String? {
        if (opened) return "重复通知"
        opened = true
        if (!foreground) return "前台已变化"
        if (!activity) return "通知入口不是活动页"
        if (local.isNullOrBlank() || local != title || other != null && other != local)
            return "通知标题预筛不符"
        start = now
        return null
    }

    // One monotonic budget starting before the PendingIntent call. A changed
    // destination must remain distinguishable even when a scan also ran late.
    fun elapsed(now: Long) = if (start >= 0 && now >= start) now - start else -1L

    fun failure(now: Long, window: Int? = null): String? {
        if (start < 0 || now < start) return "L1 入口计时无效"
        if (window != null && window < 0) return "L2 缺少窗口编号"
        if (window != null && destination >= 0 && destination != window) return "L3 聊天窗口改变"
        if (now - start > 6000L) return "L4 入口已耗时${now - start}毫秒"
        if (window != null && destination < 0) destination = window
        return null
    }

}

internal fun freshHint(created: Long, now: Long, boot: Int, currentBoot: Int) =
    boot >= 0 && boot == currentBoot && created >= 0 && now >= created && now - created < 600000L

/** No title, node text, package names or window IDs in diagnostic output. */
internal class LaunchFrames {
    private var wxEvents = 0
    private var firstEvent = -1L
    private var qa = 0
    private var original = 0

    fun windowEvent(elapsed: Long) {
        if (elapsed < 0) return
        if (wxEvents++ == 0) firstEvent = elapsed
    }

    fun nonWechatRoot(isTrial: Boolean, isOriginal: Boolean) {
        if (isTrial) qa++ else if (isOriginal) original++
    }

    fun transitions() = "微信事件$wxEvents 首次事件${firstEvent.takeIf { it >= 0 } ?: "-"}毫秒 验收页$qa 原机器人$original"

    private var samples = 0
    private var missing = 0
    private var other = 0
    private var fallback = 0
    private var focused = 0
    private var chat = 0

    fun primary(wechat: Boolean?) {
        samples++
        if (wechat == null) missing++
        if (wechat == false) other++
    }

    fun allowFallback(activeCount: Int, focusedApp: Boolean, sameWindow: Boolean,
                      wechat: Boolean): Boolean {
        if (activeCount != 1 || !focusedApp || !sameWindow || !wechat) return false
        fallback++
        return true
    }

    fun focused() { focused++ }
    fun chat() { chat++ }
    fun summary() = "采样$samples 空根$missing 非微信$other 备用$fallback 聚焦$focused 聊天结构$chat"
}

/** Coalesce event and timer wakeups. No page or identity decisions here. */
internal class LaunchSchedule {
    private var due = Long.MAX_VALUE
    private var last = -1L
    private var boostedUntil = -1L
    private var firstFocus = -1L
    private var firstChat = -1L

    fun schedule(now: Long, event: Boolean): Long? {
        if (event) boostedUntil = now + 900
        val earliest = if (last < 0) now else last + 100
        val delay = when {
            event -> 0L
            now <= boostedUntil -> 100L
            else -> 200L
        }
        val next = maxOf(earliest, now + delay)
        if (next >= due) return null
        due = next
        return next - now
    }

    fun started(now: Long) {
        due = Long.MAX_VALUE
        last = now
    }

    fun focused(now: Long, elapsed: Long) {
        if (firstFocus < 0) firstFocus = elapsed
        boostedUntil = now + 900
    }

    fun chat(now: Long) {
        if (firstChat < 0) firstChat = now
    }

    fun timing(): String = "首次聚焦${firstFocus.takeIf { it >= 0 } ?: "-"} 首次结构${firstChat.takeIf { it >= 0 } ?: "-"} 毫秒"
}
