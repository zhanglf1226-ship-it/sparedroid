package io.github.tonieeie.sparedroid

import android.app.ActivityOptions
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

/** Shared foreground-only observation. Never launches by name or sends a reply. */
internal class OwnerFlow(private val svc: BotAccessibilityService) {
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private var prepared = false
    private val record by lazy { OwnerRecord(svc.applicationContext) }
    private var candidate: String? = null
    private var infoWindow = -1
    private var generation = 0
    private var status = "未开始"
    fun prepare() {
        check(!OwnerLane.local.active)
        check(lease == null && !running && !OwnerCapture.active)
        record.clearHint()
        prepared = true
        candidate = null
        infoWindow = -1
        generation++
        val attempt = Any()
        preparation = attempt
        main.postDelayed({ if (preparation === attempt) clearPreparation() }, 90000)
    }

    private var preparation: Any? = null
    fun clearPreparation() {
        preparation = null
        prepared = false
        candidate = null
        infoWindow = -1
        generation++
    }

    fun bound(match: Boolean): String {
        val saved = match && prepared && candidate?.let(record::storeHint) == true
        clearPreparation()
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

    val fixed get() = svc.application as? FixedTrial
    private val main = Handler(Looper.getMainLooper())
    private var lease: Any? = null
    var replay: OwnerReplay? = null
        private set
    var removed = false
    val running get() = driver.running

    fun listen(): Boolean {
        val cfg = Config(svc)
        status = when {
            Build.VERSION.SDK_INT < 36 -> "需要 Android 16 或更高版本"
            BotAccessibilityService.instance !== svc || !OwnerEvents.connected -> "本机服务未就绪"
            cfg.dumpMode || PrivateShare.WECHAT !in cfg.apps -> "请关闭侦察模式并检查微信应用配置"
            !record.hintValid() -> "请先本机核对并采集单聊卡片"
            else -> ""
        }
        if (status.isNotEmpty()) return false
        val key = Any()
        if (!OwnerLane.local.acquire(key) { CommandRunner.busy || OwnerCapture.active || running }) {
            status = "有其他操作正在执行"
            return false
        }
        lease = key
        removed = false
        replay = OwnerReplay(now())
        launch = OwnerLaunch()
        status = try {
            fixed?.let { "仅向主人回复一次。测试码 " + it.armOnce() } ?: "等待新通知"
        } catch (_: Exception) {
            cancel()
            status = "本次机会已使用，禁止重试"
            return false
        }
        main.postDelayed({
            if (lease === key) {
                val incomplete = replay != null
                cancel()
                if (incomplete) status = "核对超时，已结束"
            }
        }, OwnerLane.MAX_MS)
        return true
    }

    internal var launch = OwnerLaunch()
        private set

    internal fun open(run: OwnerReplay, intent: android.app.PendingIntent, title: String?, other: String?) {
        if (run !== replay || !permitted()) return run.stop("本机核对条件已改变")
        val root = svc.rootInActiveWindow
        val foreground = root != null && root.packageName?.toString() == svc.packageName &&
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
        val live = svc.rootInActiveWindow
        if (live == null || live.windowId != root?.windowId || live.packageName?.toString() != svc.packageName ||
            live.window?.isActive != true || live.window?.isFocused != true || !run.ready(now()))
            return run.stop("启动前窗口或通知变化")
        try {
            intent.send(svc, 0, null, null, null, null, options)
        } catch (_: android.app.PendingIntent.CanceledException) {
            return run.stop("微信打开入口失效")
        } catch (_: SecurityException) {
            return run.stop("系统拒绝打开入口")
        }
        status = "已调用本条通知入口"
        driver.arm()
    }

    fun permitted(): Boolean {
        val cfg = Config(svc)
        return OwnerLane.local.owns(lease) && svc === BotAccessibilityService.instance && OwnerEvents.connected &&
            !cfg.dumpMode && PrivateShare.WECHAT in cfg.apps && record.hintValid()
    }
    fun report(): String {
        val run = replay
        if (run == null) return status
        run.valid(now())
        return run.reason + "\n微信移除事件：${removed} · $status"
    }
    fun finished(message: String) {
        fixed?.discard()
        status = message
        replay = null
    }
    fun cancel() {
        if (lease != null) fixed?.discard()
        replay?.stop("已取消")
        replay = null
        if (driver.running) driver.finishTrial()
        lease?.let { OwnerLane.local.release(it) }
        lease = null
        clearPreparation()
    }
    private val driver = WalkDriver(svc, this)

    fun event(event: AccessibilityEvent) {
        if (running) {
            if (event.packageName?.toString() == PrivateShare.WECHAT) driver.event(event)
        } else if (OwnerCapture.active) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) bindingEvent(event)
            OwnerCapture.event(svc, event)
        }
    }

    fun disconnect() {
        cancel()
        OwnerCapture.clear()
    }
}
