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
