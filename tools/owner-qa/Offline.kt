package io.github.tonieeie.sparedroid

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

// No command runner, dump implementation, network or reply actions in this APK.
internal object CommandRunner { const val busy = false }
internal object PrivateShare { const val WECHAT = "com.tencent.mm" }
internal class Config(@Suppress("UNUSED_PARAMETER") context: Context) {
    val dumpMode = false
    val apps = setOf(PrivateShare.WECHAT)
}

class BotAccessibilityService : AccessibilityService() {
    internal val ownerFlow = OwnerFlow(this)
    companion object { var instance: BotAccessibilityService? = null; private set }
    override fun onServiceConnected() {
        instance = this
        Handler(Looper.getMainLooper()).postDelayed({
            if (instance === this) {
                ownerFlow.disconnect()
                disableSelf()
            }
        }, 540000)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        runCatching { ownerFlow.event(event) }.onFailure { ownerFlow.disconnect() }
    }
    override fun onInterrupt() = ownerFlow.disconnect()
    override fun onDestroy() {
        if (instance === this) {
            ownerFlow.disconnect()
            instance = null
        }
        super.onDestroy()
    }
}
