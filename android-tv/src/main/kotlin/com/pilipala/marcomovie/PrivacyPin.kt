// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.security.MessageDigest
import java.util.regex.Pattern
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** API 23-compatible salted PIN derivation; plaintext PINs are never persisted. */
internal object PrivacyPin {
    private val RX_PIN4: Pattern = Pattern.compile("[0-9]{4}")
    const val ITERATIONS = 120000

    @JvmStatic
    @Throws(Exception::class)
    fun derive(pin: String?, salt: ByteArray): ByteArray {
        if (pin == null || !RX_PIN4.matcher(pin).matches() || salt.size != 16) {
            throw IllegalArgumentException("请输入 4 位数字密码")
        }
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun matches(pin: String?, salt: ByteArray, expected: ByteArray): Boolean =
        MessageDigest.isEqual(derive(pin, salt), expected)
}
