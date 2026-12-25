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
    private var reading = false
    private var candidate: OwnerIdentity.Observation? = null
    private val profiles = setOf("ContactInfoUI", "ContactProfileUI", "ContactInfoNewUI")

    fun start(key: Any, done: () -> Unit) {
        check(!active)
        active = true
        if (CommandRunner.busy) { active = false; error("busy") }
        ticket = key
        deadline = SystemClock.elapsedRealtime() + 90000
        handler.postDelayed({ if (ticket === key) { clear(); done() } }, 90000)
    }

    fun clear(owner: Any? = null) {
        if (owner != null && ticket !== owner) return
        ticket = null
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
        if (reading || (candidate != null && profile)) return clear()
        if (!profile || candidate != null) return
        reading = true
        val window = e.windowId
        val reader = OwnerIdentity.Observation.Reader(window)
        fun sample() {
            if (ticket !== key) return
            runCatching {
                check(SystemClock.elapsedRealtime() < deadline && !Config(service).dumpMode)
                val root = checkNotNull(service.rootInActiveWindow)
                check(root.refresh() && root.windowId == window && root.window?.isActive == true &&
                    root.window?.isFocused == true)
                val fields = mutableListOf<OwnerIdentity.Field>()
                var nodes = 0
                fun visit(node: AccessibilityNodeInfo, depth: Int) {
                    check(++nodes <= 400 && depth <= 32 && node.windowId == window &&
                        node.packageName?.toString() == PrivateShare.WECHAT)
                    if (node.isVisibleToUser) {
                        check(!node.isEditable)
                        val box = Rect().also { node.getBoundsInScreen(it) }
                        for (raw in listOf(node.text, node.contentDescription)) {
                            val text = raw?.toString()?.trim().orEmpty()
                            if (text.isNotEmpty()) {
                                check(!box.isEmpty)
                                fields.add(OwnerIdentity.Field(text, box.left, box.right, box.centerY()))
                            }
                        }
                    }
                    for (i in 0 until node.childCount) visit(checkNotNull(node.getChild(i)), depth + 1)
                }
                visit(root, 0)
                candidate = reader.sample(window, OwnerIdentity.extract(fields), SystemClock.elapsedRealtime())
                check(!reader.rejected)
                if (candidate == null) handler.postDelayed({ sample() }, 350)
                else {
                    reading = false
                    handler.postDelayed({ clear(key) }, 30000)
                }
            }.onFailure { clear() }
        }
        handler.postDelayed({ sample() }, 600)
    }
}
