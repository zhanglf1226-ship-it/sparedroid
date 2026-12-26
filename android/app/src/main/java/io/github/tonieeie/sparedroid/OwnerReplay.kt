package io.github.tonieeie.sparedroid

/**
 * Isolated QA only. Receipt identity is process-local. No notification key, title,
 * body or account identifier. There is deliberately no delivery capability.
 */
internal class OwnerReplay(private val start: Long) {
    private val authority = OwnerNotice()
    private var received = -1L
    private var phase = 0
    private var ticket: Any? = null
    private var issued = -1L
    private var external = false
    private var agentCheck = false
    private var closed = false
    var reason = "等待一条微信新通知"
        private set
    var provenance = "未证实通知归属"
        private set

    fun stop(why: String) {
        closed = true
        ticket = null
        reason = why
        authority.invalidate()
    }

    fun valid(now: Long): Boolean {
        if (!closed && now - start !in 0L..240000L) stop("本轮过期")
        return !closed
    }

    fun post(now: Long, creator: String?, sameUser: Boolean, summary: Boolean,
             group: Boolean?, age: Long, conversation: Boolean) {
        if (!valid(now)) return
        if (received >= 0) return stop("多次微信回调，已拒绝")
        if (summary || !sameUser || creator != "com.tencent.mm" || group == true ||
            age !in 0L..5000L || age > now - start) return stop("摘要、群聊、过期或来源不符")
        // No trusted account + conversation + task relationship on this device.
        // Never derive one from creator, a shortcut or the user's navigation.
        check(authority.posted("com.tencent.mm", creator, sameUser, summary, null, now) == null)
        received = now
        provenance = "类型" + (if (group == null) "未知" else "非群标记") +
            (if (conversation) " · 有会话字段" else " · 无会话字段") + " · 归属未证"
        reason = "收到 1 条 · $provenance"
    }

    fun ready(now: Long) = valid(now) && received >= 0 && phase == 0 &&
        now - received in 0L..180000L

    fun begin(now: Long): Boolean {
        if (!ready(now)) return false
        phase = 1
        return true
    }

    fun issue(now: Long): Any? {
        if (!valid(now) || phase != 1 || now < received) return null
        phase = 2
        issued = now
        return Any().also { ticket = it }
    }

    fun returned(id: Any, now: Long, real: Boolean = false, agent: Boolean = false): Boolean {
        val window = if (agent && real) 0L..90000L else if (real) 0L..12000L else 1000L..5000L
        if (!valid(now) || phase != 2 || ticket !== id || now - issued !in window) {
            stop("回执过期、重复或错配")
            return false
        }
        ticket = null
        agentCheck = agent && real
        external = real
        phase = 3
        return true
    }

    fun verifiedTrial(now: Long) = valid(now) && phase == 3 && external && agentCheck

    fun complete(now: Long): Boolean {
        val ok = valid(now) && phase == 3
        val source = if (agentCheck) "Codex 答案正确，真实任务" else if (external) "Orca 验收任务" else "模拟"
        stop(if (ok) "${source}回执一次 · $provenance · 禁止发送" else "无有效回执")
        return ok
    }
}
