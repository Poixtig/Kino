// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import java.security.InvalidAlgorithmParameterException
import java.security.Key
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.security.spec.AlgorithmParameterSpec
import java.util.Arrays
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.NoSuchPaddingException
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SecureStorageChecks {
    private var checks = 0

    private fun check(ok: Boolean, label: String) {
        if (!ok) {
            throw AssertionError("FAILED: $label")
        }
        checks++
        println("PASS $label")
    }

    /**
     * Simulates AndroidKeyStore AES/GCM Cipher where randomizedEncryptionRequired=true: caller-
     * provided IV / AlgorithmParameterSpec in ENCRYPT_MODE throws
     * InvalidAlgorithmParameterException, while init(ENCRYPT_MODE, key) generates a random 12-byte
     * IV retrievable via getIV().
     */
    private class StrictKeyStoreCipher @Throws(NoSuchAlgorithmException::class, NoSuchPaddingException::class) constructor() :
        SecureStorage.CipherAdapter {
        private val delegate: Cipher = Cipher.getInstance(SecureStorage.AES_GCM_NO_PADDING)

        @Throws(Exception::class)
        override fun init(opmode: Int, key: Key) {
            delegate.init(opmode, key)
        }

        @Throws(Exception::class)
        override fun init(opmode: Int, key: Key, params: AlgorithmParameterSpec) {
            if (opmode == Cipher.ENCRYPT_MODE) {
                throw InvalidAlgorithmParameterException(
                    "Caller-provided IV not permitted by AndroidKeyStore",
                )
            }
            delegate.init(opmode, key, params)
        }

        override fun getIV(): ByteArray? = delegate.iv

        @Throws(Exception::class)
        override fun doFinal(input: ByteArray): ByteArray = delegate.doFinal(input)
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any>()
        var failCommit = false

        @Synchronized
        override fun getAll(): MutableMap<String, *> = HashMap(map)

        @Synchronized
        override fun getString(key: String?, defValue: String?): String? {
            val v = if (key != null) map[key] else null
            return if (v is String) v else defValue
        }

        @Synchronized
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            val v = if (key != null) map[key] else null
            return if (v is Set<*>) HashSet(v as Set<String>) else defValues
        }

        @Synchronized
        override fun getInt(key: String?, defValue: Int): Int {
            val v = if (key != null) map[key] else null
            return if (v is Int) v else defValue
        }

        @Synchronized
        override fun getLong(key: String?, defValue: Long): Long {
            val v = if (key != null) map[key] else null
            return if (v is Long) v else defValue
        }

        @Synchronized
        override fun getFloat(key: String?, defValue: Float): Float {
            val v = if (key != null) map[key] else null
            return if (v is Float) v else defValue
        }

        @Synchronized
        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            val v = if (key != null) map[key] else null
            return if (v is Boolean) v else defValue
        }

        @Synchronized
        override fun contains(key: String?): Boolean = key != null && map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private val staged = HashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) {
                    staged[key] = value
                    removals.remove(key)
                }
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                if (key != null) {
                    staged[key] = if (values == null) null else HashSet(values)
                    removals.remove(key)
                }
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) {
                    staged[key] = value
                    removals.remove(key)
                }
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) {
                    staged[key] = value
                    removals.remove(key)
                }
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) {
                    staged[key] = value
                    removals.remove(key)
                }
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) {
                    staged[key] = value
                    removals.remove(key)
                }
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) {
                    removals.add(key)
                    staged.remove(key)
                }
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                staged.clear()
                removals.clear()
                return this
            }

            override fun commit(): Boolean {
                synchronized(this@InMemoryPrefs) {
                    if (failCommit) {
                        return false
                    }
                    applyLocked()
                    return true
                }
            }

            override fun apply() {
                synchronized(this@InMemoryPrefs) {
                    if (!failCommit) {
                        applyLocked()
                    }
                }
            }

            private fun applyLocked() {
                if (clearAll) {
                    map.clear()
                }
                for (k in removals) {
                    map.remove(k)
                }
                for ((k, v) in staged) {
                    if (v == null) {
                        map.remove(k)
                    } else {
                        map[k] = v
                    }
                }
            }
        }
    }

    private class FakeContext : Context() {
        private val files = HashMap<String, InMemoryPrefs>()

        override fun getApplicationContext(): Context = this

        @Synchronized
        override fun getSharedPreferences(name: String?, mode: Int): InMemoryPrefs {
            val key = name ?: ""
            var p = files[key]
            if (p == null) {
                p = InMemoryPrefs()
                files[key] = p
            }
            return p
        }
    }

    @Throws(NoSuchAlgorithmException::class)
    private fun generateJvmAesKey(): SecretKey {
        val kg = KeyGenerator.getInstance("AES")
        kg.init(256)
        return kg.generateKey()
    }

    @JvmStatic
    @Throws(Exception::class)
    fun main(args: Array<String>) {
        testBase64Parity()
        testStrictKeyStoreCipherRejectsCallerIvAndRoundtrips()
        testEncryptionFailurePreservesPlaintextAndLogs()
        testCommitFalsePreservesPlaintextAndLogs()
        testKeyStoreUnavailableFallsBackToPlaintextWithMarker()
        testInvalidatedAndUnrecoverableKeysDeleteAliasAndPrompt()
        println("ALL PASS ($checks checks)")
    }

    private fun testBase64Parity() {
        val rng = SecureRandom()
        for (len in 0..96) {
            val raw = ByteArray(len)
            rng.nextBytes(raw)
            val expected = Base64.getEncoder().encodeToString(raw)
            val actual = SecureStorage.encodeBase64(raw)
            if (expected != actual) {
                throw AssertionError("Base64 encode mismatch at len=$len")
            }
            val decoded = SecureStorage.decodeBase64(actual)
            if (!Arrays.equals(raw, decoded)) {
                throw AssertionError("Base64 decode mismatch at len=$len")
            }
        }
        check(true, "Base64 encode/decode matches RFC 4648 across byte lengths 0..96")
    }

    @Throws(Exception::class)
    private fun testStrictKeyStoreCipherRejectsCallerIvAndRoundtrips() {
        val key = generateJvmAesKey()

        // 1. Verify StrictKeyStoreCipher actually rejects caller-provided IV in ENCRYPT_MODE
        val probe: SecureStorage.CipherAdapter = StrictKeyStoreCipher()
        var callerIvRejected = false
        try {
            probe.init(
                Cipher.ENCRYPT_MODE,
                key,
                GCMParameterSpec(SecureStorage.GCM_TAG_LENGTH, ByteArray(12)),
            )
        } catch (_: InvalidAlgorithmParameterException) {
            callerIvRejected = true
        }
        check(callerIvRejected, "StrictKeyStoreCipher rejects caller-provided IV in ENCRYPT_MODE")

        // 2. Inject StrictKeyStoreCipher into SecureStorage and verify migration + roundtrip
        SecureStorage.setBackendForTest(
            object : SecureStorage.CryptoBackend {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() {}
                @Throws(Exception::class)
                override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
            },
        )

        val ctx = FakeContext()
        val legacy = ctx.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        val secure = ctx.getSharedPreferences(SecureStorage.PREF_FILE, Context.MODE_PRIVATE)
        legacy.edit().putString(Prefs.WEBDAV_PASS, "jianguoyun_app_secret_123").commit()

        val migrated = SecureStorage.getWebdavPass(ctx)
        check(
            "jianguoyun_app_secret_123" == migrated,
            "Migration reads legacy WebDAV password under StrictKeyStoreCipher",
        )
        check(
            !legacy.contains(Prefs.WEBDAV_PASS),
            "Legacy plaintext pref removed after encrypted commit() succeeds",
        )
        val enc1 = secure.getString(SecureStorage.KEY_WEBDAV_PASS_ENC, "") ?: ""
        check(
            enc1.isNotEmpty() && !enc1.contains("jianguoyun_app_secret_123"),
            "Encrypted WebDAV password stored in secure prefs",
        )
        check(
            "jianguoyun_app_secret_123" == SecureStorage.getWebdavPass(ctx),
            "Subsequent getWebdavPass decrypts using GCMParameterSpec",
        )

        SecureStorage.setWebdavPass(ctx, "same_secret_for_iv_check")
        val ctA = secure.getString(SecureStorage.KEY_WEBDAV_PASS_ENC, "") ?: ""
        SecureStorage.setWebdavPass(ctx, "same_secret_for_iv_check")
        val ctB = secure.getString(SecureStorage.KEY_WEBDAV_PASS_ENC, "") ?: ""
        check(
            ctA.isNotEmpty() && ctB.isNotEmpty() && ctA != ctB,
            "Each encryption uses a fresh Cipher-generated IV",
        )
        check(
            "same_secret_for_iv_check" == SecureStorage.getWebdavPass(ctx),
            "Updated password decrypts cleanly",
        )
    }

    @Throws(Exception::class)
    private fun testEncryptionFailurePreservesPlaintextAndLogs() {
        val key = generateJvmAesKey()
        SecureStorage.setBackendForTest(
            object : SecureStorage.CryptoBackend {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() {}
                @Throws(Exception::class)
                override fun createCipher(): SecureStorage.CipherAdapter {
                    throw InvalidAlgorithmParameterException("Simulated caller-provided IV rejection")
                }
            },
        )

        val ctx = FakeContext()
        val legacy = ctx.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        legacy.edit().putString(Prefs.WEBDAV_PASS, "must_survive_cipher_failure").commit()

        AppLog.clear()
        val duringMigration = SecureStorage.getWebdavPass(ctx)
        check(
            "must_survive_cipher_failure" == duringMigration,
            "getWebdavPass still returns legacy password when encryption fails",
        )
        check(
            "must_survive_cipher_failure" == legacy.getString(Prefs.WEBDAV_PASS, ""),
            "Plaintext pref is preserved when migration encryption fails",
        )
        check(
            AppLog.dump().contains("W/SecureStorage"),
            "AppLog records warning when migration encryption fails",
        )

        AppLog.clear()
        SecureStorage.setWebdavPass(ctx, "new_pass_that_fails_to_encrypt")
        check(
            "new_pass_that_fails_to_encrypt" == legacy.getString(Prefs.WEBDAV_PASS, ""),
            "setWebdavPass writes new password to legacy plaintext pref when encryption fails",
        )
        check(
            "new_pass_that_fails_to_encrypt" == SecureStorage.getWebdavPass(ctx),
            "getWebdavPass returns new fallback plaintext password after encryption failure",
        )
        check(
            AppLog.dump().contains("W/SecureStorage"),
            "AppLog records warning when setWebdavPass encryption fails",
        )
    }

    @Throws(Exception::class)
    private fun testCommitFalsePreservesPlaintextAndLogs() {
        val key = generateJvmAesKey()
        SecureStorage.setBackendForTest(
            object : SecureStorage.CryptoBackend {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() {}
                @Throws(Exception::class)
                override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
            },
        )

        val ctx = FakeContext()
        val legacy = ctx.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        val secure = ctx.getSharedPreferences(SecureStorage.PREF_FILE, Context.MODE_PRIVATE)
        legacy.edit().putString(Prefs.WEBDAV_PASS, "must_survive_commit_false").commit()
        secure.failCommit = true

        AppLog.clear()
        val valRead = SecureStorage.getWebdavPass(ctx)
        check(
            "must_survive_commit_false" == valRead,
            "getWebdavPass returns legacy password when securePrefs.commit() returns false",
        )
        check(
            "must_survive_commit_false" == legacy.getString(Prefs.WEBDAV_PASS, ""),
            "Plaintext pref preserved when securePrefs.commit() returns false during migration",
        )
        check(
            AppLog.dump().contains("commit() returned false"),
            "AppLog records commit() failure during migration",
        )

        AppLog.clear()
        SecureStorage.setWebdavPass(ctx, "unsaved_pass")
        check(
            "must_survive_commit_false" == legacy.getString(Prefs.WEBDAV_PASS, ""),
            "Plaintext pref preserved when securePrefs.commit() returns false in setWebdavPass",
        )

        // Once commit() succeeds again, migration completes and deletes legacy plaintext
        secure.failCommit = false
        check(
            "must_survive_commit_false" == SecureStorage.getWebdavPass(ctx),
            "Migration succeeds once commit() recovers",
        )
        check(
            !legacy.contains(Prefs.WEBDAV_PASS),
            "Legacy plaintext removed once commit() returns true",
        )
    }

    @Throws(Exception::class)
    private fun testKeyStoreUnavailableFallsBackToPlaintextWithMarker() {
        val nowHolder = longArrayOf(1_000_000L)
        SecureStorage.setClockForTest { nowHolder[0] }
        try {
            SecureStorage.setBackendForTest(null)

            val ctx = FakeContext()
            val legacy = ctx.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            val secure = ctx.getSharedPreferences(SecureStorage.PREF_FILE, Context.MODE_PRIVATE)
            secure.edit().putBoolean(SecureStorage.KEY_KEYSTORE_UNAVAILABLE, true).commit()
            legacy.edit().putString(Prefs.WEBDAV_PASS, "legacy_tv_box_pass").commit()

            AppLog.clear()
            val readBack = SecureStorage.getWebdavPass(ctx)
            check(
                "legacy_tv_box_pass" == readBack,
                "When AndroidKeyStore is unavailable, legacy plaintext password remains readable",
            )
            check(
                SecureStorage.isKeyStoreUnavailableMarked(ctx) &&
                    !secure.contains(SecureStorage.KEY_KEYSTORE_UNAVAILABLE),
                "KeyStore unavailable marker is in-memory retryable and cleans up legacy permanent pref",
            )
            check(
                !secure.contains(SecureStorage.KEY_WEBDAV_PASS_ENC),
                "No hardcoded constant fallback key is used when KeyStore is unavailable",
            )
            check(
                "legacy_tv_box_pass" == legacy.getString(Prefs.WEBDAV_PASS, ""),
                "Plaintext password remains in legacy prefs when KeyStore is unavailable",
            )
            check(
                AppLog.dump().contains("AndroidKeyStore unavailable"),
                "AppLog warns when AndroidKeyStore is unavailable",
            )

            SecureStorage.setWebdavPass(ctx, "updated_plaintext_fallback_pass")
            check(
                "updated_plaintext_fallback_pass" == SecureStorage.getWebdavPass(ctx),
                "setWebdavPass continues using legacy plaintext storage when KeyStore is unavailable",
            )

            // TTL expiry allows retrying KeyStore
            nowHolder[0] += SecureStorage.KEYSTORE_UNAVAILABLE_TTL_MS + 1L
            check(
                !SecureStorage.isKeyStoreUnavailableMarked(ctx),
                "KeyStore unavailable marker expires after TTL so KeyStore can be retried",
            )

            // Degraded mode MUST still attempt decrypt whenever webdav_pass_enc exists
            val validKey = generateJvmAesKey()
            val failProviderMissing = AtomicBoolean(false)
            SecureStorage.setBackendForTest(
                object : SecureStorage.CryptoBackend {
                    @Throws(Exception::class)
                    override fun getOrCreateKey(): SecretKey {
                        if (failProviderMissing.get()) {
                            throw KeyStoreException("Hardware keystore missing")
                        }
                        return validKey
                    }

                    override fun deleteKey() {}

                    @Throws(Exception::class)
                    override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
                },
            )
            val ctxEnc = FakeContext()
            SecureStorage.setWebdavPass(ctxEnc, "encrypted_secret_not_masked")
            failProviderMissing.set(true)
            val otherCtx = FakeContext()
            SecureStorage.setWebdavPass(otherCtx, "triggers_degraded_marker")
            check(
                SecureStorage.isKeyStoreUnavailableMarked(ctxEnc),
                "Missing provider sets retryable degraded marker",
            )
            failProviderMissing.set(false)
            check(
                "encrypted_secret_not_masked" == SecureStorage.getWebdavPass(ctxEnc),
                "Degraded mode still attempts decrypt when webdav_pass_enc exists",
            )

            // Transient KeyStore failure (e.g. daemon not ready at boot) must NOT mark unavailable
            val daemonNotReady = AtomicBoolean(true)
            SecureStorage.setBackendForTest(
                object : SecureStorage.CryptoBackend {
                    @Throws(Exception::class)
                    override fun getOrCreateKey(): SecretKey {
                        if (daemonNotReady.get()) {
                            throw KeyStoreException("Keystore daemon not ready")
                        }
                        return validKey
                    }

                    override fun deleteKey() {}

                    @Throws(Exception::class)
                    override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
                },
            )
            check(
                "" == SecureStorage.getWebdavPass(ctxEnc),
                "Transient KeyStore daemon error fails cleanly without crashing",
            )
            check(
                !SecureStorage.isKeyStoreUnavailableMarked(ctxEnc),
                "Transient non-provider KeyStore error does NOT mark KeyStore unavailable",
            )
            daemonNotReady.set(false)
            check(
                "encrypted_secret_not_masked" == SecureStorage.getWebdavPass(ctxEnc),
                "Subsequent call immediately decrypts once transient KeyStore failure clears",
            )

            // Explicit missing-provider KeyStoreException marks unavailable and falls back to plaintext
            failProviderMissing.set(true)
            SecureStorage.setBackendForTest(
                object : SecureStorage.CryptoBackend {
                    @Throws(Exception::class)
                    override fun getOrCreateKey(): SecretKey {
                        throw KeyStoreException("Hardware keystore missing")
                    }

                    override fun deleteKey() {}

                    @Throws(Exception::class)
                    override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
                },
            )
            val ctx2 = FakeContext()
            SecureStorage.setWebdavPass(ctx2, "fresh_user_no_keystore")
            check(
                "fresh_user_no_keystore" == SecureStorage.getWebdavPass(ctx2) &&
                    SecureStorage.isKeyStoreUnavailableMarked(ctx2),
                "New password on device without KeyStore falls back to plaintext with retryable marker",
            )
        } finally {
            SecureStorage.setClockForTest(null)
            SecureStorage.setBackendForTest(null)
        }
    }

    @Throws(Exception::class)
    private fun testInvalidatedAndUnrecoverableKeysDeleteAliasAndPrompt() {
        val throwInvalidated = AtomicBoolean(false)
        val throwUnrecoverable = AtomicBoolean(false)
        val deleteAliasCount = AtomicInteger(0)
        val currentKey = arrayOf<SecretKey?>(generateJvmAesKey())
        val prompts = Collections.synchronizedList(ArrayList<String>())

        SecureStorage.setPromptListenerForTest { _, message -> prompts.add(message) }
        try {
            SecureStorage.setBackendForTest(
                object : SecureStorage.CryptoBackend {
                    @Throws(Exception::class)
                    override fun getOrCreateKey(): SecretKey {
                        if (throwUnrecoverable.get()) {
                            throw UnrecoverableKeyException("Key blob corrupted")
                        }
                        if (currentKey[0] == null) {
                            currentKey[0] = generateJvmAesKey()
                        }
                        return currentKey[0]!!
                    }

                    override fun deleteKey() {
                        deleteAliasCount.incrementAndGet()
                        currentKey[0] = null
                    }

                    @Throws(Exception::class)
                    override fun createCipher(): SecureStorage.CipherAdapter {
                        if (throwInvalidated.get()) {
                            throw KeyPermanentlyInvalidatedException("Lock screen credentials changed")
                        }
                        return StrictKeyStoreCipher()
                    }
                },
            )

            val ctx = FakeContext()
            SecureStorage.setWebdavPass(ctx, "initial_valid_secret")
            check(
                "initial_valid_secret" == SecureStorage.getWebdavPass(ctx),
                "Initial password encrypted and decrypted before key invalidation",
            )

            // Case A: KeyPermanentlyInvalidatedException
            throwInvalidated.set(true)
            prompts.clear()
            val afterInvalidation = SecureStorage.getWebdavPass(ctx)
            check(
                "" == afterInvalidation,
                "Invalidated key returns empty string instead of crashing",
            )
            check(
                deleteAliasCount.get() == 1,
                "KeyPermanentlyInvalidatedException deletes the KeyStore alias",
            )
            check(
                prompts.size == 1 && SecureStorage.REENTER_PASSWORD_MESSAGE == prompts[0],
                "KeyPermanentlyInvalidatedException notifies user to re-enter password",
            )
            check(
                SecureStorage.consumeReenterPasswordRequired(ctx),
                "consumeReenterPasswordRequired returns true after key invalidation",
            )
            check(
                !SecureStorage.consumeReenterPasswordRequired(ctx),
                "consumeReenterPasswordRequired clears flag after consumption",
            )

            // Recover by entering a new password (generates fresh key under alias)
            throwInvalidated.set(false)
            SecureStorage.setWebdavPass(ctx, "reentered_secret_after_invalidation")
            check(
                "reentered_secret_after_invalidation" == SecureStorage.getWebdavPass(ctx),
                "Re-entering password after alias deletion generates fresh key and succeeds",
            )

            // Case B: UnrecoverableKeyException
            throwUnrecoverable.set(true)
            prompts.clear()
            val afterUnrecoverable = SecureStorage.getWebdavPass(ctx)
            check(
                "" == afterUnrecoverable,
                "UnrecoverableKeyException returns empty string safely",
            )
            check(
                deleteAliasCount.get() == 2,
                "UnrecoverableKeyException deletes the KeyStore alias",
            )
            check(
                prompts.size == 1 &&
                    SecureStorage.REENTER_PASSWORD_MESSAGE == prompts[0] &&
                    SecureStorage.consumeReenterPasswordRequired(ctx),
                "UnrecoverableKeyException prompts user to re-enter password",
            )

            // Case C (9b): setWebdavPass encounters invalidated key on first encrypt, deletes
            // alias and retries once with a new key
            val failOnceInSet = AtomicBoolean(true)
            throwUnrecoverable.set(false)
            SecureStorage.setBackendForTest(
                object : SecureStorage.CryptoBackend {
                    @Throws(Exception::class)
                    override fun getOrCreateKey(): SecretKey {
                        if (failOnceInSet.getAndSet(false)) {
                            throw UnrecoverableKeyException("Stale alias during save")
                        }
                        if (currentKey[0] == null) {
                            currentKey[0] = generateJvmAesKey()
                        }
                        return currentKey[0]!!
                    }

                    override fun deleteKey() {
                        deleteAliasCount.incrementAndGet()
                        currentKey[0] = null
                    }

                    @Throws(Exception::class)
                    override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
                },
            )
            val beforeDeleteCount = deleteAliasCount.get()
            SecureStorage.setWebdavPass(ctx, "retried_with_fresh_key_in_one_save")
            check(
                deleteAliasCount.get() == beforeDeleteCount + 1,
                "setWebdavPass deletes invalidated alias before retrying encryption",
            )
            check(
                "retried_with_fresh_key_in_one_save" == SecureStorage.getWebdavPass(ctx),
                "setWebdavPass succeeds in one call after deleting invalidated alias and regenerating key",
            )

            // Case D (9c): DEFAULT_PROMPT_LISTENER logs warning instead of showing duplicate Toast
            SecureStorage.setPromptListenerForTest(null)
            val alwaysInvalid = AtomicBoolean(true)
            SecureStorage.setBackendForTest(
                object : SecureStorage.CryptoBackend {
                    @Throws(Exception::class)
                    override fun getOrCreateKey(): SecretKey {
                        if (alwaysInvalid.get()) {
                            throw KeyPermanentlyInvalidatedException("Invalidated")
                        }
                        return generateJvmAesKey()
                    }

                    override fun deleteKey() {
                        deleteAliasCount.incrementAndGet()
                    }

                    @Throws(Exception::class)
                    override fun createCipher(): SecureStorage.CipherAdapter = StrictKeyStoreCipher()
                },
            )
            alwaysInvalid.set(false)
            val ctxDefaultPrompt = FakeContext()
            SecureStorage.setWebdavPass(ctxDefaultPrompt, "before_default_prompt_check")
            alwaysInvalid.set(true)
            AppLog.clear()
            check(
                "" == SecureStorage.getWebdavPass(ctxDefaultPrompt),
                "Invalidated key with default listener returns empty string",
            )
            check(
                AppLog.dump().contains("re-authentication required") &&
                    SecureStorage.consumeReenterPasswordRequired(ctxDefaultPrompt),
                "Default prompt listener logs once and sets single re-auth flag for CloudSyncDialog",
            )
        } finally {
            SecureStorage.setPromptListenerForTest(null)
            SecureStorage.setBackendForTest(null)
        }
    }
}
