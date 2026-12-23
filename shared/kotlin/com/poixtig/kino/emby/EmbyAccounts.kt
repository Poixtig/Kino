// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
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
import java.util.UUID
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The subscription holds only the account reference. Tokens stay in app-private preferences. */
object EmbyAccounts {
    fun interface OnConnected {
        @Throws(Exception::class)
        fun save(site: JSONObject)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun open(context: Context, api: String?): EmbyLibrary {
        if (api == null || !api.startsWith(EmbyLibrary.PREFIX)) throw IOException("Emby 来源无效")
        val raw = context.getSharedPreferences("emby.accounts", 0).getString(api, "") ?: ""
        if (raw.isEmpty()) throw IOException("请在本机重新登录 Emby")
        return EmbyLibrary(JSONObject(raw))
    }

    private fun dp(a: Activity, v: Float): Int = (v * a.resources.displayMetrics.density).roundToInt()

    @Suppress("DEPRECATION")
    @JvmStatic
    fun connect(a: Activity, callback: OnConnected) {
        val dlg = Dialog(a)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(a)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(a, 20f), dp(a, 20f), dp(a, 20f), dp(a, 16f))
        val cardBg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xf5192220.toInt(), 0xf8111716.toInt()),
        )
        cardBg.cornerRadius = dp(a, 26f).toFloat()
        cardBg.setStroke(max(1, dp(a, 1f)), 0x2cffffff)
        card.setBackgroundDrawable(cardBg)

        val title = TextView(a)
        title.text = "连接 Emby 媒体库"
        title.textSize = 18f
        title.setTypeface(null, Typeface.BOLD)
        title.setTextColor(0xfff5f5f7.toInt())
        card.addView(title)

        val subtitle = TextView(a)
        subtitle.text = "默认使用 HTTP（8096），也支持直接粘贴完整 HTTPS 地址"
        subtitle.textSize = 12.5f
        subtitle.setTextColor(0xa8ebebf5.toInt())
        subtitle.setPadding(0, dp(a, 4f), 0, dp(a, 12f))
        card.addView(subtitle)

        val scroller = ScrollView(a)
        val form = LinearLayout(a)
        form.orientation = LinearLayout.VERTICAL

        val useHttps = booleanArrayOf(false)
        val protoRow = LinearLayout(a)
        protoRow.orientation = LinearLayout.HORIZONTAL
        protoRow.gravity = Gravity.CENTER_VERTICAL
        val httpBtn = actionButton(a, "HTTP（默认）", true)
        val httpsBtn = actionButton(a, "HTTPS", false)
        val protoLp = LinearLayout.LayoutParams(0, dp(a, 34f), 1f)
        protoLp.rightMargin = dp(a, 8f)
        protoRow.addView(httpBtn, protoLp)
        protoRow.addView(httpsBtn, LinearLayout.LayoutParams(0, dp(a, 34f), 1f))
        val rowLp = LinearLayout.LayoutParams(-1, -2)
        rowLp.bottomMargin = dp(a, 10f)
        form.addView(protoRow, rowLp)

        val server = field(
            a,
            form,
            "服务器域名或 IP（如 emby.example）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val portField = field(
            a,
            form,
            "端口号（HTTP 默认 8096，HTTPS 默认 443）",
            InputType.TYPE_CLASS_NUMBER,
        )
        portField.setText("8096")
        val pathField = field(
            a,
            form,
            "路径（选填，如 /path，留空自动识别）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val user = field(a, form, "用户名", InputType.TYPE_CLASS_TEXT)
        val pass = field(
            a,
            form,
            "密码（可留空）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )

        httpBtn.setOnClickListener {
            useHttps[0] = false
            styleToggle(a, httpBtn, true)
            styleToggle(a, httpsBtn, false)
            if (portField.text.toString().trim().isEmpty()) {
                portField.setText("8096")
            }
        }
        httpsBtn.setOnClickListener {
            useHttps[0] = true
            styleToggle(a, httpBtn, false)
            styleToggle(a, httpsBtn, true)
            if ("8096" == portField.text.toString().trim()) {
                portField.setText("")
            }
        }

        scroller.addView(form)
        card.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))

        val status = TextView(a)
        status.textSize = 12.5f
        status.setTextColor(0xffff9f0a.toInt())
        status.setPadding(dp(a, 2f), dp(a, 2f), dp(a, 2f), dp(a, 10f))
        card.addView(status)

        val btnRow = LinearLayout(a)
        btnRow.orientation = LinearLayout.HORIZONTAL
        btnRow.gravity = Gravity.END or Gravity.CENTER_VERTICAL

        val cancel = actionButton(a, "取消", false)
        cancel.setOnClickListener { dlg.dismiss() }
        val cancelLp = LinearLayout.LayoutParams(-2, dp(a, 38f))
        cancelLp.rightMargin = dp(a, 10f)
        btnRow.addView(cancel, cancelLp)

        val submit = actionButton(a, "连接并保存", true)
        btnRow.addView(submit, LinearLayout.LayoutParams(-2, dp(a, 38f)))
        card.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        dlg.setContentView(card)
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = a.resources.displayMetrics
            val w = min(dm.widthPixels - dp(a, 32f), dp(a, 420f))
            win.setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val attrs = win.attributes
            attrs.dimAmount = 0.64f
            win.attributes = attrs
            win.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN,
            )
        }
        dlg.show()
        submit.setOnClickListener {
            val rawHost = server.text.toString().trim()
            val portText = portField.text.toString().trim()
            val pathText = pathField.text.toString().trim()
            val name = user.text.toString().trim()
            val pw = pass.text.toString()
            val httpsMode = useHttps[0]
            if (rawHost.isEmpty() || name.isEmpty()) {
                status.text = "请填写服务器地址和用户名"
                return@setOnClickListener
            }
            submit.isEnabled = false
            status.text = "正在连接…"
            val prefs = a.getSharedPreferences("emby.accounts", 0)
            var existing = prefs.getString("device", "") ?: ""
            if (existing.isEmpty()) {
                existing = UUID.randomUUID().toString()
                prefs.edit().putString("device", existing).apply()
            }
            val device = existing
            val activityRef = java.lang.ref.WeakReference(a)
            Thread(
                {
                    try {
                        val address = EmbyLibrary.composeServerAddress(httpsMode, rawHost, portText, pathText)
                        val session = EmbyLibrary.login(address, name, pw, device)
                        val key = EmbyLibrary.accountKey(session)
                        val api = EmbyLibrary.PREFIX + key
                        val site = JSONObject()
                            .put("key", "emby_$key")
                            .put("name", "Emby · $name")
                            .put("type", 1)
                            .put("api", api)
                        val act = activityRef.get() ?: return@Thread
                        act.runOnUiThread {
                            if (act.isFinishing || act.isDestroyed || !dlg.isShowing) return@runOnUiThread
                            try {
                                if (!prefs.edit().putString(api, session.toString()).commit()) {
                                    throw IOException("无法保存 Emby 登录状态")
                                }
                                callback.save(site)
                                pass.setText("")
                                dlg.dismiss()
                            } catch (ex: Exception) {
                                submit.isEnabled = true
                                status.text = ex.message
                            }
                        }
                    } catch (ex: Exception) {
                        val act = activityRef.get() ?: return@Thread
                        act.runOnUiThread {
                            if (!act.isFinishing && !act.isDestroyed && dlg.isShowing) {
                                submit.isEnabled = true
                                status.text = ex.message
                            }
                        }
                    }
                },
                "emby-login",
            ).start()
        }
    }

    @Suppress("DEPRECATION")
    private fun styleToggle(a: Activity, b: Button, active: Boolean) {
        b.setTextColor(if (active) Color.WHITE else 0xe6f5f5f7.toInt())
        val gd = GradientDrawable()
        gd.cornerRadius = dp(a, 999f).toFloat()
        gd.setColor(if (active) 0xff0a84ff.toInt() else 0x22ffffff)
        if (!active) gd.setStroke(max(1, dp(a, 1f)), 0x2cffffff)
        b.setBackgroundDrawable(gd)
    }

    @Suppress("DEPRECATION")
    private fun field(a: Activity, parent: LinearLayout, hint: String, type: Int): EditText {
        val field = EditText(a)
        field.setSingleLine(true)
        field.inputType = type
        field.hint = hint
        field.setTextColor(Color.WHITE)
        field.setHintTextColor(0x73ebebf5)
        field.textSize = 14f
        field.setPadding(dp(a, 14f), dp(a, 11f), dp(a, 14f), dp(a, 11f))
        val bg = GradientDrawable()
        bg.cornerRadius = dp(a, 14f).toFloat()
        bg.setColor(0x20ffffff)
        bg.setStroke(max(1, dp(a, 1f)), 0x2effffff)
        field.setBackgroundDrawable(bg)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.bottomMargin = dp(a, 10f)
        parent.addView(field, lp)
        return field
    }

    @Suppress("DEPRECATION")
    private fun actionButton(a: Activity, text: String, primary: Boolean): Button {
        val b = Button(a)
        b.text = text
        b.isAllCaps = false
        b.includeFontPadding = false
        b.setTypeface(null, Typeface.BOLD)
        b.textSize = 13.5f
        b.setTextColor(if (primary) Color.WHITE else 0xe6f5f5f7.toInt())
        b.setPadding(dp(a, 18f), 0, dp(a, 18f), 0)
        val gd = GradientDrawable()
        gd.cornerRadius = dp(a, 999f).toFloat()
        gd.setColor(if (primary) 0xff0a84ff.toInt() else 0x22ffffff)
        if (!primary) gd.setStroke(max(1, dp(a, 1f)), 0x2cffffff)
        b.setBackgroundDrawable(gd)
        return b
    }
}
