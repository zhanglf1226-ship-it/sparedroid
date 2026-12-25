package io.github.tonieeie.sparedroid

import android.app.Notification
import android.os.Process
import android.os.SystemClock.elapsedRealtime
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** All callbacks are on the main thread. Only foreground, single-use contentIntent navigation. */
class NoticeProbe : NotificationListenerService() {
    companion object {
        internal var connected = false
        internal var replay: OwnerReplay? = null
        internal var removed = false
        internal var chatEvent = false
    }
    override fun onListenerConnected() { connected = true }
    override fun onListenerDisconnected() {
        connected = false
        replay?.stop("通知服务断开")
    }

    @Suppress("DEPRECATION")
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != PrivateShare.WECHAT) return
        val run = replay ?: return
        val now = elapsedRealtime()
        if (!run.valid(now)) return
        runCatching {
            val n = sbn.notification
            val intent = n.contentIntent
            run.post(now, intent?.creatorPackage,
                sbn.user == Process.myUserHandle() && intent?.creatorUserHandle == sbn.user &&
                    intent?.creatorUid == sbn.uid,
                n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                n.extras?.get(Notification.EXTRA_IS_GROUP_CONVERSATION) as? Boolean,
                System.currentTimeMillis() - sbn.postTime,
                !n.shortcutId.isNullOrBlank() || n.locusId != null)
            if (run.ready(elapsedRealtime())) {
                val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
                val other = n.extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
                checkNotNull(BotAccessibilityService.instance).open(run, checkNotNull(intent), title, other)
            }
        }.onFailure { run.stop("来源校验失败") }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == PrivateShare.WECHAT && replay?.valid(elapsedRealtime()) == true)
            removed = true
    }
}
