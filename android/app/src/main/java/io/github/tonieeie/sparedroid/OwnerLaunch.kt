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

    fun arrived(now: Long, window: Int): Boolean {
        if (start < 0 || now - start !in 0L..6000L || window < 0) return false
        if (destination < 0) destination = window
        return destination == window
    }
}

internal fun freshHint(created: Long, now: Long, boot: Int, currentBoot: Int) =
    boot >= 0 && boot == currentBoot && created >= 0 && now >= created && now - created < 600000L
