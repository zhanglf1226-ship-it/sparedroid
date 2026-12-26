package io.github.tonieeie.sparedroid

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo as Node

/** Narrow layout for the approved 1200 x 2670 phone. No coordinate taps. */
internal class FixedInput(private val app: LocalOnly) {
    private val record = OwnerRecord(app)
    private val used = java.io.File(app.noBackupFilesDir, "qa23-consumed")
    val once = Once { used.createNewFile() }
    private var editor: Node? = null

    fun arm(): String {
        check(!used.exists())
        return once.arm()
    }

    private fun box(node: Node) = Rect().also { node.getBoundsInScreen(it) }

    private fun inspect(root: Node, sending: Boolean): Pair<Node?, Node?> {
        val id = root.windowId
        check(id >= 0 && root.refresh() && root.window?.isActive == true && root.window?.isFocused == true) {
            "S1a 聊天窗口失焦或无效"
        }
        val code = once.code()
        val inbounds = mutableListOf<Node>()
        val avatars = mutableListOf<Node>()
        val editors = mutableListOf<Node>()
        val rawButtons = mutableListOf<Node>()
        var nodes = 0
        fun visit(n: Node, depth: Int) {
            check(++nodes <= 900 && depth <= 42 && n.windowId == id &&
                n.packageName?.toString() == PrivateShare.WECHAT) { "S1d 聊天树超限或窗口变更" }
            val r = box(n)
            if (n.isVisibleToUser && !r.isEmpty) {
                if (n.isEditable) editors.add(n)
                if (!n.isEditable && n.text?.toString()?.trim() == code) inbounds.add(n)
                if (r.top >= 260 && r.right <= 210 && r.width() in 65..170 &&
                    kotlin.math.abs(r.width()-r.height()) <= 12 &&
                    n.className?.toString()?.endsWith("ImageView") == true &&
                    extractAvatarOwner(n.contentDescription?.toString()) != null) avatars.add(n)
                if (sending && !n.isEditable && r.left >= 880 &&
                    r.width() in 55..305 && r.height() in 40..200 && n.isClickable && n.isEnabled &&
                    n.text?.toString() == "发送") rawButtons.add(n)
            }
            for (i in 0 until n.childCount) visit(checkNotNull(n.getChild(i)) { "S1d 子控件缺失" }, depth + 1)
        }
        visit(root, 0)
        check(inbounds.size == 1) { "S1b 入站码节点${inbounds.size} 头像${avatars.size}" }
        val inbound = inbounds.single()
        val row = box(inbound)
        check(row.top >= 260 && row.left >= 125 && row.centerX() < 600 && row.height() in 30..220) {
            "S1c 气泡范围(${row.left},${row.top},${row.right},${row.bottom})"
        }
        val buttons = rawButtons.filter { box(it).top > row.bottom }
        val matchedAvatars = avatars.filter { kotlin.math.abs(box(it).centerY() - row.centerY()) <= 68 }
        check(matchedAvatars.size == 1) { "S1e 同行头像${matchedAvatars.size} 总头像${avatars.size}" }
        val avatar = matchedAvatars.single()
        check(avatars.none { box(it).centerY() > box(avatar).centerY() }) { "S1f 非最新入站头像" }
        check(record.hintValid(checkNotNull(extractAvatarOwner(avatar.contentDescription?.toString())))) {
            "S1g 头像名与预筛不符"
        }
        check(inbound.refresh() && inbound.text?.toString()?.trim() == code && inbound.windowId == id &&
            inbound.isVisibleToUser && box(inbound) == row) { "S1h 刷新后气泡变化" }
        return editors.singleOrNull() to buttons.singleOrNull()
    }

    fun first(root: Node) {
        inspect(root, false)
        once.first(root.windowId)
    }

    fun stage(root: Node, receipt: Boolean) {
        val input = checkNotNull(inspect(root, false).first) { "S2a 未找到唯一输入框" }
        check(input.refresh() && input.isEnabled && input.isVisibleToUser && !input.isPassword &&
            input.windowId == root.windowId && input.isEditable && box(input).top > 1000 &&
            input.actionList.any { it.id == Node.ACTION_SET_TEXT }) { "S2b 输入框状态不合规" }
        once.stage(root.windowId, receipt, input.text.isNullOrEmpty() || input.isShowingHintText)
        editor = input
        check(input.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, Once.TEXT)
        })) { "S2c 填字动作失败" }
    }

    fun click(root: Node): Boolean {
        val (input, button) = inspect(root, true)
        check(input != null && button != null && input == editor && input.refresh() &&
            input.windowId == root.windowId && input.isVisibleToUser && input.isEditable &&
            input.isEnabled && !input.isShowingHintText) {
            "S3a 发送前输入框或按钮缺失(入${if (input != null) 1 else 0}按${if (button != null) 1 else 0})"
        }
        check(button.refresh() && button.windowId == root.windowId && button.isClickable &&
            button.isVisibleToUser && button.isEnabled && button.text?.toString() == "发送" &&
            button.packageName?.toString() == PrivateShare.WECHAT &&
            box(button).left >= box(input).right - 8 &&
            kotlin.math.abs(box(button).centerY() - box(input).centerY()) <= 65) { "S3b 发送按钮位置或状态不合规" }
        check(root.refresh() && root.window?.isActive == true && root.window?.isFocused == true) {
            "S3c 点击前窗口失焦"
        }
        once.consume(root.windowId, input.text?.toString())
        return button.performAction(Node.ACTION_CLICK)
    }
}
