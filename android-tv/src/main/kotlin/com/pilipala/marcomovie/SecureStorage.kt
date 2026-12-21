// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.NoSuchProviderException
import java.security.UnrecoverableKeyException
import java.security.spec.AlgorithmParameterSpec
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SecureStorage {
    private const val TAG: String = "SecureStorage"
    private const val KEYSTORE_PROVIDER: String = "AndroidKeyStore"
    const val KEY_ALIAS: String = "movie_webdav_credential_key"
    const val PREF_FILE: String = "movie_secure_credentials"
    const val KEY_WEBDAV_PASS_ENC: String = "webdav_pass_enc"
    const val KEY_KEYSTORE_UNAVAILABLE: String = "keystore_unavailable"
    const val KEY_REAUTH_REQUIRED: String = "webdav_pass_reauth_required"
    const val REENTER_PASSWORD_MESSAGE: String = "系统安全密钥已失效，请重新输入 WebDAV 密码"
    const val AES_GCM_NO_PADDING: String = "AES/GCM/NoPadding"
    const val GCM_TAG_LENGTH: Int = 128
    const val GCM_IV_LENGTH: Int = 12
    const val KEYSTORE_UNAVAILABLE_TTL_MS: Long = 5L * 60L * 1000L

    private val B64_CHARS: CharArray =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()
    private val B64_INV: IntArray = IntArray(128) { -1 }.apply {
        for (i in B64_CHARS.indices) {
            this[B64_CHARS[i].code] = i
        }
    }

    interface CipherAdapter {
        @Throws(Exception::class)
        fun init(opmode: Int, key: Key)

        @Throws(Exception::class)
        fun init(opmode: Int, key: Key, params: AlgorithmParameterSpec)

        fun getIV(): ByteArray?

        @Throws(Exception::class)
        fun doFinal(input: ByteArray): ByteArray
    }

    interface CryptoBackend {
        @Throws(Exception::class)
        fun getOrCreateKey(): SecretKey

        @Throws(Exception::class)
        fun deleteKey()

        @Throws(Exception::class)
        fun createCipher(): CipherAdapter
    }

    fun interface PromptListener {
        fun onReenterPasswordRequired(context: Context?, message: String)
    }

    fun interface Clock {
        fun nowMs(): Long
    }

    class KeyStoreUnavailableException(cause: Throwable?) :
        GeneralSecurityException("AndroidKeyStore is unavailable", cause)

    private val DEFAULT_BACKEND: CryptoBackend = object : CryptoBackend {
        @Throws(Exception::class)
        override fun getOrCreateKey(): SecretKey {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
            ks.load(null)
            if (ks.containsAlias(KEY_ALIAS)) {
                val existing = ks.getKey(KEY_ALIAS, null)
                if (existing is SecretKey) {
                    return existing
                }
                throw UnrecoverableKeyException("KeyStore entry is not a SecretKey: $KEY_ALIAS")
            }
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            kg.init(spec)
            return kg.generateKey()
        }

        @Throws(Exception::class)
        override fun deleteKey() {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
            ks.load(null)
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        }

        @Throws(Exception::class)
        override fun createCipher(): CipherAdapter {
            val cipher = Cipher.getInstance(AES_GCM_NO_PADDING)
            return object : CipherAdapter {
                @Throws(Exception::class)
                override fun init(opmode: Int, key: Key) {
                    cipher.init(opmode, key)
                }

                @Throws(Exception::class)
                override fun init(opmode: Int, key: Key, params: AlgorithmParameterSpec) {
                    cipher.init(opmode, key, params)
                }

                override fun getIV(): ByteArray? = cipher.iv

                @Throws(Exception::class)
                override fun doFinal(input: ByteArray): ByteArray = cipher.doFinal(input)
            }
        }
    }

    private val DEFAULT_PROMPT_LISTENER: PromptListener =
        PromptListener { _, message ->
            AppLog.w(TAG, "WebDAV credential re-authentication required: $message", null)
        }

    @Volatile
    private var backendOverride: CryptoBackend? = null

    @Volatile
    private var promptListenerOverride: PromptListener? = null

    @Volatile
    private var clockOverride: Clock? = null

    @Volatile
    private var keystoreUnavailableUntilMs: Long = 0L

    @Volatile
    private var passwordReentryRequired: Boolean = false

    @JvmStatic
    fun setBackendForTest(backend: CryptoBackend?) {
        backendOverride = backend
        keystoreUnavailableUntilMs = 0L
        passwordReentryRequired = false
    }

    @JvmStatic
    fun setPromptListenerForTest(listener: PromptListener?) {
        promptListenerOverride = listener
    }

    @JvmStatic
    fun setClockForTest(clock: Clock?) {
        clockOverride = clock
    }

    private fun nowMs(): Long = clockOverride?.nowMs() ?: System.currentTimeMillis()

    private fun activeBackend(): CryptoBackend = backendOverride ?: DEFAULT_BACKEND

    private fun activePromptListener(): PromptListener =
        promptListenerOverride ?: DEFAULT_PROMPT_LISTENER

    @JvmStatic
    fun isKeyStoreUnavailableMarked(context: Context?): Boolean {
        if (context != null) {
            val securePrefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            if (securePrefs.contains(KEY_KEYSTORE_UNAVAILABLE)) {
                if (!securePrefs.edit().remove(KEY_KEYSTORE_UNAVAILABLE).commit()) {
                    AppLog.w(TAG, "Failed to clear legacy keystore_unavailable marker")
                }
            }
        }
        val until = keystoreUnavailableUntilMs
        if (until <= 0L) return false
        if (nowMs() >= until) {
            keystoreUnavailableUntilMs = 0L
            return false
        }
        return true
    }

    @JvmStatic
    @Synchronized
    fun consumeReenterPasswordRequired(context: Context?): Boolean {
        val mem = passwordReentryRequired
        passwordReentryRequired = false
        var persisted = false
        if (context != null) {
            val securePrefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            persisted = securePrefs.getBoolean(KEY_REAUTH_REQUIRED, false)
            if (persisted) {
                if (!securePrefs.edit().remove(KEY_REAUTH_REQUIRED).commit()) {
                    AppLog.w(TAG, "Failed to clear password re-entry flag")
                }
            }
        }
        return mem || persisted
    }

    @Synchronized
    @Throws(Exception::class)
    private fun obtainKey(): SecretKey {
        try {
            val key = activeBackend().getOrCreateKey()
            keystoreUnavailableUntilMs = 0L
            return key
        } catch (t: Throwable) {
            if (isKeyInvalidatedOrUnrecoverable(t)) {
                if (t is Exception) throw t
                throw GeneralSecurityException("Key invalidated or unrecoverable", t)
            }
            if (isProviderMissing(t)) {
                throw KeyStoreUnavailableException(t)
            }
            if (t is Exception) throw t
            throw GeneralSecurityException("Transient KeyStore failure", t)
        }
    }

    @JvmStatic
    fun isProviderMissing(t: Throwable?): Boolean {
        var cur = t
        while (cur != null) {
            if (cur is NoSuchProviderException) {
                return true
            }
            if (cur is KeyStoreException || cur is NoSuchAlgorithmException) {
                val rawMsg = cur.message
                if (rawMsg != null) {
                    val msg = rawMsg.lowercase(Locale.ROOT)
                    if (msg.contains("no such provider") ||
                        msg.contains("not found") ||
                        msg.contains("not available") ||
                        (msg.contains("provider") &&
                            (msg.contains("missing") || msg.contains("unavailable"))) ||
                        (msg.contains("keystore") && msg.contains("missing"))
                    ) {
                        return true
                    }
                }
            }
            cur = cur.cause
        }
        return false
    }

    @JvmStatic
    fun isKeyInvalidatedOrUnrecoverable(t: Throwable?): Boolean {
        var cur = t
        while (cur != null) {
            if (cur is UnrecoverableKeyException ||
                cur is KeyPermanentlyInvalidatedException ||
                "android.security.keystore.KeyPermanentlyInvalidatedException" ==
                    cur.javaClass.name
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun markKeyStoreUnavailable(securePrefs: SharedPreferences?, cause: Throwable?) {
        keystoreUnavailableUntilMs = nowMs() + KEYSTORE_UNAVAILABLE_TTL_MS
        AppLog.w(
            TAG,
            "AndroidKeyStore unavailable (retryable TTL); continuing with legacy plaintext storage",
            cause,
        )
        if (securePrefs != null && securePrefs.contains(KEY_KEYSTORE_UNAVAILABLE)) {
            if (!securePrefs.edit().remove(KEY_KEYSTORE_UNAVAILABLE).commit()) {
                AppLog.w(TAG, "Failed to clear legacy keystore_unavailable marker")
            }
        }
    }

    private fun savePlaintextFallback(
        legacyPrefs: SharedPreferences,
        securePrefs: SharedPreferences?,
        pass: String,
    ) {
        if (!legacyPrefs.edit().putString(Prefs.WEBDAV_PASS, pass).commit()) {
            AppLog.w(TAG, "Failed to commit plaintext WebDAV password in fallback mode")
        }
        if (securePrefs != null &&
            (securePrefs.contains(KEY_WEBDAV_PASS_ENC) ||
                securePrefs.contains(KEY_REAUTH_REQUIRED) ||
                securePrefs.contains(KEY_KEYSTORE_UNAVAILABLE))
        ) {
            val cleared =
                securePrefs
                    .edit()
                    .remove(KEY_WEBDAV_PASS_ENC)
                    .remove(KEY_REAUTH_REQUIRED)
                    .remove(KEY_KEYSTORE_UNAVAILABLE)
                    .commit()
            if (!cleared) {
                AppLog.w(TAG, "Failed to clear stale encrypted WebDAV password after fallback")
            }
        }
        passwordReentryRequired = false
    }

    private fun handleInvalidatedKey(
        context: Context?,
        securePrefs: SharedPreferences?,
        cause: Throwable?,
    ) {
        AppLog.w(
            TAG,
            "KeyStore key invalidated or unrecoverable; deleting alias $KEY_ALIAS",
            cause,
        )
        try {
            activeBackend().deleteKey()
        } catch (deleteErr: Throwable) {
            AppLog.w(TAG, "Failed to delete invalidated KeyStore alias $KEY_ALIAS", deleteErr)
        }
        passwordReentryRequired = true
        if (securePrefs != null) {
            val ok =
                securePrefs
                    .edit()
                    .remove(KEY_WEBDAV_PASS_ENC)
                    .putBoolean(KEY_REAUTH_REQUIRED, true)
                    .commit()
            if (!ok) {
                AppLog.w(TAG, "Failed to commit key-invalidation cleanup to secure prefs")
            }
        }
        activePromptListener().onReenterPasswordRequired(context, REENTER_PASSWORD_MESSAGE)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun encrypt(plainText: String?): String {
        if (plainText.isNullOrEmpty()) return ""
        val key = obtainKey()
        val cipher = activeBackend().createCipher()
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.getIV()
        if (iv == null || iv.size != GCM_IV_LENGTH) {
            throw GeneralSecurityException(
                "Invalid GCM IV from Cipher.getIV(): length=${iv?.size ?: -1}",
            )
        }
        val cipherText = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + cipherText.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)
        return encodeBase64(combined)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun decrypt(base64Payload: String?): String {
        if (base64Payload.isNullOrEmpty()) return ""
        val combined = decodeBase64(base64Payload)
        if (combined.size < GCM_IV_LENGTH + (GCM_TAG_LENGTH / 8)) {
            throw GeneralSecurityException("Encrypted WebDAV credential payload too short")
        }
        val iv = ByteArray(GCM_IV_LENGTH)
        System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH)
        val cipherText = ByteArray(combined.size - GCM_IV_LENGTH)
        System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherText.size)

        val key = obtainKey()
        val cipher = activeBackend().createCipher()
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        val plain = cipher.doFinal(cipherText)
        return String(plain, StandardCharsets.UTF_8)
    }

    @JvmStatic
    @Synchronized
    fun getWebdavPass(context: Context?): String {
        if (context == null) return ""
        val legacyPrefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        val securePrefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

        val degraded = isKeyStoreUnavailableMarked(context)
        val enc = securePrefs.getString(KEY_WEBDAV_PASS_ENC, "")
        val hasEnc = !enc.isNullOrEmpty()

        if (degraded && !hasEnc) {
            return legacyPrefs.getString(Prefs.WEBDAV_PASS, "") ?: ""
        }

        if (!degraded && legacyPrefs.contains(Prefs.WEBDAV_PASS)) {
            val legacyPass = legacyPrefs.getString(Prefs.WEBDAV_PASS, "")
            if (legacyPass.isNullOrEmpty()) {
                if (securePrefs.edit().remove(KEY_WEBDAV_PASS_ENC).commit()) {
                    if (!legacyPrefs.edit().remove(Prefs.WEBDAV_PASS).commit()) {
                        AppLog.w(TAG, "Failed to remove empty legacy WebDAV password")
                    }
                } else {
                    AppLog.w(TAG, "Failed to clear encrypted WebDAV password for empty legacy key")
                }
                return ""
            }
            try {
                val migratedEnc = encrypt(legacyPass)
                val committed =
                    securePrefs
                        .edit()
                        .putString(KEY_WEBDAV_PASS_ENC, migratedEnc)
                        .remove(KEY_KEYSTORE_UNAVAILABLE)
                        .remove(KEY_REAUTH_REQUIRED)
                        .commit()
                if (committed) {
                    passwordReentryRequired = false
                    keystoreUnavailableUntilMs = 0L
                    if (!legacyPrefs.edit().remove(Prefs.WEBDAV_PASS).commit()) {
                        AppLog.w(
                            TAG,
                            "Committed encrypted WebDAV password, but failed to remove legacy plaintext",
                        )
                    }
                } else {
                    AppLog.w(
                        TAG,
                        "commit() returned false while migrating WebDAV password; keeping plaintext",
                    )
                }
            } catch (e: KeyStoreUnavailableException) {
                markKeyStoreUnavailable(securePrefs, e)
            } catch (t: Throwable) {
                if (isKeyInvalidatedOrUnrecoverable(t)) {
                    handleInvalidatedKey(context, securePrefs, t)
                } else {
                    AppLog.w(
                        TAG,
                        "Failed to migrate WebDAV password to SecureStorage; keeping plaintext",
                        t,
                    )
                }
            }
            return legacyPass
        }

        if (hasEnc) {
            try {
                val decrypted = decrypt(enc)
                keystoreUnavailableUntilMs = 0L
                return decrypted
            } catch (e: KeyStoreUnavailableException) {
                markKeyStoreUnavailable(securePrefs, e)
            } catch (t: Throwable) {
                if (isKeyInvalidatedOrUnrecoverable(t)) {
                    handleInvalidatedKey(context, securePrefs, t)
                } else {
                    AppLog.w(TAG, "Failed to decrypt WebDAV password", t)
                }
            }
        }

        if (legacyPrefs.contains(Prefs.WEBDAV_PASS)) {
            return legacyPrefs.getString(Prefs.WEBDAV_PASS, "") ?: ""
        }
        return ""
    }

    @JvmStatic
    @Synchronized
    fun setWebdavPass(context: Context?, pass: String?) {
        if (context == null) return
        val legacyPrefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        val securePrefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

        if (pass.isNullOrEmpty()) {
            clearWebdavPass(context)
            return
        }

        if (isKeyStoreUnavailableMarked(context)) {
            savePlaintextFallback(legacyPrefs, securePrefs, pass)
            return
        }

        var enc: String? = null
        var encryptError: Throwable? = null
        try {
            enc = encrypt(pass)
        } catch (e: KeyStoreUnavailableException) {
            markKeyStoreUnavailable(securePrefs, e)
            savePlaintextFallback(legacyPrefs, securePrefs, pass)
            return
        } catch (t: Throwable) {
            if (isKeyInvalidatedOrUnrecoverable(t)) {
                AppLog.w(
                    TAG,
                    "KeyStore key invalidated during setWebdavPass; deleting alias $KEY_ALIAS and retrying with a fresh key",
                    t,
                )
                try {
                    activeBackend().deleteKey()
                    enc = encrypt(pass)
                } catch (retryErr: Throwable) {
                    encryptError = retryErr
                }
            } else {
                encryptError = t
            }
        }

        if (encryptError != null || enc == null) {
            if (encryptError is KeyStoreUnavailableException) {
                markKeyStoreUnavailable(securePrefs, encryptError)
            } else {
                AppLog.w(
                    TAG,
                    "Failed to encrypt WebDAV password; writing to legacy plaintext pref",
                    encryptError,
                )
            }
            savePlaintextFallback(legacyPrefs, securePrefs, pass)
            return
        }

        val committed =
            securePrefs
                .edit()
                .putString(KEY_WEBDAV_PASS_ENC, enc)
                .remove(KEY_KEYSTORE_UNAVAILABLE)
                .remove(KEY_REAUTH_REQUIRED)
                .commit()
        if (committed) {
            passwordReentryRequired = false
            keystoreUnavailableUntilMs = 0L
            if (legacyPrefs.contains(Prefs.WEBDAV_PASS)) {
                if (!legacyPrefs.edit().remove(Prefs.WEBDAV_PASS).commit()) {
                    AppLog.w(
                        TAG,
                        "Committed encrypted WebDAV password, but failed to delete legacy plaintext",
                    )
                }
            }
        } else {
            AppLog.w(
                TAG,
                "commit() returned false while saving WebDAV password; keeping existing plaintext",
            )
        }
    }

    @JvmStatic
    @Synchronized
    fun clearWebdavPass(context: Context?) {
        if (context == null) return
        val legacyPrefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        val securePrefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (!securePrefs.edit().remove(KEY_WEBDAV_PASS_ENC).remove(KEY_REAUTH_REQUIRED).commit()) {
            AppLog.w(TAG, "Failed to commit removal of encrypted WebDAV password")
        }
        if (!legacyPrefs.edit().remove(Prefs.WEBDAV_PASS).commit()) {
            AppLog.w(TAG, "Failed to commit removal of legacy plaintext WebDAV password")
        }
        passwordReentryRequired = false
    }

    @JvmStatic
    fun encodeBase64(data: ByteArray?): String {
        if (data == null || data.isEmpty()) return ""
        val out = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i + 2 < data.size) {
            val n =
                ((data[i++].toInt() and 0xff) shl 16) or
                    ((data[i++].toInt() and 0xff) shl 8) or
                    (data[i++].toInt() and 0xff)
            out.append(B64_CHARS[(n ushr 18) and 0x3f])
            out.append(B64_CHARS[(n ushr 12) and 0x3f])
            out.append(B64_CHARS[(n ushr 6) and 0x3f])
            out.append(B64_CHARS[n and 0x3f])
        }
        val rem = data.size - i
        if (rem == 1) {
            val n = (data[i].toInt() and 0xff) shl 16
            out.append(B64_CHARS[(n ushr 18) and 0x3f])
            out.append(B64_CHARS[(n ushr 12) and 0x3f])
            out.append("==")
        } else if (rem == 2) {
            val n = ((data[i].toInt() and 0xff) shl 16) or ((data[i + 1].toInt() and 0xff) shl 8)
            out.append(B64_CHARS[(n ushr 18) and 0x3f])
            out.append(B64_CHARS[(n ushr 12) and 0x3f])
            out.append(B64_CHARS[(n ushr 6) and 0x3f])
            out.append('=')
        }
        return out.toString()
    }

    @JvmStatic
    fun decodeBase64(input: String?): ByteArray {
        if (input == null) throw IllegalArgumentException("Base64 input is null")
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return ByteArray(0)
        if ((trimmed.length and 3) != 0) {
            throw IllegalArgumentException("Invalid Base64 length: ${trimmed.length}")
        }
        val pad = when {
            trimmed.endsWith("==") -> 2
            trimmed.endsWith("=") -> 1
            else -> 0
        }
        val outLen = (trimmed.length / 4) * 3 - pad
        val out = ByteArray(outLen)
        var outIdx = 0
        var i = 0
        while (i < trimmed.length) {
            val c0 = b64Val(trimmed[i])
            val c1 = b64Val(trimmed[i + 1])
            val ch2 = trimmed[i + 2]
            val ch3 = trimmed[i + 3]
            val lastBlock = (i + 4 == trimmed.length)
            val c2 = if (lastBlock && ch2 == '=') 0 else b64Val(ch2)
            val c3 = if (lastBlock && ch3 == '=') 0 else b64Val(ch3)
            if (lastBlock && ch2 == '=' && ch3 != '=') {
                throw IllegalArgumentException("Malformed Base64 padding")
            }
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outIdx++] = ((triple ushr 16) and 0xff).toByte()
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 8) and 0xff).toByte()
            if (outIdx < outLen) out[outIdx++] = (triple and 0xff).toByte()
            i += 4
        }
        return out
    }

    private fun b64Val(c: Char): Int {
        val code = c.code
        if (code >= 128 || B64_INV[code] < 0) {
            throw IllegalArgumentException("Invalid Base64 character: $c")
        }
        return B64_INV[code]
    }
}
