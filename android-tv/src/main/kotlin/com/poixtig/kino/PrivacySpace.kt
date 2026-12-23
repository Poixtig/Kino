/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.widget.EditText
import android.widget.LinearLayout
import java.security.SecureRandom
import java.util.concurrent.RejectedExecutionException
import java.util.regex.Pattern

/** Separate private configuration namespace; unlock state exists only in this process. */
internal object PrivacySpace {
    private val RX_PIN4 = Pattern.compile("[0-9]{4}")

    @JvmField
    @Volatile
    var active: Boolean = false

    private var dialogOpen: Boolean = false
    private var pendingDialog: android.app.Dialog? = null
    private var pendingOwner: MainActivity? = null

    @JvmStatic
    fun cancelPrompt(owner: MainActivity?) {
        val pending = pendingDialog
        if (pending != null && pendingOwner === owner) pending.dismiss()
    }

    @JvmStatic
    fun openTv(a: MainActivity) {
        if (!a.foreground || a.switchingPrivacy || a.isFinishing || dialogOpen) return
        if (a.privateMode) switchSpace(a, false) else prompt(a)
    }

    private fun prompt(a: MainActivity) {
        val tvContext =
            if (a.isTvDevice()) TvSearchContext(a.config, a.privateMode, a.engineEpoch) else null
        val lock = a.getSharedPreferences("private-lock", Context.MODE_PRIVATE)
        val retryAtElapsed = lock.getLong("retry_at_elapsed", 0L)
        if (retryAtElapsed > 0L) {
            val remainingMs = retryAtElapsed - android.os.SystemClock.elapsedRealtime()
            if (remainingMs in 1L..30_000L) {
                a.toast("尝试次数较多，请稍后再输入密码")
                return
            }
            lock.edit().remove("retry_at_elapsed").remove("retry_at").apply()
        }
        val setup = !lock.contains("hash")
        if (a.isTvDevice()) {
            dialogOpen = true
            pendingOwner = a
            var composeDlg: android.app.Dialog? = null
            composeDlg = com.poixtig.kino.compose.KinoComposeSystemToolModals.showPrivacyPin(
                a = a,
                setup = setup,
                onDismiss = {
                    dialogOpen = false
                    if (pendingDialog === composeDlg) {
                        pendingDialog = null
                        pendingOwner = null
                    }
                },
                onPinSubmitted = { value, confirmValue, onResult ->
                    if (tvContext != null && !tvContext.matches(a.config, a.privateMode, a.engineEpoch)) {
                        onResult(false, "上下文已变更")
                        composeDlg?.dismiss()
                        return@showPrivacyPin
                    }
                    if (System.currentTimeMillis() < lock.getLong("retry_at", 0L)) {
                        onResult(false, "尝试次数较多，请稍后再输入密码")
                        return@showPrivacyPin
                    }
                    if (!RX_PIN4.matcher(value).matches() || (setup && value != confirmValue)) {
                        onResult(false, if (setup) "请输入两次相同的 4 位数字密码" else "请输入 4 位数字密码")
                        return@showPrivacyPin
                    }
                    try {
                        a.worker.execute {
                            try {
                                val salt: ByteArray
                                val hash: ByteArray
                                val accepted: Boolean
                                if (setup) {
                                    salt = ByteArray(16)
                                    SecureRandom().nextBytes(salt)
                                    hash = PrivacyPin.derive(value, salt)
                                    accepted = true
                                } else {
                                    salt = Base64.decode(lock.getString("salt", ""), Base64.DEFAULT)
                                    hash = Base64.decode(lock.getString("hash", ""), Base64.DEFAULT)
                                    accepted = PrivacyPin.matches(value, salt, hash)
                                }
                                a.ui.post {
                                    if (tvContext != null && !tvContext.matches(a.config, a.privateMode, a.engineEpoch)) {
                                        composeDlg?.dismiss()
                                        return@post
                                    }
                                    if (a.isFinishing || a.isDestroyed || composeDlg?.isShowing != true) return@post
                                    if (!a.foreground) {
                                        composeDlg?.dismiss()
                                        return@post
                                    }
                                    if (!accepted) {
                                        val failures = lock.getInt("failures", 0) + 1
                                        lock.edit()
                                            .putInt("failures", failures)
                                            .putLong(
                                                "retry_at_elapsed",
                                                if (failures >= 5) android.os.SystemClock.elapsedRealtime() + 30_000L else 0L,
                                            )
                                            .remove("retry_at")
                                            .apply()
                                        onResult(false, "密码错误，请重新输入")
                                    } else {
                                        val save = lock.edit().remove("failures").remove("retry_at").remove("retry_at_elapsed")
                                        if (setup) {
                                            save.putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                                                .putString("hash", Base64.encodeToString(hash, Base64.NO_WRAP))
                                        }
                                        save.apply()
                                        onResult(true, null)
                                        switchSpace(a, true)
                                    }
                                }
                            } catch (_: Exception) {
                                a.ui.post {
                                    if (composeDlg?.isShowing == true) {
                                        onResult(false, "隐私密码验证失败，请重试")
                                    }
                                }
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        onResult(false, "系统繁忙，请重试")
                    }
                },
            )
            pendingDialog = composeDlg
            if (composeDlg == null) {
                dialogOpen = false
                pendingOwner = null
            }
            return
        }
        val panel = a.vertical()
        panel.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
        panel.addView(
            a.text(
                if (setup) "设置 4 位数字密码。私密订阅单独保存，不进入公开备份。" else "输入密码进入隐私空间",
                15f,
                MainActivity.MUTED,
            ),
        )
        val pin = input(a, "4 位数字密码")
        val pinLp = LinearLayout.LayoutParams(-1, -2)
        pinLp.topMargin = a.dp(10f)
        panel.addView(TvQrInputHelper.wrap(a, pin, "4 位隐私密码", false, true, true, null), pinLp)
        val confirm = input(a, "再次输入密码")
        if (setup) {
            val confirmLp = LinearLayout.LayoutParams(-1, -2)
            confirmLp.topMargin = a.dp(10f)
            panel.addView(
                TvQrInputHelper.wrap(a, confirm, "确认 4 位隐私密码", false, true, true, null),
                confirmLp,
            )
        }
        if (a.isTvDevice()) {
            var target = pin
            pin.setOnFocusChangeListener { _, focused -> if (focused) target = pin }
            confirm.setOnFocusChangeListener { _, focused -> if (focused) target = confirm }
            for (digits in arrayOf("123", "456", "789", "0⌫")) {
                val row = a.row()
                for (i in digits.indices) {
                    val digit = digits.substring(i, i + 1)
                    a.addButton(
                        row,
                        a.navButton(digit, "private-pin:$digit") {
                            if (!a.foreground ||
                                (tvContext != null &&
                                    !tvContext.matches(a.config, a.privateMode, a.engineEpoch))
                            ) {
                                return@navButton
                            }
                            val value = target.text.toString()
                            if (digit == "⌫") {
                                if (value.isNotEmpty()) {
                                    target.setText(value.substring(0, value.length - 1))
                                }
                            } else if (value.length < 4) {
                                target.append(digit)
                            }
                        },
                    )
                }
                panel.addView(row)
            }
            if (setup) {
                a.addButton(
                    panel,
                    a.navButton("填写确认密码", "private-pin-confirm-field") {
                        target = confirm
                        confirm.requestFocus()
                    },
                )
            }
        }
        dialogOpen = true
        val dialog =
            AppDialog.Builder(a)
                .setTitle(if (setup) "设置隐私密码" else "隐私空间")
                .setView(panel)
                .setNegativeButton("取消", null)
                .setPositiveButton(if (setup) "设置并进入" else "进入", null)
                .create()
        pendingDialog = dialog
        pendingOwner = a
        dialog.setOnDismissListener {
            dialogOpen = false
            if (pendingDialog === dialog) {
                pendingDialog = null
                pendingOwner = null
            }
        }
        dialog.show()
        val submit = dialog.getButton(-1) ?: return
        submit.setOnClickListener {
            if (!submit.isEnabled ||
                (tvContext != null && !tvContext.matches(a.config, a.privateMode, a.engineEpoch))
            ) {
                return@setOnClickListener
            }
            if (System.currentTimeMillis() < lock.getLong("retry_at", 0L)) {
                a.toast("尝试次数较多，请稍后再输入密码")
                return@setOnClickListener
            }
            val value = pin.text.toString()
            if (!RX_PIN4.matcher(value).matches() || (setup && value != confirm.text.toString())) {
                a.toast(if (setup) "请输入两次相同的 4 位数字密码" else "请输入 4 位数字密码")
                return@setOnClickListener
            }
            submit.isEnabled = false
            try {
                a.worker.execute {
                    try {
                        val salt: ByteArray
                        val hash: ByteArray
                        val accepted: Boolean
                        if (setup) {
                            salt = ByteArray(16)
                            SecureRandom().nextBytes(salt)
                            hash = PrivacyPin.derive(value, salt)
                            accepted = true
                        } else {
                            salt = Base64.decode(lock.getString("salt", ""), Base64.DEFAULT)
                            hash = Base64.decode(lock.getString("hash", ""), Base64.DEFAULT)
                            accepted = PrivacyPin.matches(value, salt, hash)
                        }
                        a.ui.post {
                            if (tvContext != null &&
                                !tvContext.matches(a.config, a.privateMode, a.engineEpoch)
                            ) {
                                dialog.dismiss()
                                return@post
                            }
                            if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return@post
                            submit.isEnabled = true
                            if (!a.foreground) {
                                dialog.dismiss()
                                return@post
                            }
                            if (!accepted) {
                                val failures = lock.getInt("failures", 0) + 1
                                lock.edit()
                                    .putInt("failures", failures)
                                    .putLong(
                                        "retry_at_elapsed",
                                        if (failures >= 5) android.os.SystemClock.elapsedRealtime() + 30_000L else 0L,
                                    )
                                    .remove("retry_at")
                                    .apply()
                                pin.setText("")
                                a.toast("密码错误，请重新输入")
                            } else {
                                val save = lock.edit().remove("failures").remove("retry_at").remove("retry_at_elapsed")
                                if (setup) {
                                    save.putString(
                                        "salt",
                                        Base64.encodeToString(salt, Base64.NO_WRAP),
                                    ).putString(
                                        "hash",
                                        Base64.encodeToString(hash, Base64.NO_WRAP),
                                    )
                                }
                                save.apply()
                                dialog.dismiss()
                                switchSpace(a, true)
                            }
                        }
                    } catch (_: Exception) {
                        a.ui.post {
                            if (dialog.isShowing &&
                                (tvContext == null ||
                                    tvContext.matches(a.config, a.privateMode, a.engineEpoch))
                            ) {
                                submit.isEnabled = true
                                a.toast("隐私密码验证失败，请重试")
                            }
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                submit.isEnabled = true
            }
        }
    }

    private fun input(a: MainActivity, hint: String): EditText {
        val edit = EditText(a)
        edit.hint = hint
        edit.setTextColor(MainActivity.WHITE)
        edit.setHintTextColor(0x80ebebf5.toInt())
        edit.textSize = 15f
        edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        edit.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(4))
        edit.isSingleLine = true
        edit.setPadding(a.dp(14f), a.dp(11f), a.dp(14f), a.dp(11f))
        val gd = GradientDrawable()
        gd.cornerRadius = a.dp(14f).toFloat()
        gd.setColor(0x20ffffff)
        gd.setStroke(maxOf(1, a.dp(1f)), 0x33ffffff)
        edit.background = gd
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = a.dp(10f)
        edit.layoutParams = lp
        return edit
    }

    @JvmStatic
    fun switchSpace(a: MainActivity, privateMode: Boolean) {
        a.markerHost?.abort()
        a.savePlaybackHistory(true)
        if (a.isTvDevice()) {
            a.switchingPrivacy = true
            a.generation++ // Revoke queued page/player callbacks before recreate reaches onStop.
            CloudSyncDialog.cancel(a)
            a.stopWeb()
            val session = a.phoneConfig
            if (session != null) {
                session.close()
                session.dialog?.dismiss()
            }
        }
        a.cancelPageRequests()
        a.closeEngines()
        // Discard only transient derived state. Public/private persisted user data is retained.
        a.ui.removeCallbacks(a.learnPendingTitles)
        a.pendingTitles.clear()
        a.phonetic = null
        active = privateMode
        if (!privateMode) {
            VideoSkipStore.clearPrivateRecords()
            SubtitlePreferenceStore.clearPrivateRecords()
            VideoMarkerRepository.clearPrivate()
        }
        a.switchingPrivacy = true
        a.recreate()
    }
}
