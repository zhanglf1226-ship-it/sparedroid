package io.github.tonieeie.sparedroid

import android.app.Notification
import android.os.Process
import android.os.SystemClock.elapsedRealtime
import android.service.notification.StatusBarNotification

/** Called before legacy notification parsing, registry writes and queueing. */
internal object OwnerEvents {
    var connected = false
        private set

    fun connect() { connected = true }
    fun disconnect() {
        connected = false
        BotAccessibilityService.instance?.ownerFlow?.cancel()
    }

    fun consume(sbn: StatusBarNotification): Boolean =
        OwnerLane.local.consume(sbn.packageName == PrivateShare.WECHAT, {
            val flow = BotAccessibilityService.instance?.ownerFlow
            val run = flow?.replay
            if (run != null) inspect(sbn, flow, run)
        }, { BotAccessibilityService.instance?.ownerFlow?.replay?.stop("来源校验失败") })

    @Suppress("DEPRECATION")
    private fun inspect(sbn: StatusBarNotification, flow: OwnerFlow, run: OwnerReplay) {
        val now = elapsedRealtime()
        if (!run.valid(now)) return
        val n = sbn.notification
        val intent = n.contentIntent
        run.post(now, intent?.creatorPackage,
            sbn.user == Process.myUserHandle() && intent?.creatorUserHandle == sbn.user &&
                intent?.creatorUid == sbn.uid,
            n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            n.extras?.get(Notification.EXTRA_IS_GROUP_CONVERSATION) as? Boolean,
            System.currentTimeMillis() - sbn.postTime,
            !n.shortcutId.isNullOrBlank() || (android.os.Build.VERSION.SDK_INT >= 29 && n.locusId != null))
        if (run.ready(elapsedRealtime())) {
            val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            val other = n.extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            if (flow.fixed?.matchNotice(n.extras?.getCharSequence(Notification.EXTRA_TEXT)) == false)
                return run.stop("通知未精确匹配测试码")
            flow.open(run, checkNotNull(intent), title, other)
        }
    }

    fun removed(sbn: StatusBarNotification) {
        if (OwnerLane.local.active && sbn.packageName == PrivateShare.WECHAT)
            BotAccessibilityService.instance?.ownerFlow?.removed = true
    }
}
