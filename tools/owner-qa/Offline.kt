package io.github.tonieeie.sparedroid

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.os.Build
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

// No command runner, dump implementation, network or reply actions in this APK.
internal object CommandRunner { const val busy = false }
internal object PrivateShare { const val WECHAT = "com.tencent.mm" }
internal class Config(@Suppress("UNUSED_PARAMETER") context: Context) { val dumpMode = false }

class BotAccessibilityService : AccessibilityService(), OwnerTrial, NoticeTrial {
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private var prepared = false
    private val record by lazy { OwnerRecord(applicationContext) }
    private var candidate: String? = null
    private var infoWindow = -1
    private var generation = 0
    private var status = "未开始"
    override fun prepare() {
        record.clearHint()
        prepared = true
        candidate = null
        infoWindow = -1
        generation++
    }

    override fun bound(match: Boolean): String {
        val saved = match && prepared && candidate?.let(record::storeHint) == true
        prepared = false
        candidate = null
        return if (!saved) "未取得单聊卡片名称，请重新本机核对。" else "标题预筛已就绪。"
    }

    private fun bindingEvent(event: AccessibilityEvent) {
        if (!prepared || event.packageName?.toString() != PrivateShare.WECHAT) return
        val name = event.className?.toString().orEmpty()
        if (name.startsWith("com.tencent.mm.") && name.endsWith(".SingleChatInfoUI")) {
            val current = ++generation
            infoWindow = event.windowId
            candidate = null
            Handler(Looper.getMainLooper()).postDelayed({
                if (prepared && current == generation && OwnerCapture.active && infoWindow >= 0)
                    candidate = runCatching { driver.bindingName(infoWindow) }.getOrNull()
            }, 900)
        } else if (name.startsWith("com.tencent.mm.") &&
            name.substringAfterLast('.') in setOf("ContactInfoUI","ContactProfileUI","ContactInfoNewUI")) {
            generation++
            infoWindow = -1
        } else if (infoWindow >= 0 && event.windowId != infoWindow) {
            generation++
            candidate = null
            infoWindow = -1
        }
    }

    override fun listen(): Boolean {
        if (!record.hintValid() || !NoticeProbe.connected || driver.running || OwnerCapture.active) {
            status = if (!record.hintValid()) "请先本机核对并采集单聊卡片" else "通知服务未就绪"
            return false
        }
        cancel()
        NoticeProbe.removed = false
        NoticeProbe.chatEvent = false
        NoticeProbe.replay = OwnerReplay(now())
        launch = OwnerLaunch()
        status = "等待新通知"
        return true
    }
    internal var launch = OwnerLaunch()
        private set

    internal fun open(run: OwnerReplay, intent: android.app.PendingIntent, title: String?, other: String?) {
        val root = rootInActiveWindow
        val foreground = root != null && root.packageName?.toString() == packageName &&
            root.window?.isActive == true && root.window?.isFocused == true
        val issue = launch.claim(now(), title?.takeIf { record.hintValid(it) }, title, other, foreground, intent.isActivity)
        if (issue != null) return run.stop(issue)
        // Use only this callback's own activity token. No cache, fill-in intent or retry.
        // The offline build uses API 34 stubs. Resolve the public Android 16
        // visible-only constant on device; never substitute a broader mode.
        if (Build.VERSION.SDK_INT < 36) return run.stop("系统不支持仅前台打开")
        val options = runCatching {
            val visible = ActivityOptions::class.java
                .getField("MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE").getInt(null)
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(visible).toBundle()
        }.getOrElse { return run.stop("仅前台启动选项不可用") }
        val live = rootInActiveWindow
        if (live == null || live.windowId != root?.windowId || live.packageName?.toString() != packageName ||
            live.window?.isActive != true || live.window?.isFocused != true || !run.ready(now()))
            return run.stop("启动前窗口或通知变化")
        try {
            intent.send(this, 0, null, null, null, null, options)
        } catch (_: android.app.PendingIntent.CanceledException) {
            return run.stop("微信打开入口失效")
        } catch (_: SecurityException) {
            return run.stop("系统拒绝打开入口")
        }
        status = "已调用本条通知入口"
        driver.arm()
    }

    override fun ready() = NoticeProbe.replay?.ready(now()) == true
    override fun report(): String {
        val run = NoticeProbe.replay
        if (run == null) return status
        run.valid(now())
        return run.reason + "\n微信移除事件：${NoticeProbe.removed} · $status"
    }
    fun finished(message: String) { status = message }
    override fun cancel() {
        NoticeProbe.replay?.stop("已取消")
        NoticeProbe.replay = null
        if (driver.running) driver.finishTrial()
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
        if (OwnerCapture.active) runCatching { bindingEvent(event); OwnerCapture.event(this, event) }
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
