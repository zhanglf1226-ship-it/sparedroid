package io.github.tonieeie.sparedroid

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.widget.Toast
import io.github.tonieeie.sparedroid.OwnerWalk.Action
import io.github.tonieeie.sparedroid.OwnerWalk.Page

/** Local, explicitly armed QA only. No input, send, gesture or notification APIs. */
internal class WalkDriver(private val svc: BotAccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var walk: OwnerWalk? = null
    private var result = "未启动"
    private var pending = false
    private var activeStep = 1
    private var window = -1
    private var activity = ""
    private var code = ""
    private val surface = ChatSurface()
    private var hint: Int? = null
    private var deadline = 0L
    private var diagnostic = ""
    private var shape = ""
    private var sawWechat = false
    val running get() = walk != null

    fun arm() {
        if (running || OwnerCapture.active) return
        val flow = OwnerWalk(elapsedRealtime())
        walk = flow
        deadline = elapsedRealtime() + 45000
        hint = null
        surface.reset()
        diagnostic = "未发现活动微信窗口"
        handler.postDelayed({ poll(flow) }, 400)
        pending = false
        window = -1
        activity = ""
        result = "等待打开私聊"
        sawWechat = false
        handler.postDelayed({
            end(when {
                flow.expected == Page.CHAT -> diagnostic + if (sawWechat) "（有事件）" else "（无事件）"
                else -> "N3 等待下一页面超时"
            })
        }, 45000)
    }

    fun finishTrial(): String {
        if (running) end("已停止")
        return result
    }

    private fun end(message: String) {
        val flow = walk ?: return
        result = "第${if (pending) activeStep else flow.stage.coerceAtMost(9)}步 · $message"
        handler.removeCallbacksAndMessages(null)
        OwnerCapture.clear(flow)
        flow.stop()
        walk = null
        Toast.makeText(svc, result, Toast.LENGTH_LONG).show()
    }

    fun event(e: AccessibilityEvent) {
        val flow = walk ?: return
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val name = e.className?.toString().orEmpty()
        if (e.packageName?.toString() != PrivateShare.WECHAT) return end("应用改变")
        sawWechat = true
        if (OwnerIdentity.sameSurface(window, activity, e.windowId, name, true)) return
        val page = if (!name.startsWith("com.tencent.mm.")) null else when (name.substringAfterLast('.')) {
            "ChattingUI", "ChattingUIFragment", "ChattingUI\$a" -> Page.CHAT
            "SingleChatInfoUI", "ChatInfoUI" -> Page.INFO
            "ContactInfoUI", "ContactProfileUI", "ContactInfoNewUI" -> Page.PROFILE
            else -> null
        }
        if (!pending && flow.expected == Page.CHAT) {
            if (page == Page.INFO || page == Page.PROFILE) return end("非聊天页")
            if (page == Page.CHAT && e.windowId >= 0) hint = e.windowId
            surface.reset()
            return
        }
        if (pending && page == Page.CHAT && window == e.windowId && activity == "structure") return
        if (pending || page == null || page != flow.expected || e.windowId < 0) return end("页面变化")
        activity = name
        window = e.windowId
        advance(flow, page, e)
    }

    private fun poll(flow: OwnerWalk) {
        if (walk !== flow) return
        if (elapsedRealtime() >= deadline) return end(diagnostic)
        if (!pending && flow.expected == Page.CHAT) {
            code = "未发现活动微信窗口"
            runCatching {
                val active = checkNotNull(svc.rootInActiveWindow)
                check(active.packageName?.toString() == PrivateShare.WECHAT)
                code = "微信窗口未聚焦"
                val id = active.windowId
                check(id >= 0 && active.refresh() && active.windowId == id &&
                    active.window?.isActive == true && active.window?.isFocused == true)
                window = id
                locate(active, Page.CHAT)
                diagnostic = if (hint != null && hint != id) "事件窗口冲突" else "结构尚未稳定"
                if (surface.observe(id, shape, hint, elapsedRealtime())) {
                    activity = "structure"
                    hint = null
                    surface.reset()
                    advance(flow, Page.CHAT, null)
                }
            }.onFailure {
                diagnostic = code
                surface.reset()
            }
        }
        if (walk === flow) handler.postDelayed({ poll(flow) }, 400)
    }

    private fun advance(flow: OwnerWalk, page: Page, e: AccessibilityEvent?) {
        activeStep = flow.stage
        pending = true
        val expectedShape = shape
        val action = flow.observe(page, window, elapsedRealtime())
        if (action == Action.STOP) return end("窗口不连续")
        if (action == Action.CHECK) {
            OwnerCapture.start(flow) {}
            OwnerCapture.event(svc, checkNotNull(e))
        }
        handler.postDelayed({
            if (walk === flow) runCatching {
                code = "窗口失焦"
                val root = root()
                var next = action
                if (action == Action.CHECK) {
                    val seen = OwnerCapture.current(flow)
                    if (seen == null) return@runCatching end(OwnerCapture.reason)
                    next = flow.verified(seen, elapsedRealtime(), OwnerRecord(svc)::matches)
                    OwnerCapture.clear(flow)
                    if (next != Action.BACK) return@runCatching end("主人不匹配")
                }
                val target = if (page == Page.PROFILE) null else locate(root, page)
                code = "操作前窗口变化"
                check(elapsedRealtime() < deadline)
                if (page == Page.CHAT) check(shape == expectedShape)
                root()
                when (next) {
                    Action.MENU, Action.CONTACT -> {
                        check(target != null && target.refresh() && target.windowId == window &&
                            target.packageName?.toString() == PrivateShare.WECHAT &&
                            target.isVisibleToUser && target.isEnabled && target.isClickable)
                        code = "无法打开"
                        check(target.performAction(Node.ACTION_CLICK))
                    }
                    Action.BACK -> check(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                    Action.FINISHED -> end("两轮一致，已返回。未发送")
                    else -> end("已拒绝")
                }
                pending = false
            }.onFailure { end(code) }
        }, if (page == Page.PROFILE) 2300 else 1100)
    }

    private fun root(): Node = checkNotNull(svc.rootInActiveWindow).also {
        check(it.refresh() && it.packageName?.toString() == PrivateShare.WECHAT &&
            it.windowId == window && it.window?.isActive == true && it.window?.isFocused == true)
    }

    private fun box(n: Node) = Rect().also { n.getBoundsInScreen(it) }

    private fun locate(root: Node, page: Page): Node {
        val targets = mutableSetOf<Node>()
        var title = false
        val labelled = mutableSetOf<Node>()
        val bare = mutableSetOf<Node>()
        var editors = 0
        var editor = ""
        var count = 0
        code = "屏幕规格不符"
        val bounds = svc.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        check(bounds.width() == 1200 && bounds.height() == 2670)
        fun add(node: Node) {
            var n = node
            repeat(5) {
                val r = box(n)
                if (r.isEmpty || r.width() > 400 || r.height() > 350 ||
                    n.windowId != window || n.packageName?.toString() != PrivateShare.WECHAT) return
                if (n.isClickable && n.isEnabled && n.isVisibleToUser) {
                    if (page == Page.CHAT && r.top >= 90 && r.bottom <= 280 && r.left >= 850 ||
                        page == Page.INFO && r.top >= 250 && r.bottom <= 780) targets.add(n)
                    return
                }
                n = n.parent ?: return
            }
        }
        fun visit(n: Node, depth: Int) {
            code = "控件树异常"
            check(++count <= 900 && depth <= 42 && n.windowId == window &&
                n.packageName?.toString() == PrivateShare.WECHAT)
            val r = box(n)
            if (n.isVisibleToUser && !r.isEmpty) {
                if (page == Page.CHAT) {
                    // Do not access bubble text, avatar labels, or editable contents.
                    if (n.isEditable && r.top > 300) { editors++; editor = r.flattenToString() }
                    if (r.left >= 900 && r.top >= 100 && r.bottom <= 260 &&
                        n.contentDescription?.toString() in setOf("更多信息", "聊天信息", "Chat info")) add(n)
                } else if (r.top >= 90 && r.bottom <= 920 && !n.isEditable) {
                    for (raw in listOf(n.text, n.contentDescription)) {
                        val s = raw?.toString()?.trim() ?: continue
                        code = "疑似群聊"
                        check(!s.contains("群聊") && !s.contains("群成员") && !s.contains("群公告") &&
                            !s.contains("Group Chat") && !s.startsWith("聊天信息(") && !s.startsWith("聊天信息（"))
                        if (r.bottom <= 280 && s in setOf("聊天信息","Chat Info")) title = true
                        if (r.top >= 260 && r.bottom <= 760) {
                            if (s == "头像" || s.equals("profile photo", true)) bare.add(n)
                            else if (s.endsWith("头像") || s.endsWith(" profile photo")) {
                                labelled.add(n)
                                add(n)
                            }
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) visit(checkNotNull(n.getChild(i)), depth + 1)
        }
        visit(root, 0)
        if (page == Page.INFO) {
            infoBlock(title, labelled.size, bare.size, targets.size)?.let {
                code = "$it · 标题${if (title) 1 else 0} 头像${labelled.size} 无名${bare.size} 卡片${targets.size}"
                error("invalid info surface")
            }
        }
        if (page == Page.CHAT) {
            code = "菜单${targets.size} 输入框$editors"
            check(editors == 1)
            shape = box(targets.single()).flattenToString() + "/" + editor
        }
        return targets.single()
    }
}
