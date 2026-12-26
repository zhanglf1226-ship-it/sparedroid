package io.github.tonieeie.sparedroid

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView

/** Not exported. No extras, clipboard, editable fields, saved view state or network. */
class OwnerActivity : Activity() {
    private val fixed get() = application as? FixedTrial
    private lateinit var column: LinearLayout
    private val record by lazy { OwnerRecord(this) }
    private var session = Any()
    private var waiting = false
    private var showing = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        setContentView(ScrollView(this).apply { addView(column) })
        display((if (fixed != null) "绑定不发送，单次试发需另点按钮。" else "仅核对身份，不发送。") + "点击开始后，从主人私聊点右上角菜单，停留三秒再点头像，资料页停留五秒，再从最近任务返回。请在 90 秒内完成，读取后 30 秒内核对。")
        startButton()
    }

    private var listening: OwnerFlow? = null
    private fun noticePanel(service: OwnerFlow) {
        if (listening !== service || isDestroyed || isFinishing) return
        display(service.report() + "\n请保持此页在前台，收到匹配的新通知后自动核对两轮。结束后返回查看结果。")
        button("刷新状态") { noticePanel(service) }
        button("结束监听") { service.cancel(); listening = null; reset("已结束") }
    }

    private fun startButton() {
        if (runCatching { !record.empty() }.getOrDefault(false)) {
            column.addView(TextView(this).apply {
                text = "本轮核对最多 4 分钟。期间微信新通知不转发，远端指令会被拒绝。完成后请点结束监听。"
            })
            button(if (fixed != null) "授权仅一次：核验通过：870" else "等待新通知并自动核对（不发送）") {
                val live = BotAccessibilityService.instance?.ownerFlow
                if (live == null) reset("无障碍服务未就绪")
                else if (fixed != null) runCatching {
                    check(live.listen()) { live.report() }
                    val challenge = fixed!!.armOnce()
                    listening = live
                    display("已授权一次。请用主人微信发送下面的 8 位测试码，随后保持手机不动。\n$challenge")
                    button("刷新状态") { noticePanel(live) }
                    button("结束监听") { live.cancel(); listening = null; reset("已结束") }
                }.onFailure { reset("单次授权失败：" + (it.message ?: it.javaClass.simpleName)) }
                else if (live.listen()) {
                    listening = live
                    noticePanel(live)
                } else reset(live.report())
            }
        }
        button("开始本机核对") {
            session = Any()
            runCatching {
                check(BotAccessibilityService.instance != null && !Config(this).dumpMode)
                BotAccessibilityService.instance?.ownerFlow?.prepare()
                OwnerCapture.start(session) { if (!isDestroyed) reset("已超时") }
                waiting = true
                display("请切换至微信，打开主人的联系人资料页，再返回这里。")
                button("取消") { finish() }
            }.onFailure { reset("无法开始，请检查无障碍连接、侦察模式和任务状态。") }
        }
    }

    override fun onResume() {
        super.onResume()
        listening?.let { noticePanel(it); return }
        if (!waiting) return
        runCatching {
            val seen = checkNotNull(OwnerCapture.current(session))
            if (!record.empty()) {
                val match = record.matches(seen.id)
                val extra = BotAccessibilityService.instance?.ownerFlow?.bound(match).orEmpty()
                reset(if (match) "与本机记录一致，未授权发送。$extra" else "不匹配或记录异常，已拒绝。")
                return
            }
            waiting = false
            showing = true
            val confirmation = OwnerIdentity.Confirmation(seen)
            display("请独立核实这确实是唯一主人的微信 ID，不能只看昵称。\n\n${seen.id}\n\n确认后仅保存本机校验值，不能自动改绑。")
            val currentSession = session
            column.postDelayed({ if (showing && currentSession === session) reset("已失效") },
                (seen.end + 30000 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            button("取消") { finish() }
            button("确认这是主人") {
                runCatching {
                    check(confirmation.decide(OwnerCapture.current(session), SystemClock.elapsedRealtime(),
                        hasWindowFocus() && !Config(this).dumpMode, record::empty, record::enroll))
                    val extra = BotAccessibilityService.instance?.ownerFlow?.bound(true).orEmpty()
                    reset("已在本机确认。自动发送仍关闭。$extra")
                }.onFailure { reset("确认失败，未授权发送。") }
            }
        }.onFailure { reset("已拒绝。"+ OwnerCapture.reason) }
    }

    override fun onPause() {
        if (showing) reset("确认已取消")
        super.onPause()
    }

    override fun onDestroy() {
        if (waiting || showing) {
            OwnerCapture.clear(session)
            BotAccessibilityService.instance?.ownerFlow?.clearPreparation()
        }
        listening?.cancel()
        super.onDestroy()
    }

    private fun reset(message: String) {
        if (waiting || showing) {
            OwnerCapture.clear(session)
            BotAccessibilityService.instance?.ownerFlow?.clearPreparation()
        }
        waiting = false
        showing = false
        display(message)
        startButton()
        button("返回") { finish() }
    }

    private fun display(message: String) {
        column.removeAllViews()
        (column.parent as? ScrollView)?.scrollTo(0, 0)
        column.addView(TextView(this).apply { text = message; textSize = 19f; isSaveEnabled = false })
    }

    private fun button(title: String, action: () -> Unit) {
        column.addView(Button(this).apply {
            text = title
            filterTouchesWhenObscured = true
            setOnClickListener { action() }
        })
    }
}
