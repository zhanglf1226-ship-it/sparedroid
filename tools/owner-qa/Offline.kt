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

class BotAccessibilityService : AccessibilityService(), OwnerTrial {
    private val driver = WalkDriver(this)
    override fun arm() = driver.arm()
    override fun finishTrial() = driver.finishTrial()
    companion object { var instance: BotAccessibilityService? = null; private set }
    override fun onServiceConnected() {
        instance = this
        Handler(Looper.getMainLooper()).postDelayed({
            if (instance === this) {
                driver.finishTrial()
                OwnerCapture.clear()
                disableSelf()
            }
        }, 540000)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (driver.running) {
            runCatching { driver.event(event) }.onFailure { driver.finishTrial() }
            return
        }
        if (OwnerCapture.active) runCatching { OwnerCapture.event(this, event) }
            .onFailure { OwnerCapture.clear() }
    }
    override fun onInterrupt() { driver.finishTrial(); OwnerCapture.clear() }
    override fun onDestroy() {
        if (instance === this) {
                driver.finishTrial()
            OwnerCapture.clear()
            instance = null
        }
        super.onDestroy()
    }
}
