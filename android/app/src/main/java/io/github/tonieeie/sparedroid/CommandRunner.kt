package io.github.tonieeie.sparedroid

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom

/**
 * 执行服务器下发的指令。单线程串行：同一时刻只有一个指令在操作企业微信界面，
 * 两个指令同时点来点去必然出事。
 *
 * 指令格式（服务器 GET /commands 返回）：
 *   {"id": "...", "type": "send_text", "args": {"chat": "群名", "text": "...", "expires_at": 毫秒}}
 *   {"id": "...", "type": "reply_quote", "args": {"chat": "群名", "quote_key": "原消息规范化文字", "text": "..."}}
 *                                                                  引用原消息回复（找不到原消息就普通发送）
 *   {"id": "...", "type": "share_file", "args": {"chat": "群名", "path": "files/xx", "filename": "报价单.pdf", "caption": "..."}}
 *                                                                  下载文件并经企业微信"分享→选群"发出
 *   {"id": "...", "type": "snapshot",  "args": {"chat": "群名"}}   打开会话并读出整屏文字
 *   {"id": "...", "type": "dump"}                                  导出当前界面完整控件树
 *   {"id": "...", "type": "home"}                                  回到桌面
 *
 * 每条指令执行完都回报一条 command_result 事件（成功或带错误码的失败）。
 */
object CommandRunner {
    private val exec = Executors.newSingleThreadExecutor()

    @Volatile var busy = false
        private set

    fun submit(ctx: Context, cmd: JSONObject) {
        val app = ctx.applicationContext
        val blocked = OwnerCapture.active || OwnerLane.local.active
        exec.execute { run(app, cmd, blocked) }
    }

    /**
     * 通用动作，一步一个。全部只作用于受控应用（见 Config.apps）。
     *   {"do": "launch", "package": "com.x"}      打开应用
     *   {"do": "read"}                             读出当前屏幕的全部文字 → result.screen
     *   {"do": "tap", "text": "确定"}              点文字 / 描述为「确定」的控件（"contains": true 时包含即可）
     *   {"do": "tap", "x": 540, "y": 1200}         点坐标
     *   {"do": "input", "text": "..."}             往输入框填字
     *   {"do": "scroll", "direction": "down"}      滚动
     *   {"do": "back"} / {"do": "home"}            返回 / 回桌面
     *   {"do": "wait", "ms": 800}                  等一下（最多 10 秒）
     */
    private fun step(svc: BotAccessibilityService, s: JSONObject, result: JSONObject) {
        when (val what = s.optString("do")) {
            "launch" -> svc.launch(s.getString("package"))
            "read" -> result.put("screen", svc.readScreen())
            "tap" -> if (s.has("x")) svc.tapAt(s.getInt("x"), s.getInt("y"))
                     else svc.tapText(s.getString("text"), s.optBoolean("contains", false))
            "input" -> svc.inputText(s.getString("text"))
            "scroll" -> svc.scroll(s.optString("direction", "down") != "up")
            "back" -> svc.back()
            "home" -> svc.goHome()
            "wait" -> Thread.sleep(s.optLong("ms", 500).coerceIn(0, 10_000))
            "long_press" -> svc.longPressText(s.getString("text"), s.optBoolean("contains", false))
            "swipe" -> svc.swipe(s.getInt("x1"), s.getInt("y1"), s.getInt("x2"), s.getInt("y2"), s.optLong("ms", 300))
            "wait_for" -> svc.waitForText(s.getString("text"), s.optBoolean("contains", true), s.optLong("timeout_ms", 8_000))
            "screenshot" -> result.put("screenshot", svc.screenshot(s.optInt("max_width", 1080), s.optInt("quality", 70)))
            "notify_action" -> svc.notificationAction(s.getString("chat"), s.getString("action"))
            else -> throw CmdError("unknown_step", "不认识的动作：$what")
        }
        Thread.sleep(250) // 让界面跟上
    }

    /** 往通知的回复框里填字并提交 —— 跟在通知栏里直接回复一样。发出后系统不给回执，只能报"已提交"。 */
    private fun quickReply(ctx: Context, action: android.app.Notification.Action, text: String) {
        val inputs = action.remoteInputs ?: throw CmdError("no_quick_reply", "通知的回复按钮没有输入框")
        val intent = android.content.Intent()
        val bundle = android.os.Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        android.app.RemoteInput.addResultsToIntent(inputs, intent, bundle)
        try {
            action.actionIntent.send(ctx, 0, intent)
        } catch (e: android.app.PendingIntent.CanceledException) {
            throw CmdError("intent_canceled", "那条通知已失效，回复按钮不能用了")
        }
    }

    /** 群里显示的文件名来自服务器；去掉路径符号和控制字符，防止写到共享目录外面。 */
    private fun safeFileName(raw: String): String {
        val s = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.')
        if (s.isEmpty()) throw CmdError("bad_filename", "文件名为空")
        return s.take(120)
    }

    /** 分享过的文件留 7 天（企业微信可能稍后才读取），再久就删，文件不在手机上长期留存。 */
    private fun cleanOldFiles(dir: java.io.File) {
        val cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    /** Remove leftover staged items owned by SpareDroid before writing a clean filename. */
    private fun pruneStagedMedia(ctx: Context, kind: String) {
        if (android.os.Build.VERSION.SDK_INT < 29) return
        val isImage = kind == "image"
        val collection = if (isImage) {
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val relPrefix = if (isImage) "Pictures/SpareDroid%" else "Download/SpareDroid%"
        runCatching {
            ctx.contentResolver.delete(
                collection,
                "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(relPrefix),
            )
        }
    }

    /** Stage downloaded bytes into MediaStore (Pictures/SpareDroid or Download/SpareDroid) for WeChat's picker. */
    private fun stageIntoMediaStore(
        ctx: Context,
        kind: String,
        displayName: String,
        mime: String,
        sourceFile: java.io.File,
    ): android.net.Uri {
        val resolver = ctx.contentResolver
        val isImage = kind == "image"
        val collection = if (isImage) {
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            android.provider.MediaStore.Files.getContentUri("external")
        }
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val rel = if (isImage) "Pictures/SpareDroid" else "Download/SpareDroid"
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(collection, values)
            ?: throw CmdError("stage_failed", "无法将附件写入系统媒体库")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw CmdError("stage_failed", "打开媒体库输出流失败")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val done = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            }
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun run(ctx: Context, cmd: JSONObject, blocked: Boolean) {
        val id = cmd.optString("id")
        val type = cmd.optString("type")
        val args = cmd.optJSONObject("args") ?: JSONObject()
        val privateShare = type == "share_file" &&
            (args.optString("package") == PrivateShare.WECHAT ||
             args.optString("path").startsWith("media-files/"))
        val result = JSONObject().put("command_id", id).put("type", type)
        Status.lastCommand = "$type $id"
        busy = true
        var touchedUi = false
        val svc = BotAccessibilityService.instance
        svc?.notifyCommandBusy()

        try {
            if (blocked || OwnerCapture.active || OwnerLane.local.active) {
                result.put("ok", false).put("error", "local_identity_check")
                return
            }
            // 过期指令不执行：手机离线两小时后补发一句"收到"，比不发更糟。
            val expiresAt = args.optLong("expires_at", 0L)
            if (expiresAt > 0 && System.currentTimeMillis() > expiresAt) {
                throw CmdError("expired", "指令已过期，未执行")
            }
            val cfg = Config(ctx)
            Features.require(cfg, Features.forCommand(type, args))

            val expectedGroup: Boolean? = if (args.has("is_group") && !args.isNull("is_group")) {
                args.getBoolean("is_group")
            } else null
            val allowSearch = args.optBoolean("allow_search", false)

            val voiceIsGroup = args.optBoolean("is_group", false)
            if (type == "prepare_voice_chat") {
                VoiceChatPrepare.validateCommandArgs(
                    chat = args.optString("chat"),
                    app = args.optString("app"),
                    isGroup = voiceIsGroup,
                )
            }

            // 通知快捷回复：用通知上的「回复」按钮直接发，不开屏、不开应用、不需要无障碍。
            // 服务器默认先试它（prefer_quick），通知上没有回复按钮再退回界面操作。
            if (type == "quick_reply" || (type == "send_text" && args.optBoolean("prefer_quick") && "quick_reply" in cfg.features)) {
                val chat = args.getString("chat")
                val text = args.getString("text")
                if (text.isBlank()) throw CmdError("empty_text", "要发送的内容为空")
                // 服务器给了应用包名就只找那个应用里的会话（WhatsApp 和企业微信里可能有同名的会话）
                val entry = ChatRegistry.get(chat, args.optString("app").ifEmpty { null }, expectedGroup)
                if (entry?.reply != null) {
                    quickReply(ctx, entry.reply, text)
                    result.put("chat", chat).put("method", "quick_reply").put("ok", true)
                    return
                }
                if (type == "quick_reply") throw CmdError("no_quick_reply", "「$chat」最近的通知上没有回复按钮")
            }

            if (svc == null) throw CmdError("a11y_off", "无障碍服务没开，无法操作手机界面")

            // 要动界面的指令：先确保屏幕亮着（黑屏时读得到界面、但填不了字）
            if (type in setOf("send_text", "reply_quote", "share_file", "send_media", "snapshot", "capture_media", "prepare_voice_chat", "run") && "wake_screen" in cfg.features) {
                result.put("woke_screen", svc.wakeScreen())
            }

            when (type) {
                "send_text" -> {
                    val chat = args.getString("chat")
                    val text = args.getString("text")
                    if (text.isBlank()) throw CmdError("empty_text", "要发送的内容为空")
                    if (text.length > 4000) throw CmdError("text_too_long", "内容超过 4000 字")
                    touchedUi = true
                    val winId = svc.openChat(chat, args.optString("app"), expectedGroup, allowSearch)
                    svc.sendText(
                        text,
                        args.optString("send_label", "发送"),
                        expectedChat = chat,
                        expectedGroup = expectedGroup,
                        expectedWindowId = winId,
                    )
                    result.put("chat", chat).put("method", "ui")
                }
                "reply_quote" -> {
                    // 引用原消息回复；找不到原消息时（默认）退回普通发送（回复内容应自带足够上下文，不引用也看得懂）
                    val chat = args.getString("chat")
                    val text = args.getString("text")
                    val key = args.getString("quote_key")
                    if (text.isBlank()) throw CmdError("empty_text", "要发送的内容为空")
                    touchedUi = true
                    val winId = svc.openChat(chat, args.optString("app"), expectedGroup)
                    val why = svc.quoteMessage(key, args.optInt("max_pages", 5), args.optString("quote_label", "引用"))
                    result.put("chat", chat)
                    result.put("quoted", why == null)
                    if (why != null) {
                        result.put("quote_failed", why)
                        if (!args.optBoolean("fallback_plain", true)) throw CmdError("quote_failed", why)
                    }
                    svc.sendText(
                        text,
                        args.optString("send_label", "发送"),
                        expectedChat = chat,
                        expectedGroup = expectedGroup,
                        expectedWindowId = winId,
                    )
                }
                "share_file" -> {
                    // 下载服务器上的文件（如 PDF），分享到指定会话；caption 作为留言一起发
                    val chat = args.getString("chat")
                    val path = args.getString("path") // 相对 endpoint，如 "files/ab12cd"
                    val name = safeFileName(args.getString("filename"))
                    val pkg = args.optString("package", WEWORK_PACKAGE)
                    val endpoint = cfg.endpoint
                    fun checkPrivateRoute() {
                        if (privateShare) Features.require(cfg, Features.forCommand(type, args))
                        if (privateShare && (pkg !in cfg.apps || endpoint != cfg.endpoint ||
                            !PrivateShare.notices.matches(chat, System.currentTimeMillis()) ||
                            !PrivateShare.authorized(cfg.mediaOwner, chat, pkg, path, id,
                                args.optString("sha256"), endpoint, expiresAt, System.currentTimeMillis()))) {
                            throw CmdError("invalid_private_route", "附件私聊未授权或已过期")
                        }
                    }
                    checkPrivateRoute()
                    if (privateShare && !PrivateShare.reserve(ctx.filesDir, id)) {
                        throw CmdError("already_reserved", "附件处理结果待核对，禁止重发")
                    }
                    val dir = FileShareProvider.shareDir(ctx)
                    cleanOldFiles(dir)
                    // Keep each granted URI stable even if a later send uses the same name.
                    val localName = if (args.has("sha256") && id.matches(Regex("[0-9a-f]{32}"))) {
                        val display = if (name.toByteArray().size <= 215) name
                            else "wechat." + name.substringAfterLast('.')
                        "${id}_$display"
                    } else name
                    val file = java.io.File(dir, localName)
                    if (privateShare) {
                        checkPrivateRoute()
                        Http.download("$endpoint/$path", cfg.token, file,
                            PrivateShare.MAX_BYTES.toLong(), privateShare = true)
                    } else {
                        Http.download("$endpoint/${path.trimStart('/')}", cfg.token, file)
                    }
                    if (args.has("sha256")) {
                        val hash = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
                        if (hash != args.getString("sha256")) {
                            file.delete()
                            throw CmdError("hash_mismatch", "附件校验失败，未分享")
                        }
                    }
                    if (privateShare) {
                        checkPrivateRoute()
                    } else result.put("chat", chat).put("filename", name).put("size", file.length())
                    touchedUi = true
                    val detail = svc.shareFile(file, chat, args.optString("caption").ifBlank { null },
                                               args.optString("package", WEWORK_PACKAGE),
                                               args.optString("send_label", "发送"), ::checkPrivateRoute)
                    if (privateShare) {
                        result.put("delivery_stage", "manual_confirmation_unverified")
                    } else result.put("share", detail)
                }
                "send_media" -> {
                    val spec = try {
                        SendMediaContract.validate(
                            chat = args.getString("chat"),
                            kind = args.getString("kind"),
                            path = args.getString("path"),
                            filename = args.getString("filename"),
                            sha256 = args.getString("sha256"),
                            caption = args.optString("caption"),
                            expiresAtMs = expiresAt,
                        )
                    } catch (e: IllegalArgumentException) {
                        throw CmdError("invalid_send_media", e.message ?: "invalid_send_media")
                    }
                    if (!SendMediaContract.claim(ctx.filesDir, id)) {
                        throw CmdError("already_claimed", "该附件发送指令已登记处理，禁止重发")
                    }
                    val tmpDir = java.io.File(ctx.cacheDir, "send_media_tmp").apply { mkdirs() }
                    val localFile = java.io.File(tmpDir, "${id}_${spec.filename}")
                    var stagedUri: android.net.Uri? = null
                    try {
                        Http.download(
                            "${cfg.endpoint}/${spec.path}",
                            cfg.token,
                            localFile,
                            SendMediaContract.MAX_BYTES.toLong(),
                        )
                        val actualSha = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(localFile.readBytes()).joinToString("") { "%02x".format(it) }
                        if (actualSha != spec.sha256) {
                            throw CmdError("hash_mismatch", "下载附件 SHA-256 不一致，已中止发送")
                        }
                        val displayName = SendMediaContract.stagedDisplayName(id, spec.filename)
                        val mime = AttachmentTypes.mimeOf(spec.filename)
                        pruneStagedMedia(ctx, spec.kind)
                        stagedUri = stageIntoMediaStore(ctx, spec.kind, displayName, mime, localFile)
                        Thread.sleep(600)

                        touchedUi = true
                        val winId = svc.openChat(spec.chat, args.optString("app"), expectedGroup, allowSearch)
                        svc.sendChatMedia(
                            expectedChat = spec.chat,
                            expectedGroup = expectedGroup,
                            expectedWindowId = winId,
                            kind = spec.kind,
                            stagedDisplayName = displayName,
                            sendLabel = args.optString("send_label", "发送"),
                        )
                        if (spec.caption.isNotBlank()) {
                            svc.sendText(
                                spec.caption,
                                args.optString("send_label", "发送"),
                                expectedChat = spec.chat,
                                expectedGroup = expectedGroup,
                                expectedWindowId = winId,
                            )
                        }
                        result.put("chat", spec.chat)
                        result.put("kind", spec.kind)
                        result.put("filename", spec.filename)
                        result.put("method", "in_chat_send_media")
                    } finally {
                        stagedUri?.let { uri -> runCatching { ctx.contentResolver.delete(uri, null, null) } }
                        runCatching { localFile.delete() }
                    }
                }
                "snapshot" -> {
                    val chat = args.getString("chat")
                    touchedUi = true
                    val winId = svc.openChat(chat, args.optString("app"), expectedGroup, allowSearch)
                    // 等消息列表渲染完并自然停留片刻，避免闪进闪退
                    Thread.sleep(ThreadLocalRandom.current().nextLong(900, 1_801))
                    result.put("chat", chat)
                    result.put("screen", svc.readScreen())
                    if ("media_context" in cfg.features) {
                        val merged = org.json.JSONArray()
                        if (args.optBoolean("capture_images", false)) {
                            val imgs = svc.captureChatImages(
                                expectedChat = chat,
                                expectedGroup = expectedGroup,
                                expectedWindowId = winId,
                                maxImages = args.optInt("max_images", 2),
                            )
                            for (i in 0 until imgs.length()) if (merged.length() < 3) merged.put(imgs.get(i))
                        }
                        if (args.optBoolean("capture_documents", false) && merged.length() < 3) {
                            val docs = svc.captureChatDocuments(
                                expectedChat = chat,
                                expectedGroup = expectedGroup,
                                expectedWindowId = winId,
                                maxDocuments = (3 - merged.length()).coerceAtMost(args.optInt("max_documents", 2)),
                            )
                            for (i in 0 until docs.length()) if (merged.length() < 3) merged.put(docs.get(i))
                        }
                        if (merged.length() > 0) result.put("media_items", merged)
                    }
                }
                "capture_media" -> {
                    val chat = args.getString("chat")
                    touchedUi = true
                    val winId = svc.openChat(chat, args.optString("app"), expectedGroup)
                    Thread.sleep(ThreadLocalRandom.current().nextLong(700, 1_301))
                    val merged = org.json.JSONArray()
                    if (args.optBoolean("capture_images", true)) {
                        val imgs = svc.captureChatImages(
                            expectedChat = chat,
                            expectedGroup = expectedGroup,
                            expectedWindowId = winId,
                            maxImages = args.optInt("max_images", 2),
                        )
                        for (i in 0 until imgs.length()) if (merged.length() < 3) merged.put(imgs.get(i))
                    }
                    if (args.optBoolean("capture_documents", false) && merged.length() < 3) {
                        val docs = svc.captureChatDocuments(
                            expectedChat = chat,
                            expectedGroup = expectedGroup,
                            expectedWindowId = winId,
                            maxDocuments = (3 - merged.length()).coerceAtMost(args.optInt("max_documents", 2)),
                        )
                        for (i in 0 until docs.length()) if (merged.length() < 3) merged.put(docs.get(i))
                    }
                    result.put("chat", chat)
                    result.put("media_items", merged)
                }
                "prepare_voice_chat" -> {
                    val chat = args.optString("chat").trim()
                    val app = args.optString("app").trim().ifEmpty { PrivateShare.WECHAT }
                    VoiceChatPrepare.validateCommandArgs(
                        chat = chat,
                        app = app,
                        isGroup = voiceIsGroup,
                    )
                    touchedUi = true
                    val receipt = svc.prepareVoiceChat(
                        chat = chat,
                        app = app,
                        allowSearch = args.optBoolean("allow_search", true),
                        isGroup = voiceIsGroup,
                    )
                    val keys = receipt.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        result.put(k, receipt.get(k))
                    }
                }
                "dump" -> result.put("dump", svc.dumpTree())
                "home" -> svc.goHome()
                // 多步操作：按顺序做完一串通用动作（见 step），任何一步失败就停。
                // 一次指令做完，省掉每步 3 秒的轮询往返。return_home 默认 false —— 要回桌面就加一步 home。
                "run" -> {
                    val steps = args.getJSONArray("steps")
                    if (steps.length() > 40) throw CmdError("too_many_steps", "一次最多 40 步")
                    for (i in 0 until steps.length()) {
                        val s = steps.getJSONObject(i)
                        try {
                            Features.require(cfg, Features.forStep(s.optString("do")))
                            step(svc, s, result)
                        } catch (e: CmdError) {
                            result.put("failed_step", i)
                            throw e
                        }
                    }
                    result.put("package", svc.foregroundPackage())
                }
                else -> throw CmdError("unknown_command", "不认识的指令类型：$type")
            }
            result.put("ok", true)
        } catch (e: CmdError) {
            result.put("ok", false).put("error", e.code).put("message", if (privateShare) "private_share_failed" else e.message)
            if (type == "prepare_voice_chat") {
                val diag = runCatching {
                    svc?.voiceDiagSummary(args.optString("chat"), expectedGroup = args.optBoolean("is_group", false)) ?: "svc=null"
                }.getOrDefault("diag_err")
                result.put("diag", diag)
                runCatching {
                    android.util.Log.i(
                        "SpareDroidVoice",
                        "command prepare_voice_chat failed code=${e.code} diag=$diag ${svc?.voiceWindowDiagnostics() ?: "svc=null"}"
                    )
                }
            }
            // 失败时顺手带上当前界面，服务器那边能看出卡在哪
            if (!privateShare) {
                runCatching { svc?.readScreen() }.getOrNull()?.let { result.put("screen_on_error", it) }
                if (e.code == "staged_file_not_found") {
                    runCatching { svc?.dumpTree() }.getOrNull()?.let { result.put("dump", it) }
                }
            }
        } catch (e: Throwable) {
            result.put("ok", false).put("error", "exception").put("message", if (privateShare) "private_share_failed" else e.toString())
            if (type == "prepare_voice_chat") {
                val diag = runCatching {
                    svc?.voiceDiagSummary(args.optString("chat"), expectedGroup = args.optBoolean("is_group", false)) ?: "svc=null"
                }.getOrDefault("diag_err")
                result.put("diag", diag)
                runCatching {
                    android.util.Log.i(
                        "SpareDroidVoice",
                        "command prepare_voice_chat exception=${e.javaClass.simpleName} diag=$diag ${svc?.voiceWindowDiagnostics() ?: "svc=null"}"
                    )
                }
            }
        } finally {
            // 操作完离开当前会话：停在某个会话里时，那个会话的新消息不会再弹通知，就漏了。
            // 先按返回退到聊天列表停留片刻再切后台，比直接秒回桌面更接近真人操作习惯。
            // prepare_voice_chat 成功时默认停留在已核验的私聊语音窗（return_home=false），
            // 任何失败分支（包括 local_identity_check 等早期失败）一律退回主屏/待命页。
            val explicitReturnHome: Boolean? = if (args.has("return_home") && !args.isNull("return_home")) {
                runCatching { args.getBoolean("return_home") }.getOrNull()
            } else null
            if (VoiceChatPrepare.shouldReturnHome(
                    commandType = type,
                    touchedUi = touchedUi,
                    succeeded = result.optBoolean("ok"),
                    explicitReturnHome = explicitReturnHome,
                )
            ) {
                runCatching {
                    if (result.optBoolean("ok") && type in setOf("send_text", "reply_quote", "send_media", "snapshot", "capture_media")) {
                        svc?.back()
                        Thread.sleep(ThreadLocalRandom.current().nextLong(1_400, 2_801))
                    } else if (!result.optBoolean("ok") && type == "send_media") {
                        // Dismiss file/gallery picker overlays so subsequent commands start cleanly.
                        svc?.back()
                        Thread.sleep(400)
                        svc?.back()
                        Thread.sleep(400)
                    }
                    // 前台待命开着就回自己的页面（防止被系统当成闲置后台杀掉），否则照旧回桌面
                    if (Config(ctx).standby) svc?.backToStandby() else svc?.goHome()
                    Thread.sleep(500)
                }
            }
            runCatching { svc?.releaseScreen() } // 放手，之后按系统设置自己熄屏
            runCatching { svc?.notifyCommandFinished() }
            busy = false
            EventQueue.get(ctx).enqueue("command_result", result, Config(ctx).deviceId)
        }
    }
}
