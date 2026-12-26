// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.emby

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.UUID
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Manages Emby account sessions stored in app-private SharedPreferences so that
 * exported subscriptions only reference opaque account keys rather than tokens.
 */
object EmbyAccounts {
    private const val PREFS_NAME = "emby.accounts"
    private const val KEY_DEVICE_ID = "device"

    // Neutral dark liquid-glass dialog tokens aligned with Kino's TV theme.
    private const val COLOR_CARD_TOP = 0xf516161a.toInt()
    private const val COLOR_CARD_BOTTOM = 0xf80e0e11.toInt()
    private const val COLOR_CARD_STROKE = 0x2cffffff
    private const val COLOR_TEXT_PRIMARY = 0xfff5f5f7.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xa8ebebf5.toInt()
    private const val COLOR_STATUS_WARN = 0xffff9f0a.toInt()
    private const val COLOR_FIELD_FILL = 0x1effffff
    private const val COLOR_FIELD_STROKE = 0x2effffff
    private const val COLOR_FIELD_HINT = 0x73ebebf5
    private const val COLOR_PILL_ACTIVE = 0xfff5f5f7.toInt()
    private const val COLOR_PILL_ACTIVE_INK = 0xff0e0e11.toInt()
    private const val COLOR_PILL_REST = 0x22ffffff

    fun interface OnConnected {
        @Throws(Exception::class)
        fun save(site: JSONObject)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun open(context: Context, api: String?): EmbyLibrary {
        if (api == null || !api.startsWith(EmbyLibrary.PREFIX)) {
            throw IOException("Emby 来源无效")
        }
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(api, "")
            .orEmpty()
        if (stored.isEmpty()) {
            throw IOException("请在本机重新登录 Emby")
        }
        return EmbyLibrary(JSONObject(stored))
    }

    @Suppress("DEPRECATION")
    @JvmStatic
    fun connect(a: Activity, callback: OnConnected) {
        val dialog = Dialog(a).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
        }

        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 20f), dp(a, 20f), dp(a, 20f), dp(a, 16f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(COLOR_CARD_TOP, COLOR_CARD_BOTTOM),
            ).apply {
                cornerRadius = dp(a, 24f).toFloat()
                setStroke(max(1, dp(a, 1f)), COLOR_CARD_STROKE)
            }
        }

        root.addView(
            TextView(a).apply {
                text = "连接 Emby 媒体库"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT_PRIMARY)
            },
        )
        root.addView(
            TextView(a).apply {
                text = "默认使用 HTTP（8096），也支持直接粘贴完整 HTTPS 地址"
                textSize = 12.5f
                setTextColor(COLOR_TEXT_SECONDARY)
                setPadding(0, dp(a, 4f), 0, dp(a, 12f))
            },
        )

        var httpsSelected = false
        val httpButton = createPillButton(a, "HTTP（默认）", emphasized = true)
        val httpsButton = createPillButton(a, "HTTPS", emphasized = false)

        val schemeRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                httpButton,
                LinearLayout.LayoutParams(0, dp(a, 36f), 1f).apply { rightMargin = dp(a, 8f) },
            )
            addView(httpsButton, LinearLayout.LayoutParams(0, dp(a, 36f), 1f))
        }

        val form = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                schemeRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(a, 10f) },
            )
        }

        val hostInput = addFormField(
            a,
            form,
            "服务器域名或 IP（如 emby.example）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val portInput = addFormField(
            a,
            form,
            "端口号（HTTP 默认 8096，HTTPS 默认 443）",
            InputType.TYPE_CLASS_NUMBER,
        ).apply { setText("8096") }
        val pathInput = addFormField(
            a,
            form,
            "路径（选填，如 /path，留空自动识别）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val userInput = addFormField(a, form, "用户名", InputType.TYPE_CLASS_TEXT)
        val passwordInput = addFormField(
            a,
            form,
            "密码（可留空）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )

        httpButton.setOnClickListener {
            httpsSelected = false
            applyPillStyle(a, httpButton, active = true)
            applyPillStyle(a, httpsButton, active = false)
            if (portInput.text.toString().trim().isEmpty()) {
                portInput.setText("8096")
            }
        }
        httpsButton.setOnClickListener {
            httpsSelected = true
            applyPillStyle(a, httpButton, active = false)
            applyPillStyle(a, httpsButton, active = true)
            if (portInput.text.toString().trim() == "8096") {
                portInput.setText("")
            }
        }

        val scrollContainer = ScrollView(a).apply { addView(form) }
        root.addView(
            scrollContainer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        val statusLabel = TextView(a).apply {
            textSize = 12.5f
            setTextColor(COLOR_STATUS_WARN)
            setPadding(dp(a, 2f), dp(a, 2f), dp(a, 2f), dp(a, 10f))
        }
        root.addView(statusLabel)

        val cancelButton = createPillButton(a, "取消", emphasized = false).apply {
            setOnClickListener { dialog.dismiss() }
        }
        val submitButton = createPillButton(a, "连接并保存", emphasized = true)

        val footer = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(
                cancelButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(a, 38f),
                ).apply { rightMargin = dp(a, 10f) },
            )
            addView(
                submitButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(a, 38f),
                ),
            )
        }
        root.addView(
            footer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        dialog.setContentView(root)
        dialog.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = a.resources.displayMetrics
            val dialogWidth = min(dm.widthPixels - dp(a, 32f), dp(a, 420f))
            win.setLayout(dialogWidth, WindowManager.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.attributes = win.attributes.apply { dimAmount = 0.64f }
            win.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN,
            )
        }
        dialog.show()

        submitButton.setOnClickListener {
            val host = hostInput.text.toString().trim()
            val port = portInput.text.toString().trim()
            val path = pathInput.text.toString().trim()
            val username = userInput.text.toString().trim()
            val password = passwordInput.text.toString()

            if (host.isEmpty() || username.isEmpty()) {
                statusLabel.text = "请填写服务器地址和用户名"
                return@setOnClickListener
            }

            submitButton.isEnabled = false
            statusLabel.text = "正在连接…"

            val prefs = a.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val deviceId = prefs.getString(KEY_DEVICE_ID, "").orEmpty().ifEmpty {
                UUID.randomUUID().toString().also { generated ->
                    prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
                }
            }
            val useHttpsNow = httpsSelected
            val activityRef = WeakReference(a)

            Thread(
                {
                    try {
                        val endpoint = EmbyLibrary.composeServerAddress(useHttpsNow, host, port, path)
                        val session = EmbyLibrary.login(endpoint, username, password, deviceId)
                        val accountKey = EmbyLibrary.accountKey(session)
                        val apiUri = EmbyLibrary.PREFIX + accountKey
                        val siteEntry = JSONObject()
                            .put("key", "emby_$accountKey")
                            .put("name", "Emby · $username")
                            .put("type", 1)
                            .put("api", apiUri)

                        val hostActivity = activityRef.get() ?: return@Thread
                        hostActivity.runOnUiThread {
                            if (hostActivity.isFinishing || hostActivity.isDestroyed || !dialog.isShowing) {
                                return@runOnUiThread
                            }
                            try {
                                if (!prefs.edit().putString(apiUri, session.toString()).commit()) {
                                    throw IOException("无法保存 Emby 登录状态")
                                }
                                callback.save(siteEntry)
                                passwordInput.setText("")
                                dialog.dismiss()
                            } catch (ex: Exception) {
                                submitButton.isEnabled = true
                                statusLabel.text = ex.message
                            }
                        }
                    } catch (ex: Exception) {
                        val hostActivity = activityRef.get() ?: return@Thread
                        hostActivity.runOnUiThread {
                            if (!hostActivity.isFinishing && !hostActivity.isDestroyed && dialog.isShowing) {
                                submitButton.isEnabled = true
                                statusLabel.text = ex.message
                            }
                        }
                    }
                },
                "emby-login",
            ).start()
        }
    }

    private fun dp(activity: Activity, value: Float): Int =
        (value * activity.resources.displayMetrics.density).roundToInt()

    private fun addFormField(
        activity: Activity,
        container: LinearLayout,
        hintText: String,
        inputTypeFlags: Int,
    ): EditText {
        val input = EditText(activity).apply {
            setSingleLine(true)
            inputType = inputTypeFlags
            hint = hintText
            setTextColor(COLOR_TEXT_PRIMARY)
            setHintTextColor(COLOR_FIELD_HINT)
            textSize = 14f
            setPadding(dp(activity, 14f), dp(activity, 11f), dp(activity, 14f), dp(activity, 11f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 14f).toFloat()
                setColor(COLOR_FIELD_FILL)
                setStroke(max(1, dp(activity, 1f)), COLOR_FIELD_STROKE)
            }
        }
        container.addView(
            input,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(activity, 10f) },
        )
        return input
    }

    private fun createPillButton(activity: Activity, label: String, emphasized: Boolean): Button {
        return Button(activity).apply {
            text = label
            isAllCaps = false
            includeFontPadding = false
            setTypeface(null, Typeface.BOLD)
            textSize = 13.5f
            setPadding(dp(activity, 18f), 0, dp(activity, 18f), 0)
            applyPillStyle(activity, this, emphasized)
        }
    }

    private fun applyPillStyle(activity: Activity, button: Button, active: Boolean) {
        button.setTextColor(if (active) COLOR_PILL_ACTIVE_INK else COLOR_TEXT_PRIMARY)
        button.background = GradientDrawable().apply {
            cornerRadius = dp(activity, 999f).toFloat()
            setColor(if (active) COLOR_PILL_ACTIVE else COLOR_PILL_REST)
            if (!active) {
                setStroke(max(1, dp(activity, 1f)), COLOR_CARD_STROKE)
            }
        }
    }
}
