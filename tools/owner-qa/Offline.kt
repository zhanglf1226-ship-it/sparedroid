package io.github.tonieeie.sparedroid

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

// No command runner, dump implementation, network or notification listener in this APK.
internal object CommandRunner { const val busy = false }
internal object PrivateShare { const val WECHAT = "com.tencent.mm" }
internal class Config(@Suppress("UNUSED_PARAMETER") context: Context) { val dumpMode = false }

class BotAccessibilityService : AccessibilityService() {
    companion object { var instance: BotAccessibilityService? = null; private set }
    override fun onServiceConnected() {
        instance = this
        Handler(Looper.getMainLooper()).postDelayed({
            if (instance === this) {
                OwnerCapture.clear()
                disableSelf()
            }
        }, 540000)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (OwnerCapture.active) runCatching { OwnerCapture.event(this, event) }
            .onFailure { OwnerCapture.clear() }
    }
    override fun onInterrupt() = OwnerCapture.clear()
    override fun onDestroy() {
        if (instance === this) {
            OwnerCapture.clear()
            instance = null
        }
        super.onDestroy()
    }
}
