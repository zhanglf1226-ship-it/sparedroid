package io.github.tonieeie.sparedroid

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

// No command runner, dump implementation, network or notification actions in this APK.
internal object CommandRunner { const val busy = false }
internal object PrivateShare { const val WECHAT = "com.tencent.mm" }
internal class Config(@Suppress("UNUSED_PARAMETER") context: Context) { val dumpMode = false }

class BotAccessibilityService : AccessibilityService(), OwnerTrial, NoticeTrial {
    private fun now() = android.os.SystemClock.elapsedRealtime()
    override fun listen(): Boolean {
        if (!NoticeProbe.connected || driver.running || OwnerCapture.active) return false
        cancel()
        NoticeProbe.removed = false
        NoticeProbe.chatEvent = false
        NoticeProbe.replay = OwnerReplay(now())
        return true
    }
    override fun ready() = NoticeProbe.replay?.ready(now()) == true
    override fun report(): String {
        val run = NoticeProbe.replay ?: return "监听已结束"
        run.valid(now())
        return run.reason + "\n微信移除事件：${NoticeProbe.removed} · 聊天窗口事件：${NoticeProbe.chatEvent}"
    }
    override fun cancel() {
        NoticeProbe.replay?.stop("已取消")
        NoticeProbe.replay = null
    }
    private val driver = WalkDriver(this)
    override fun arm() = driver.arm()
    override fun finishTrial() = driver.finishTrial()
    companion object { var instance: BotAccessibilityService? = null; private set }
    override fun onServiceConnected() {
        instance = this
        Handler(Looper.getMainLooper()).postDelayed({
            if (instance === this) {
                cancel()
                driver.finishTrial()
                OwnerCapture.clear()
                disableSelf()
            }
        }, 540000)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (ready() && event.packageName?.toString() == PrivateShare.WECHAT &&
            event.className?.toString()?.startsWith("com.tencent.mm.ui.chatting.Chatting") == true)
            NoticeProbe.chatEvent = true
        if (driver.running) {
            runCatching { driver.event(event) }.onFailure { driver.finishTrial() }
            return
        }
        if (OwnerCapture.active) runCatching { OwnerCapture.event(this, event) }
            .onFailure { OwnerCapture.clear() }
    }
    override fun onInterrupt() { cancel(); driver.finishTrial(); OwnerCapture.clear() }
    override fun onDestroy() {
        if (instance === this) {
                cancel()
                driver.finishTrial()
            OwnerCapture.clear()
            instance = null
        }
        super.onDestroy()
    }
}
