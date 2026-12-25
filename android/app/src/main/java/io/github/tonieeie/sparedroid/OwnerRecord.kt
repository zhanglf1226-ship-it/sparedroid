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
internal class OwnerRecord(context: Context) {
    private val file = File(context.noBackupFilesDir, "owner-v1")
    private val alias = "sparedroid.owner.v1"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun empty() = !file.exists() && !store.containsAlias(alias)

    private fun tag(id: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(store.getKey(alias, null) as SecretKey)
        doFinal("wechat-owner-v1\u0000$id".toByteArray())
    }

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
