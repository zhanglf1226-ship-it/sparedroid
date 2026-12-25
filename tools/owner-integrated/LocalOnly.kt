package io.github.tonieeie.sparedroid

import android.app.Application
import android.content.Context

/** Isolated package. No provisioning, uploader thread, or background commands. */
class LocalOnly : Application() {
    override fun onCreate() {
        super.onCreate()
        PrivateShare.initialize(noBackupFilesDir)
        Config(this).apps = setOf(PrivateShare.WECHAT)
    }
}

object BuildConfig { const val VERSION_NAME = "19-local" }
object Uploader {
    fun start(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit
    fun wake() = Unit
}
object KeepAliveService {
    const val running = false
    fun ensureRunning(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit
}
