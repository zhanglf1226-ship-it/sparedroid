package io.github.tonieeie.sparedroid

import android.app.Application
import android.content.Context

/** Isolated package. No provisioning, uploader thread, or background commands. */
class LocalOnly : Application(), FixedTrial {
    private val trial by lazy { FixedInput(this) }
    private var verified = false
    override fun armOnce() = trial.arm()
    override fun matchNotice(body: CharSequence?) = trial.once.notice(body)
    override fun verifyInbound(root: android.view.accessibility.AccessibilityNodeInfo) = trial.first(root)
    override fun stage(root: android.view.accessibility.AccessibilityNodeInfo) = trial.stage(root, verified)
    override fun clickOnce(root: android.view.accessibility.AccessibilityNodeInfo) = trial.click(root)
    override fun discard() { verified = false; trial.once.clear() }

    override val agentCheck = true
    private var challenge: ReceiptChallenge? = null
    private val request get() = java.io.File(cacheDir, "check-request")
    private val response get() = java.io.File(cacheDir, "check-response")

    override fun beginCheck() {
        clearCheck()
        verified = false
        val current = ReceiptChallenge(agent = true)
        challenge = current
        val tmp = java.io.File(cacheDir, "check-tmp")
        tmp.writeText(current.nonce + "\n")
        check(tmp.renameTo(request))
    }

    override fun readCheck(): Boolean {
        if (!response.exists()) return false
        check(response.length() in 1L..192L)
        check(checkNotNull(challenge).accept(response.readText().removeSuffix("\n")))
        clearCheck()
        verified = true
        return true
    }

    override fun clearCheck() {
        challenge = null
        request.delete()
        response.delete()
    }

    override fun onCreate() {
        super.onCreate()
        clearCheck()
        PrivateShare.initialize(noBackupFilesDir)
        Config(this).apps = setOf(PrivateShare.WECHAT)
    }
}

object BuildConfig { const val VERSION_NAME = "22-local" }
object Uploader {
    fun start(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit
    fun wake() = Unit
}
object KeepAliveService {
    const val running = false
    fun ensureRunning(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit
}
