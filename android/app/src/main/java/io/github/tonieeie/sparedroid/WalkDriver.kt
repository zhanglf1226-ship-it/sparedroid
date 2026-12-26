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
internal class WalkDriver(private val svc: BotAccessibilityService, private val owner: OwnerFlow) {
    private var run: OwnerReplay? = null
    private var waitingReply = false
    private val external get() = svc.application as? TrialReceipt
    private val handler = Handler(Looper.getMainLooper())
    private var walk: OwnerWalk? = null
    private var collectName = false
    private var captured: String? = null

    fun bindingName(id: Int): String? {
        check(!running && id >= 0)
        window = id
        activity = "com.tencent.mm.SingleChatInfoUI"
        collectName = true
        try {
            locate(root(), Page.INFO)
            return captured
        } finally {
            collectName = false
            captured = null
            activity = ""
            window = -1
        }
    }

    private var result = "未启动"
    private var clicks = 0
    private var matches = 0
    private var returns = 0
    private var pending = false
    private var activeStep = 1
    private var inspectionStart = 0L
    private var window = -1
    private var activity = ""
    private var code = ""
    private val surface = ChatSurface()
    private var hint: Int? = null
    private var deadline = 0L
    private var diagnostic = ""
    private var shape = ""
    private var schedule = LaunchSchedule()
    private val launchTick = Runnable {
        val flow = walk ?: return@Runnable
        if (flow.stage == 1) {
            schedule.started(elapsedRealtime())
            poll(flow)
        }
    }
    private fun wake(event: Boolean) {
        val delay = schedule.schedule(elapsedRealtime(), event) ?: return
        handler.removeCallbacks(launchTick)
        handler.postDelayed(launchTick, delay)
    }
    private var frames = LaunchFrames()
    private var sawWechat = false
    val running get() = walk != null

    fun arm() {
        if (running || OwnerCapture.active) return
        val replay = owner.replay
        if (replay == null || !replay.begin(elapsedRealtime())) {
            result = "通知已失效，拒绝启动"
            return
        }
        run = replay
        waitingReply = false
        val budget = if (external?.agentCheck == true) 115000L else 45000L
        val flow = OwnerWalk(elapsedRealtime(), budget)
        clicks = 0
        matches = 0
        returns = 0
        walk = flow
        deadline = elapsedRealtime() + budget
        hint = null
        surface.reset()
        diagnostic = "未发现活动微信窗口"
        schedule = LaunchSchedule()
        wake(false)
        pending = false
        window = -1
        activity = ""
        result = "等待打开私聊"
        frames = LaunchFrames()
        sawWechat = false
        handler.postDelayed({
            end(when {
                flow.expected == Page.CHAT -> diagnostic + if (sawWechat) "（有事件）" else "（无事件）"
                else -> "N3 等待下一页面超时"
            })
        }, budget)
    }

    fun finishTrial(): String {
        if (running) end("已停止")
        return result
    }

    private fun end(message: String) {
        val flow = walk ?: return
        result = "第${if (pending) activeStep else flow.stage.coerceAtMost(9)}步 · $message\n头像点击$clicks · ID一致$matches · 返回聊天窗$returns"
        run?.let {
            if (it.valid(elapsedRealtime())) it.stop("核对未完成")
            result += "\n" + it.reason
        }
        result += "\n" + frames.summary() + "\n" + schedule.timing() + "\n" + frames.transitions()
        runCatching { external?.clearCheck() }
        owner.finished(result)
        run = null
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
        if (flow.stage == 1) {
            frames.windowEvent(owner.launch.elapsed(elapsedRealtime()))
            wake(true)
        }
        if (OwnerIdentity.sameSurface(window, activity, e.windowId, name, true)) return
        val shortName = name.substringAfterLast('.')
        val page = if (!name.startsWith("com.tencent.mm.")) null else when (shortName) {
            "ChattingUI", "ChattingMainUI", "ChattingUIFragment", "ChattingUI\$a" -> Page.CHAT
            "SingleChatInfoUI", "ChatInfoUI" -> Page.INFO
            "ContactInfoUI", "ContactProfileUI", "ContactInfoNewUI" -> Page.PROFILE
            else -> null
        }
        if (!pending && flow.expected == Page.CHAT) {
            if (page == Page.INFO || page == Page.PROFILE) return end("非聊天页")
            if (page == Page.CHAT && e.windowId >= 0) hint = e.windowId
            surface.event(e.windowId, name.takeIf { page == Page.CHAT })
            if (surface.detail == "窗口事件打断") diagnostic = surface.detail
            return
        }
        if (sameStructuralChat(flow.expected, page, window, e.windowId, activity, pending)) return
        val rootOk = e.windowId != window && e.windowId >= 0 && runCatching { root() }.isSuccess
        val eventLive = e.windowId >= 0 && svc.windows.any { it.id == e.windowId && (it.isActive || it.isFocused) }
        if (backgroundWechatEvent(flow.expected, page, window, e.windowId, waitingReply, rootOk, eventLive)) return
        val widget = name.startsWith("android.widget.") || name.startsWith("android.view.")
        transitionFault(flow.expected, page, window, e.windowId, pending, waitingReply, widget)?.let {
            val timing = if (pending) " · 复核第${elapsedRealtime() - inspectionStart}毫秒" else ""
            val detail = if (it.startsWith("W2 ")) {
                val kind = when {
                    page != null -> page.name
                    shortName == "LauncherUI" -> "LAUNCHER"
                    widget -> "WIDGET"
                    else -> "OTHER"
                }
                " · 根${if (rootOk) 1 else 0}活${if (eventLive) 1 else 0}类$kind"
            } else ""
            return end(it + timing + detail)
        }
        activity = name
        window = e.windowId
        advance(flow, checkNotNull(page), e)
    }

    private fun foreground(): Node {
        val primary = svc.rootInActiveWindow
        val wx = primary?.let { it.packageName?.toString() == PrivateShare.WECHAT }
        if (walk?.stage == 1) {
            frames.primary(wx)
            if (wx == false) frames.nonWechatRoot(
                primary.packageName?.toString() == svc.packageName,
                primary.packageName?.toString() == "io.github.tonieeie.sparedroid")
        }
        if (primary != null && wx == true) return primary
        // A contradictory primary is a veto. Only inspect an alternative if
        // there is no current root, or a known stale root has already lost focus.
        if (primary != null) {
            val old = checkNotNull(primary.window)
            check(!old.isActive && !old.isFocused)
        }
        code = "未找到唯一聚焦窗口"
        val active = svc.windows.filter { it.isActive || it.isFocused }
        val app = active.single()
        val focusedApp = app.isActive && app.isFocused &&
            app.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
        check(focusedApp)
        val node = checkNotNull(app.root)
        check(frames.allowFallback(active.size, focusedApp, app.id == node.windowId,
            node.packageName?.toString() == PrivateShare.WECHAT))
        return node
    }

    private fun poll(flow: OwnerWalk) {
        if (walk !== flow) return
        if (run?.valid(elapsedRealtime()) != true) return end("通知已失效")
        if (elapsedRealtime() >= deadline) return end(diagnostic)
        val scanStart = elapsedRealtime()
        if (flow.stage == 1) owner.launch.failure(scanStart)?.let {
            return end("$it · 扫描前 · $diagnostic")
        }
        if (waitingReply) {
            if (runCatching { root() }.isFailure) return end("等待期间窗口变化")
            handler.postDelayed({ poll(flow) }, 400)
            return
        }
        if (!pending && flow.expected == Page.CHAT) {
            code = "未发现活动微信窗口"
            runCatching {
                val active = if (flow.stage == 1) foreground() else checkNotNull(svc.rootInActiveWindow)
                check(active.packageName?.toString() == PrivateShare.WECHAT)
                code = "微信窗口未聚焦"
                val id = active.windowId
                check(id >= 0 && active.refresh() && active.windowId == id &&
                    active.window?.isActive == true && active.window?.isFocused == true)
                if (flow.stage == 1) {
                    frames.focused()
                    schedule.focused(elapsedRealtime(), owner.launch.elapsed(elapsedRealtime()))
                }
                window = id
                locate(active, Page.CHAT)
                if (flow.stage == 1) {
                    frames.chat()
                    schedule.chat(owner.launch.elapsed(elapsedRealtime()))
                }
                val scanEnd = elapsedRealtime()
                if (flow.stage == 1) owner.launch.failure(scanEnd, id)?.let {
                    return end("$it · 本次扫描${scanEnd - scanStart}毫秒")
                }
                diagnostic = if (hint != null && hint != id) "事件窗口冲突" else "结构尚未稳定"
                if (surface.observe(id, shape, hint, elapsedRealtime())) {
                    activity = "structure"
                    hint = null
                    surface.reset()
                    advance(flow, Page.CHAT, null)
                } else if (hint == null || hint == id) diagnostic = surface.detail
            }.onFailure {
                diagnostic = code
                surface.reset()
            }
        }
        if (walk === flow) {
            if (flow.stage == 1) wake(false)
            else handler.postDelayed({ poll(flow) }, 400)
        }
    }

    private class MissingChild : Exception()

    private fun advance(flow: OwnerWalk, page: Page, e: AccessibilityEvent?) {
        activeStep = flow.stage
        inspectionStart = elapsedRealtime()
        pending = true
        val scan = InfoScan()
        val expectedShape = shape
        val action = flow.observe(page, window, elapsedRealtime())
        if (action == Action.STOP) return end("窗口不连续")
        if (action == Action.CHECK) {
            OwnerCapture.start(flow) {}
            OwnerCapture.event(svc, checkNotNull(e))
        }
        fun inspect() {
            if (walk === flow) runCatching {
                if (run?.valid(elapsedRealtime()) != true) return@runCatching end("通知已失效")
                code = "核对条件已改变"
                check(owner.permitted())
                code = "窗口失焦"
                val root = root()
                var next = action
                if (action == Action.CHECK) {
                    val seen = OwnerCapture.current(flow)
                    if (seen == null) return@runCatching end(OwnerCapture.reason)
                    next = flow.verified(seen, elapsedRealtime(), OwnerRecord(svc)::matches)
                    OwnerCapture.clear(flow)
                    if (next != Action.BACK) return@runCatching end("主人不匹配")
                    matches++
                }
                val target = if (page == Page.PROFILE) null else try {
                    locate(root, page)
                } catch (gap: MissingChild) {
                    if (action != Action.CONTACT || !scan.retry(true, root.windowId == window,
                            elapsedRealtime() + 250 < deadline)) throw gap
                    // Discard the entire partial tree. Recheck the focused root and
                    // replay state on the main thread before a new read, never a click.
                    handler.postDelayed({ inspect() }, 250)
                    return@runCatching
                }
                code = "操作前窗口变化"
                check(elapsedRealtime() < deadline)
                if (page == Page.CHAT) check(shape == expectedShape)
                root()
                if (page == Page.CHAT && activeStep in setOf(5, 9)) returns++
                if (activeStep == 5) {
                    val replay = checkNotNull(run)
                    code = "S1 最新入站测试码或头像未确认"
                    owner.fixed?.verifyInbound(root())
                    val ticket = checkNotNull(replay.issue(elapsedRealtime()))
                    waitingReply = true
                    val transport = external
                    val started = elapsedRealtime()
                    code = "回执通道不可用"
                    transport?.beginCheck()
                    fun pollReceipt() {
                        if (walk === flow) runCatching receipt@{
                            check(owner.permitted() && replay.valid(elapsedRealtime()))
                            if (transport != null && !transport.readCheck()) {
                                check(elapsedRealtime() - started < (if (transport.agentCheck) 90000L else 12000L))
                                handler.postDelayed({ pollReceipt() }, 150)
                                return@receipt
                            }
                            check(replay.returned(ticket, elapsedRealtime(), transport != null, transport?.agentCheck == true))
                            check(locate(root(), Page.CHAT) == target && shape == expectedShape)
                            check(elapsedRealtime() < deadline && replay.valid(elapsedRealtime()))
                            root()
                            check(target != null && target.refresh() && target.windowId == window &&
                                target.packageName?.toString() == PrivateShare.WECHAT &&
                                target.isEnabled && target.isVisibleToUser && target.isClickable)
                            check(target.performAction(Node.ACTION_CLICK))
                            waitingReply = false
                            pending = false
                        }.onFailure { end("回执超时、错配或目标变化") }
                    }
                    handler.postDelayed({ pollReceipt() }, if (transport == null) 2000 else 250)
                    return@runCatching
                }
                when (next) {
                    Action.MENU, Action.CONTACT -> {
                        if (next == Action.CONTACT) {
                            val fresh = locate(root(), page)
                            code = "T7 两次卡片目标不同"
                            check(fresh == target)
                        }
                        code = "T8 点击前目标失效"
                        check(elapsedRealtime() < deadline && run?.valid(elapsedRealtime()) == true)
                        root()
                        check(target != null && target.refresh() && target.windowId == window &&
                            target.packageName?.toString() == PrivateShare.WECHAT &&
                            target.isVisibleToUser && target.isEnabled && target.isClickable)
                        code = "无法打开"
                        check(target.performAction(Node.ACTION_CLICK))
                        if (next == Action.CONTACT) clicks++
                    }
                    Action.BACK -> check(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                    Action.FINISHED -> {
                        val fixed = owner.fixed
                        if (fixed == null) {
                            check(run?.complete(elapsedRealtime()) == true)
                            end("两轮一致，已返回。未发送")
                        } else {
                            code = "S2 发送前复核失败，禁止重试"
                            val replay = checkNotNull(run)
                            check(matches == 2 && returns == 2 && clicks == 2 && fixed.agentCheck &&
                                replay.verifiedTrial(elapsedRealtime()) && owner.permitted())
                            fixed.stage(root())
                            handler.postDelayed({
                                if (walk === flow) runCatching {
                                    check(owner.permitted() && replay.verifiedTrial(elapsedRealtime()) &&
                                        elapsedRealtime() < deadline)
                                    val clicked = fixed.clickOnce(root())
                                    replay.stop("受控试发结束，禁止重试")
                                    end(if (clicked) "已点击一次，请在接收端确认" else "点击结果不明，不重试")
                                }.onFailure { err ->
                                    val detail = err.message?.takeIf { it.startsWith("S3") || it.startsWith("O") }
                                    end(detail ?: "S3 未确认发送结果，可能留有草稿，不重试")
                                }
                            }, 450)
                            return@runCatching
                        }
                    }
                    else -> end("已拒绝")
                }
                pending = false
            }.onFailure { err ->
                val detail = err.message?.takeIf {
                    it.startsWith("S1") || it.startsWith("S2") || it.startsWith("S3") || it.startsWith("O")
                }
                end(detail ?: code)
            }
        }
        handler.postDelayed({ inspect() }, if (page == Page.PROFILE) 2300 else 1100)
    }

    private fun root(): Node = checkNotNull(svc.rootInActiveWindow).also {
        check(it.refresh() && it.packageName?.toString() == PrivateShare.WECHAT &&
            it.windowId == window && it.window?.isActive == true && it.window?.isFocused == true)
    }

    private fun box(n: Node) = Rect().also { n.getBoundsInScreen(it) }

    private fun locate(root: Node, page: Page): Node {
        val limits = InfoScan()
        val targets = mutableSetOf<Node>()
        var title = false
        val labelled = mutableSetOf<Node>()
        val bare = mutableSetOf<Node>()
        val modes = mutableListOf<String>()
        val emoji = mutableListOf<String>()
        val more = mutableListOf<String>()
        val photos = mutableMapOf<Node, MutableSet<Node>>()
        val captions = mutableMapOf<Node, MutableSet<Node>>()
        val actions = mutableSetOf<Node>()
        var editors = 0
        var editor = ""
        var count = 0
        code = "屏幕规格不符"
        val bounds = svc.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        check(bounds.width() == 1200 && bounds.height() == 2670)
        fun button(node: Node): Node? {
            var n = node
            repeat(5) {
                val r = box(n)
                if (r.isEmpty || r.width() > 400 || r.height() > 350 ||
                    n.windowId != window || n.packageName?.toString() != PrivateShare.WECHAT) return null
                if (n.isClickable && n.isEnabled && n.isVisibleToUser) {
                    if (page == Page.CHAT && r.top >= 90 && r.bottom <= 280 && r.left >= 850 ||
                        page == Page.INFO && r.top >= 250 && r.bottom <= 780) return n
                    return null
                }
                n = n.parent ?: return null
            }
            return null
        }
        fun cells(node: Node): Set<Node> {
            val result = mutableSetOf<Node>()
            var n = node
            repeat(6) {
                val r = box(n)
                if (r.isEmpty || r.width() > 400 || r.height() > 350 ||
                    r.top < 250 || r.bottom > 780 || n.windowId != window ||
                    !n.isVisibleToUser || n.packageName?.toString() != PrivateShare.WECHAT) return result
                result.add(n)
                n = n.parent ?: return result
            }
            return result
        }
        fun add(node: Node) { button(node)?.let { targets.add(it) } }
        fun visit(n: Node, depth: Int) {
            code = "T9 控件读取异常"
            limits.fault(++count, depth, n.windowId == window,
                n.packageName?.toString() == PrivateShare.WECHAT)?.let {
                code = it
                error("invalid node")
            }
            val r = box(n)
            if (n.isVisibleToUser && !r.isEmpty) {
                if (page == Page.CHAT) {
                    // Do not access bubble text, avatar labels, or editable contents.
                    if (n.isEditable && r.top > 300) { editors++; editor = r.flattenToString() }
                    if (r.top >= 2280 && r.bottom <= 2670 && r.width() in 50..215 &&
                        r.height() in 50..215 && !n.isEditable && n.isClickable &&
                        (r.right <= 225 || r.left >= 795)) {
                        val label = n.contentDescription?.toString()?.trim()
                        val position = r.flattenToString()
                        if (r.right <= 225 && label in setOf("切换到按住说话", "切换到语音", "切换到键盘",
                                "切换到语音输入", "Switch to Hold to Talk", "Switch to keyboard")) modes.add(position)
                        if (r.left >= 795 && label in setOf("表情", "表情按钮", "Emoji", "Stickers")) emoji.add(position)
                        if (r.left >= 970 && label in setOf("更多功能", "更多", "More functions", "More")) more.add(position)
                    }
                    if (r.left >= 900 && r.top >= 100 && r.bottom <= 260 &&
                        n.contentDescription?.toString() in setOf("更多信息", "聊天信息", "Chat info")) add(n)
                } else if (r.top >= 90 && r.bottom <= 920 && !n.isEditable) {
                    val card = if (r.top >= 260 && r.bottom <= 760) button(n) else null
                    if (card != null && n.className?.toString()?.endsWith("ImageView") == true &&
                        r.width() in 65..210 && kotlin.math.abs(r.width()-r.height()) <= 14)
                        photos.getOrPut(card) { mutableSetOf() }.add(n)
                    for (raw in listOf(n.text, n.contentDescription)) {
                        val s = raw?.toString()?.trim() ?: continue
                        code = "疑似群聊"
                        check(!s.contains("群聊") && !s.contains("群成员") && !s.contains("群公告") &&
                            !s.contains("Group Chat") && !s.startsWith("聊天信息(") && !s.startsWith("聊天信息（"))
                        if (r.bottom <= 280 && s in setOf("聊天信息","Chat Info")) title = true
                        if (r.top >= 260 && r.bottom <= 760) {
                            if (card != null && s.isNotEmpty()) {
                                if (s in setOf("+", "-", "＋", "Add", "Remove") ||
                                    s.startsWith("添加") || s.startsWith("删除") || s.startsWith("邀请"))
                                    actions.add(card)
                                else if (n.className?.toString()?.endsWith("TextView") == true &&
                                    n.text?.toString()?.trim() == s && !s.endsWith("头像"))
                                    captions.getOrPut(card) { mutableSetOf() }.add(n)
                            }
                            if (s == "头像" || s.equals("profile photo", true)) bare.add(n)
                            else if (s.endsWith("头像") || s.endsWith(" profile photo")) {
                                labelled.add(n)
                                add(n)
                            }
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) {
                code = "T5 子控件缺失"
                visit(n.getChild(i) ?: throw MissingChild(), depth + 1)
            }
        }
        visit(root, 0)
        if (page == Page.INFO) {
            code = "T6 未确认单聊信息页"
            check(activity.endsWith(".SingleChatInfoUI"))
            code = "T9 卡片读取异常"
            if (collectName && title && captions.size == 1) {
                val entry = captions.entries.single()
                if (entry.key !in actions) captured = entry.value.singleOrNull()?.text?.toString()
                    ?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 }
            }
            val paired = photos.keys.intersect(captions.keys)
            val card = paired.singleOrNull()
            val single = activity.endsWith(".SingleChatInfoUI")
            if (card != null && card !in actions && captions.size == 1 &&
                bare.all { button(it) == card } &&
                WalkControls.singleCard(single, title, labelled.size, bare.size, paired.size,
                    photos.getValue(card).size, captions.getValue(card).size, 0)) {
                val photo = box(photos.getValue(card).single())
                val caption = box(captions.getValue(card).single())
                if (caption.top >= photo.bottom - 8 && kotlin.math.abs(caption.centerX()-photo.centerX()) <= 50)
                    return card
            }
            var shared = 0
            val captionButton = captions.keys.singleOrNull()
            if (single && title && labelled.isEmpty() && bare.isEmpty() && paired.isEmpty() &&
                captionButton != null && captions.getValue(captionButton).size == 1) {
                val caption = box(captions.getValue(captionButton).single())
                val parents = cells(captionButton)
                val candidates = photos.filter { (target, images) ->
                    val image = images.singleOrNull() ?: return@filter false
                    val photo = box(image)
                    val common = parents.intersect(cells(target))
                    val same = common.any { box(it).contains(photo) && box(it).contains(caption) }
                    if (same) shared++
                    val action = actions.any { a -> cells(a).any { it in common } }
                    splitPhoto(single, title, same, action, caption.centerX() - photo.centerX(),
                        caption.top - photo.bottom)
                }
                if (shared == 1 && candidates.size == 1) return candidates.keys.single()
            }
            infoBlock(title, labelled.size, bare.size, targets.size)?.let {
                code = "$it · 标题${if (title) 1 else 0} 头像${labelled.size} 无名${bare.size} 卡片${targets.size} 图${photos.size} 名${captions.size} 配${paired.size} 同格$shared 单${if(single) 1 else 0}"
                error("invalid info surface")
            }
        }
        if (page == Page.CHAT) {
            code = "菜单${targets.size} 输入框$editors 模式${modes.size} 表情${emoji.size} 更多${more.size}"
            check(WalkControls.composer(editors, modes.size, emoji.size, more.size))
            if (editors == 0) editor = listOf(modes, emoji, more).joinToString("/") { it.single() }
            shape = box(targets.single()).flattenToString() + "/" + editor
        }
        return targets.single()
    }
}
