package io.github.tonieeie.sparedroid

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NoticeProbe : NotificationListenerService() {
    override fun onListenerConnected() = OwnerEvents.connect()
    override fun onListenerDisconnected() = OwnerEvents.disconnect()
    override fun onNotificationPosted(sbn: StatusBarNotification) { OwnerEvents.consume(sbn) }
    override fun onNotificationRemoved(sbn: StatusBarNotification) = OwnerEvents.removed(sbn)
}
