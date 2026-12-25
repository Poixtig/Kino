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
