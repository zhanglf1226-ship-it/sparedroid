package io.github.tonieeie.sparedroid

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Single local slot. Missing key, interrupted initialization or damage never permits replacement. */
internal class OwnerRecord(private val context: Context) {
    private val file = File(context.noBackupFilesDir, "owner-v1")
    private val alias = "sparedroid.owner.v1"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun empty() = !file.exists() && !store.containsAlias(alias)

    private fun tag(id: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(store.getKey(alias, null) as SecretKey)
        doFinal("wechat-owner-v1\u0000$id".toByteArray())
    }

    private val hint = File(context.noBackupFilesDir, "qa-title-v1")
    private fun boot() = android.provider.Settings.Global.getInt(
        context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)

    fun clearHint() { if (hint.exists()) check(hint.delete()) }

    fun storeHint(name: String): Boolean = runCatching {
        clearHint()
        val start = android.os.SystemClock.elapsedRealtime()
        val boot = boot()
        check(boot >= 0 && name.isNotBlank() && file.length() == 32L)
        val data = java.nio.ByteBuffer.allocate(44).putLong(start).putInt(boot)
            .put(tag("qa-title-v1\u0000$boot\u0000$start\u0000$name")).array()
        FileOutputStream(hint).use { it.write(data); it.fd.sync() }
        check(hintValid(name))
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ hintValid() }, 600000L)
        true
    }.getOrDefault(false)

    fun hintValid(name: String? = null): Boolean = runCatching {
        check(file.length() == 32L && hint.length() == 44L)
        val data = java.nio.ByteBuffer.wrap(hint.readBytes())
        val start = data.long
        val boot = data.int
        if (!freshHint(start, android.os.SystemClock.elapsedRealtime(), boot, boot())) {
            clearHint()
            return false
        }
        name == null || name.isNotBlank() && MessageDigest.isEqual(
            ByteArray(32).also { data.get(it) }, tag("qa-title-v1\u0000$boot\u0000$start\u0000$name"))
    }.getOrDefault(false)

    fun matches(id: String) = runCatching {
        file.length() == 32L && MessageDigest.isEqual(file.readBytes(), tag(id))
    }.getOrDefault(false)

    fun enroll(id: String) = synchronized(OwnerRecord::class.java) {
        check(empty() && file.createNewFile())
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
            generateKey()
        }
        FileOutputStream(file).use { it.write(tag(id)); it.fd.sync() }
        check(matches(id))
    }
}
