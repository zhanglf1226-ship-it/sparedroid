package io.github.tonieeie.sparedroid.routeprobe

import android.app.Notification
import android.app.Person
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.File
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.Mac

@Suppress("DEPRECATION")
class Probe: NotificationListenerService() {
    private val stats = Counts()
    private val audit = RouteAudit(stats)
    private val handler = Handler(Looper.getMainLooper())
    private var deadline = 0L
    private var start = 0L
    // Per-window pseudonyms only. Retain neither raw IDs nor a persistent key.
    private var mac: Mac? = null
    private fun token(value: String?) = value?.takeIf { it.isNotBlank() }?.let {
        Base64.getEncoder().encodeToString(checkNotNull(mac).doFinal(it.toByteArray()))
    }
    private fun save() = File(filesDir,"counts").writeText(
        "active=${deadline!=0L} events=${stats.count("events")} " +
        stats.summary().split(' ').filterNot { it.startsWith("events=") }.joinToString(" "))
    private fun end() {
        if (deadline==0L) return
        deadline=0
        handler.removeCallbacksAndMessages(null)
        audit.clear()
        stats.clear()
        mac=null
        save()
    }
    private fun stop() { end(); requestUnbind() }
    override fun onListenerConnected() {
        if (!File(filesDir,"started").createNewFile()) { stop(); return }
        mac=Mac.getInstance("HmacSHA256").apply {
            init(KeyGenerator.getInstance("HmacSHA256").generateKey())
        }
        start=System.currentTimeMillis()
        deadline=SystemClock.elapsedRealtime()+1_800_000L
        handler.postDelayed({stop()},1_800_000L)
        save()
    }
    override fun onListenerDisconnected() = end()
    override fun onDestroy() { end(); super.onDestroy() }
    override fun onNotificationRemoved(s: StatusBarNotification) {
        if (deadline == 0L || s.packageName != "com.tencent.mm" || s.postTime <= start) return
        if (SystemClock.elapsedRealtime() >= deadline) { stop(); return }
        token(s.key)?.let { audit.removed(it) }
        save()
    }
    override fun onNotificationPosted(s: StatusBarNotification, ranking: RankingMap) {
        if (deadline==0L) return
        if (SystemClock.elapsedRealtime()>=deadline) { stop(); return }
        if (s.packageName!="com.tencent.mm" || s.postTime<=start) return
        stats.add("posted")
        val n=s.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY!=0) {
            stats.add("summary_excluded")
            if (stats.count("posted") >= 100) stop() else save()
            return
        }
        try {
            val rank=Ranking().takeIf { ranking.getRanking(s.key,it) }
            val info=rank?.conversationShortcutInfo?.takeIf { it.`package`==s.packageName && it.userHandle==s.user }
            if (rank?.isConversation==true) stats.add("rank_conversation")
            if (info?.locusId!=null) stats.add("rank_locus")
            val ex=n.extras
            val self=ex.get(Notification.EXTRA_MESSAGING_PERSON) as? Person
            val sender=(ex.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull()
                as? Bundle)?.get("sender_person") as? Person
            if (!self?.uri.isNullOrBlank()) stats.add("self_uri")
            if (!sender?.uri.isNullOrBlank()) stats.add("sender_uri")
            val free = n.actions.orEmpty().filter { action ->
                action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
            }
            val only = free.singleOrNull()
            val button = only?.actionIntent
            val verified = button != null && button.creatorPackage == s.packageName &&
                button.creatorUid == s.uid && button.creatorUserHandle == s.user
            // Hash buckets only flag possible collisions. No PendingIntent leaves this callback.
            audit.observe(token(s.key) ?: return, token(s.uid.toString()) ?: return,
                ex.get(Notification.EXTRA_IS_GROUP_CONVERSATION), token(self?.key),
                token(sender?.key), token(n.shortcutId), token(info?.id),
                rank?.isConversation == true, free.size, only?.remoteInputs.orEmpty().size,
                verified, only?.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY,
                button?.isImmutable != false, only?.isAuthenticationRequired != false,
                button?.let { token(it.hashCode().toString()) })
            var replies=0
            var images=false
            var files=false
            for (action in n.actions.orEmpty()) {
                if (action.actionIntent?.creatorPackage!=s.packageName) continue
                val inputs=action.remoteInputs.orEmpty()
                if (inputs.any { it.allowFreeFormInput }) {
                    replies++
                    if (action.semanticAction==Notification.Action.SEMANTIC_ACTION_REPLY)
                        stats.add("semantic_reply")
                }
                for (input in inputs.toList()+action.dataOnlyRemoteInputs.orEmpty().toList()) {
                    for (mime in input.allowedDataTypes.orEmpty()) {
                        if (mime in setOf("image/*","image/jpeg","image/png")) images=true
                        if (mime in setOf("application/pdf","application/msword",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                            files=true
                    }
                }
            }
            stats.record(token(s.key) ?: return,ex.get(Notification.EXTRA_IS_GROUP_CONVERSATION),
                n.contentIntent?.creatorPackage==s.packageName,token(self?.key),token(sender?.key),
                token(n.shortcutId),token(info?.id),token(rank?.channel?.conversationId),
                token(n.locusId?.id),replies,images,files)
        } catch (_: Exception) { stats.add("errors") }
        if (stats.count("posted")>=100) stop() else save()
    }
}
