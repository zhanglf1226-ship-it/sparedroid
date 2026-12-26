package io.github.tonieeie.sparedroid

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Main thread only except for the volatile command interlock. One explicit, time-boxed read. */
internal object OwnerCapture {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile var active = false
        private set
    private var ticket: Any? = null
    private var deadline = 0L
    var reason = "请重新开始"
        private set
    private var profileWindow = -1
    private var profilePage = ""
    private var revision = 0L
    private var sampled = false
    private var reading = false
    private var candidate: OwnerIdentity.Observation? = null
    private val profiles = setOf("ContactInfoUI", "ContactProfileUI", "ContactInfoNewUI")

    fun start(key: Any, done: () -> Unit) {
        check(!active)
        active = true
        if (CommandRunner.busy) { active = false; error("busy") }
        reason = "A1 未收到微信窗口事件"
        ticket = key
        deadline = SystemClock.elapsedRealtime() + 90000
        handler.postDelayed({ if (ticket === key) { clear(); done() } }, 90000)
    }

    fun clear(owner: Any? = null) {
        if (owner != null && ticket !== owner) return
        ticket = null
        profileWindow = -1
        profilePage = ""
        sampled = false
        revision++
        reading = false
        candidate = null
        active = false
    }

    fun current(owner: Any): OwnerIdentity.Observation? {
        val now = SystemClock.elapsedRealtime()
        return candidate?.takeIf { ticket === owner && active && now < deadline && now - it.end in 0L..30000L }
    }

    fun event(service: BotAccessibilityService, e: AccessibilityEvent) {
        val key = ticket ?: return
        if (SystemClock.elapsedRealtime() >= deadline) return clear()
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val page = e.className?.toString().orEmpty()
        val profile = e.packageName?.toString() == PrivateShare.WECHAT &&
            page.startsWith("com.tencent.mm.") && page.substringAfterLast('.') in profiles
        if (reading || candidate != null) {
            val same = OwnerIdentity.sameSurface(profileWindow, profilePage, e.windowId, page,
                e.packageName?.toString() == PrivateShare.WECHAT)
            if (same) return
            if (candidate != null && !profile) return
            if (sampled || candidate != null) {
                reason = if (profile) "B11 资料窗口变更" else "B12 读取中窗口改变"
                return clear()
            }
            // Some activity transitions emit multiple events before a usable
            // window exists. Cancel the unsampled callback, never carry reads over.
            revision++
            reading = false
            reason = "B13 等待新的资料页事件"
            if (!profile) return
        }
        if (!profile && candidate == null && e.packageName?.toString() == PrivateShare.WECHAT)
            reason = "A2 未识别微信联系人资料页"
        if (!profile || candidate != null) return
        reading = true
        reason = "B2 资料页停留时间不足"
        var window = e.windowId
        var retries = 0
        profileWindow = window
        profilePage = page
        val attempt = ++revision
        var reader = OwnerIdentity.Observation.Reader(window)
        fun sample() {
            if (ticket !== key || attempt != revision) return
            sampled = true
            runCatching {
                check(SystemClock.elapsedRealtime() < deadline && !Config(service).dumpMode)
                reason = "B3 无活动窗口"
                val root = checkNotNull(service.rootInActiveWindow)
                reason = "B41 资料页事件缺少窗口编号"
                check(window >= 0)
                reason = "B42 无法刷新活动窗口"
                check(root.refresh())
                reason = "B43 活动窗口与资料页事件不符"
                if (root.windowId != window && retries < 2 &&
                    root.packageName?.toString() == PrivateShare.WECHAT &&
                    root.window?.isActive == true && root.window?.isFocused == true) {
                    retries++
                    window = root.windowId
                    profileWindow = window
                    reader = OwnerIdentity.Observation.Reader(window)
                    candidate = null
                    reason = "B43 同窗口刷新重试${retries}"
                } else check(root.windowId == window)
                reason = "B5 窗口未聚焦"
                check(root.window?.isActive == true &&
                    root.window?.isFocused == true)
                val fields = mutableListOf<OwnerIdentity.Field>()
                var nodes = 0
                fun visit(node: AccessibilityNodeInfo, depth: Int) {
                    reason = "C1 控件来源或层级异常"
                    check(++nodes <= 900 && depth <= 42 && node.windowId == window &&
                        node.packageName?.toString() == PrivateShare.WECHAT)
                    val box = Rect().also { node.getBoundsInScreen(it) }
                    if (node.isVisibleToUser && !box.isEmpty) {
                        reason = "C2 有可编辑控件"
                        check(!node.isEditable)

                        for (raw in listOf(node.text, node.contentDescription)) {
                            val text = raw?.toString()?.trim().orEmpty()
                            if (text.isNotEmpty()) {
                                fields.add(OwnerIdentity.Field(text, box.left, box.right, box.centerY()))
                            }
                        }
                    }
                    for (i in 0 until node.childCount) {
                        reason = "C3 控件树不完整"
                        visit(checkNotNull(node.getChild(i)), depth + 1)
                    }
                }
                visit(root, 0)
                reason = OwnerIdentity.issue(fields)
                val id = checkNotNull(OwnerIdentity.extract(fields))
                reason = "D4 三次读取不一致或间隔异常"
                candidate = reader.sample(window, id, SystemClock.elapsedRealtime())
                check(!reader.rejected)
                if (candidate == null) handler.postDelayed({ sample() }, 350)
                else {
                    reason = "E1 核对已过期或中断"
                    reading = false
                    handler.postDelayed({ clear(key) }, 30000)
                }
            }.onFailure {
                if (reason.startsWith("B43 同窗口刷新重试") && ticket === key) {
                    reading = true
                    handler.postDelayed({ sample() }, 250)
                } else clear(key)
            }
        }
        handler.postDelayed({ sample() }, 950)
    }
}
