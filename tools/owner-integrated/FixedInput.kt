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
        check(id >= 0 && root.refresh() && root.window?.isActive == true && root.window?.isFocused == true)
        val code = once.code()
        val inbound = root.findAccessibilityNodeInfosByText(code).filter {
            it.isVisibleToUser && !it.isEditable && it.windowId == id &&
                it.packageName?.toString() == PrivateShare.WECHAT && it.text?.toString() == code
        }.single()
        val row = box(inbound)
        check(row.top >= 260 && row.left >= 125 && row.centerX() < 600 && row.height() in 30..220)
        val avatars = mutableListOf<Node>()
        val editors = mutableListOf<Node>()
        val buttons = mutableListOf<Node>()
        var nodes = 0
        fun visit(n: Node, depth: Int) {
            check(++nodes <= 900 && depth <= 42 && n.windowId == id &&
                n.packageName?.toString() == PrivateShare.WECHAT)
            val r = box(n)
            if (n.isVisibleToUser && !r.isEmpty) {
                if (n.isEditable) editors.add(n)
                if (r.top >= 260 && r.right <= 210 && r.width() in 65..170 &&
                    kotlin.math.abs(r.width()-r.height()) <= 12 &&
                    n.className?.toString()?.endsWith("ImageView") == true &&
                    extractAvatarOwner(n.contentDescription?.toString()) != null) avatars.add(n)
                if (sending && !n.isEditable && r.left >= 880 && r.top > row.bottom &&
                    r.width() in 55..305 && r.height() in 40..200 && n.isClickable && n.isEnabled &&
                    n.text?.toString() == "发送") buttons.add(n)
            }
            for (i in 0 until n.childCount) visit(checkNotNull(n.getChild(i)), depth + 1)
        }
        visit(root, 0)
        val avatar = avatars.single { kotlin.math.abs(box(it).centerY() - row.centerY()) <= 68 }
        check(avatars.none { box(it).centerY() > box(avatar).centerY() })
        check(record.hintValid(checkNotNull(extractAvatarOwner(avatar.contentDescription?.toString()))))
        check(inbound.refresh() && inbound.text?.toString() == code && inbound.windowId == id &&
            inbound.isVisibleToUser && box(inbound) == row)
        return editors.singleOrNull() to buttons.singleOrNull()
    }

    fun first(root: Node) {
        inspect(root, false)
        once.first(root.windowId)
    }

    fun stage(root: Node, receipt: Boolean) {
        val input = checkNotNull(inspect(root, false).first)
        check(input.refresh() && input.isEnabled && input.isVisibleToUser && !input.isPassword &&
            input.windowId == root.windowId && input.isEditable && box(input).top > 1000 &&
            input.actionList.any { it.id == Node.ACTION_SET_TEXT })
        once.stage(root.windowId, receipt, input.text.isNullOrEmpty() || input.isShowingHintText)
        editor = input
        check(input.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, Once.TEXT)
        }))
    }

    fun click(root: Node): Boolean {
        val (input, button) = inspect(root, true)
        check(input != null && button != null && input == editor && input.refresh() &&
            input.windowId == root.windowId && input.isVisibleToUser && input.isEditable &&
            input.isEnabled && !input.isShowingHintText)
        check(button.refresh() && button.windowId == root.windowId && button.isClickable &&
            button.isVisibleToUser && button.isEnabled && button.text?.toString() == "发送" &&
            button.packageName?.toString() == PrivateShare.WECHAT &&
            box(button).left >= box(input).right - 8 &&
            kotlin.math.abs(box(button).centerY() - box(input).centerY()) <= 65)
        check(root.refresh() && root.window?.isActive == true && root.window?.isFocused == true)
        once.consume(root.windowId, input.text?.toString())
        return button.performAction(Node.ACTION_CLICK)
    }
}
