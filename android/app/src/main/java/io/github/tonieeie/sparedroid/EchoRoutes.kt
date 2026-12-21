package io.github.tonieeie.sparedroid

import android.app.Notification
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import java.util.UUID

/** A WeChat echo is bound to one notification generation. Never resolve it by name alone. */
object EchoRoutes {
    private data class Route(val id: String, val chat: String, val at: Long, val action: Notification.Action)
    private val routes = mutableMapOf<String, Route>()

    @Synchronized fun clear() = routes.clear()
    @Synchronized fun remove(key: String) { routes.remove(key) }

    @Synchronized fun update(sbn: StatusBarNotification, chat: String, enabled: Boolean): String? {
        val now = SystemClock.elapsedRealtime()
        routes.entries.removeAll { it.key == sbn.key || it.value.chat == chat || now - it.value.at > 60000 }
        if (!enabled || sbn.packageName != "com.tencent.mm" || routes.size >= 100) return null
        val n = sbn.notification
        if (!n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return null
        val action = n.actions?.singleOrNull {
            it.actionIntent?.creatorPackage == sbn.packageName &&
                (Build.VERSION.SDK_INT < 31 || !it.actionIntent.isImmutable) &&
                it.remoteInputs?.count { input -> input.allowFreeFormInput } == 1 &&
                ((Build.VERSION.SDK_INT >= 28 && it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY) ||
                    it.title?.toString()?.trim()?.lowercase() in setOf("回复", "reply", "回覆"))
        } ?: return null
        val id = UUID.randomUUID().toString()
        routes[sbn.key] = Route(id, chat, now, action)
        return id
    }

    @Synchronized fun take(id: String, chat: String): Notification.Action? {
        val entry = routes.entries.singleOrNull { it.value.id == id && it.value.chat == chat } ?: return null
        val route = routes.remove(entry.key) ?: return null
        return route.action.takeIf { SystemClock.elapsedRealtime() - route.at <= 60000 }
    }
}
