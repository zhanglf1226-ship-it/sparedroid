package io.github.tonieeie.sparedroid

import android.app.Application
import android.content.Context

/** Isolated package. No provisioning, uploader thread, or background commands. */
class LocalOnly : Application(), TrialReceipt {
    override val agentCheck = true
    private var challenge: ReceiptChallenge? = null
    private val request get() = java.io.File(cacheDir, "check-request")
    private val response get() = java.io.File(cacheDir, "check-response")

    override fun beginCheck() {
        clearCheck()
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

object BuildConfig { const val VERSION_NAME = "21-local" }
object Uploader {
    fun start(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit
    fun wake() = Unit
}
object KeepAliveService {
    const val running = false
    fun ensureRunning(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit
}
