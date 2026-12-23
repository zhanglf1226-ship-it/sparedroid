package io.github.tonieeie.sparedroid

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.UUID

/** One user-selected stream. Never grant it sender identity or execute its contents. */
class ReceiveAttachmentActivity : Activity() {
    private val limit = 8 * 1024 * 1024
    private var uploadId: String? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("upload", uploadId)
    }

    private fun done(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        finish()
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val cfg = Config(this)
        if (!cfg.isConfigured || "receive_files" !in cfg.features || "com.tencent.mm" !in cfg.apps) {
            return done("请先配置个人微信并在设置中开启「接收手动分享」")
        }
        val endpoint = cfg.endpoint
        val server = Uri.parse(endpoint)
        if (server.scheme != "https" || server.host.isNullOrBlank() || server.userInfo != null ||
            server.query != null || server.fragment != null) return done("请配置 HTTPS 服务器")
        val stream = runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()
        val ext = listOf("jpg", "png", "doc", "docx", "pdf").firstOrNull {
            FileShareProvider.mimeOf(it) == intent.type
        }
        if (intent.action != Intent.ACTION_SEND || stream == null || ext == null ||
            stream.scheme != "content" || stream.authority.isNullOrBlank() ||
            stream.authority?.substringAfterLast('@') == FileShareProvider.AUTHORITY ||
            (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0 ||
            (intent.clipData?.itemCount ?: 0) > 1
        ) return done("请选择一个 JPEG、PNG、PDF 或 Word 文件并允许读取")
        val id = state?.getString("upload") ?: UUID.randomUUID().toString()
        uploadId = id
        AlertDialog.Builder(this)
            .setTitle("保存到私有附件箱？")
            .setMessage("上传一个 ${ext.uppercase()} 文件到 ${server.host}，最大 8 MB。不会自动转发或交给 AI。")
            .setNegativeButton("取消") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .setPositiveButton("确认上传") { _, _ ->
                Toast.makeText(this, "正在上传，请稍候", Toast.LENGTH_SHORT).show()
                Thread({
                    val ok = runCatching {
                        val bytes = ByteArrayOutputStream()
                        requireNotNull(contentResolver.openInputStream(stream)).use { input ->
                            val buf = ByteArray(32768)
                            while (true) {
                                val count = input.read(buf)
                                if (count < 0) break
                                require(count > 0 && bytes.size() + count <= limit)
                                bytes.write(buf, 0, count)
                            }
                        }
                        require(bytes.size() > 0 && cfg.endpoint == endpoint &&
                            "receive_files" in cfg.features && "com.tencent.mm" in cfg.apps)
                        Http.uploadAttachment(endpoint, cfg.token, id, ext, bytes.toByteArray())
                    }.isSuccess
                    runOnUiThread { done(if (ok) "附件已保存" else "未确认保存，请核对附件箱和文件格式") }
                }, "attachment-upload").start()
            }.show().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }
}
