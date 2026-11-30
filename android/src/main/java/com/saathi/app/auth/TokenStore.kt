package com.saathi.app.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.saathi.protocol.ProtocolJson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the signed-in session is kept; [TokenStore] in the app, an in-memory fake in tests. */
interface SessionStore {
    fun save(session: AuthSession)
    fun load(): AuthSession?
    fun clear()
}

/**
 * Keeps the [AuthSession] on disk, encrypted with AES-256-GCM under a non-exportable Android Keystore key.
 * A copied app-data folder (backup, rooted read) therefore holds no usable tokens.
 */
class TokenStore(context: Context) : SessionStore {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun save(session: AuthSession) {
        val plain = ProtocolJson.encodeToString(AuthSession.serializer(), session).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(plain)
        prefs.edit().putString(KEY_SESSION, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    /** The stored session, or null if there is none or it can no longer be decrypted (e.g. key reset). */
    override fun load(): AuthSession? {
        val stored = prefs.getString(KEY_SESSION, null) ?: return null
        return try {
            val sealed = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            }
            val plain = cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            ProtocolJson.decodeFromString(AuthSession.serializer(), String(plain, Charsets.UTF_8))
        } catch (_: Exception) {
            clear() // unreadable: behave as logged out rather than crash
            null
        }
    }

    override fun clear() {
        prefs.edit().remove(KEY_SESSION).apply()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    private companion object {
        const val PREFS = "saathi_auth"
        const val KEY_SESSION = "session_v1"
        const val KEY_ALIAS = "saathi_auth_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
