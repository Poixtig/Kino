// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.os.Build
import com.poixtig.kino.catpaw.CatPawHost
import com.poixtig.kino.catpaw.NodeRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection

/** Reviewed data-only plugin adapters; unknown Android plugins retain their original host. */
internal object GuardEngine {
    private const val MAX_ARTIFACT_BYTES = 16 * 1024 * 1024

    @Volatile
    private var deviceNodeUnavailable: Boolean = false

    fun interface Fallback {
        @Throws(Exception::class)
        fun open(): SourceEngine
    }

    @JvmStatic
    fun eligible(site: Cms.Site?): Boolean {
        if (site == null) return false
        val adapter = adapterFor(site)
        // The original Android plugin supports siteUrl overrides. Keep those on
        // its existing native host until the portable adapter supports them too.
        return adapter != null && !hasUnsupportedOriginOverride(adapter, site)
    }

    @JvmStatic
    fun hasUnsupportedOriginOverride(adapter: String?, site: Cms.Site?): Boolean =
        (adapter == "auete-v1" || adapter == "bttwoo-v1") && hasSiteUrlOverride(site)

    @JvmStatic
    fun hasSiteUrlOverride(site: Cms.Site?): Boolean {
        if (site == null) return false
        var value: Any? = site.ext
        if (value is String) {
            value = try {
                JSONObject(value)
            } catch (_: Exception) {
                return false
            }
        }
        val obj = value as? JSONObject ?: return false
        val address = obj.opt("siteUrl")
        return address != null && address !== JSONObject.NULL && address.toString().trim().isNotEmpty()
    }

    @JvmStatic
    fun adapterFor(site: Cms.Site?): String? {
        if (site == null || site.type != 3 || site.api == null) return null
        return when {
            site.api.equals("csp_Dm84Guard", ignoreCase = true) || site.api.equals("csp_Dm84", ignoreCase = true) -> "dm84-v1"
            site.api.equals("csp_AueteGuard", ignoreCase = true) || site.api.equals("csp_Auete", ignoreCase = true) -> "auete-v1"
            site.api.equals("csp_BttwooGuard", ignoreCase = true) || site.api.equals("csp_Bttwoo", ignoreCase = true) -> "bttwoo-v1"
            site.api.equals("csp_AppGZGuard", ignoreCase = true) || site.api.equals("csp_AppGZ", ignoreCase = true) -> "appgz-v1"
            site.api.equals("csp_T4Guard", ignoreCase = true) || site.api.equals("csp_T4", ignoreCase = true) -> "t4-v1"
            site.api.equals("csp_AppTTGuard", ignoreCase = true) || site.api.equals("csp_AppTT", ignoreCase = true) -> "apptt-v1"
            site.api.equals("csp_FYGuard", ignoreCase = true) || site.api.equals("csp_FY", ignoreCase = true) -> "fy-v1"
            site.api.equals("csp_NewCzGuard", ignoreCase = true) || site.api.equals("csp_NewCz", ignoreCase = true) -> "newcz-v1"
            else -> null
        }
    }

    private fun bootstrapExtensionFor(
        context: Context,
        config: Cms.Config,
        adapter: String,
        site: Cms.Site
    ): String? {
        val approved = NetdiskCookieSync.approvedExt(context, config, site)
        val ext = approved ?: site.ext
        if (adapter == "t4-v1" || adapter == "apptt-v1") {
            return ext?.toString()
        }
        if (adapter == "newcz-v1" && ext != null) {
            val raw = ext.toString()
            return if (raw.trim().isEmpty()) null else raw
        }
        return null
    }

    @JvmStatic
    @Throws(Exception::class)
    fun open(context: Context, config: Cms.Config, site: Cms.Site, fallback: Fallback): SourceEngine {
        val adapter = adapterFor(site) ?: throw IOException("此插件没有已审阅的移植适配器")
        if (hasUnsupportedOriginOverride(adapter, site)) {
            throw IOException("此插件自定义 siteUrl 请使用原 Android 插件宿主")
        }
        val declaration = site.primaryJar(config)
        // All acquisition, declared digest and ZIP checks occur before any permissible fallback.
        val artifact = CspEngine.obtain(context, declaration)
        var nodeEnabledByUser = true
        try {
            val prefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            if (prefs != null) {
                nodeEnabledByUser = prefs.getBoolean(Prefs.CATPAW_NODE_ENABLED, true)
            }
        } catch (_: Exception) {
        }
        if (!nodeEnabledByUser ||
            (Build.VERSION.SDK_INT > 0 && deviceNodeUnavailable) ||
            artifact.length() > MAX_ARTIFACT_BYTES.toLong()
        ) {
            return fallback.open()
        }
        val data = FileInputStream(artifact).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > MAX_ARTIFACT_BYTES) {
                    throw IOException("移植插件包超过 16 MB 限制")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val caller = Thread.currentThread()
        val cancelBootstrap = Runnable { caller.interrupt() }
        RequestScope.onCancel(cancelBootstrap)
        val result: JSONObject = try {
            CatPawHost(context).bootstrapGuard(
                data,
                adapter,
                bootstrapExtensionFor(context, config, adapter, site),
                object : CatPawHost.ConnectionObserver {
                    @Throws(IOException::class)
                    override fun opened(connection: HttpURLConnection) {
                        RequestScope.attach(connection)
                    }

                    override fun closed(connection: HttpURLConnection) {
                        RequestScope.detach(connection)
                    }
                }
            )
        } catch (unavailable: CatPawHost.UnsupportedGuardArtifactException) {
            if (caller.isInterrupted) throw InterruptedIOException("插件解析已取消")
            return fallback.open()
        } catch (unavailable: NodeRuntime.RuntimeUnavailableException) {
            if (Build.VERSION.SDK_INT > 0) {
                deviceNodeUnavailable = true
            }
            if (caller.isInterrupted) throw InterruptedIOException("插件解析已取消")
            return fallback.open()
        } finally {
            RequestScope.offCancel(cancelBootstrap)
        }
        return DrpyEngine(context, config, portableSite(config, site, result))
    }

    @JvmStatic
    @Throws(Exception::class)
    fun portableSite(config: Cms.Config, source: Cms.Site, result: JSONObject): Cms.Site {
        val rule = result.getString("rule")
        if (!Cms.looksLikeDrpyRule(rule)) throw IOException("插件移植服务未返回独立 DRPY 规则")
        val adapter = adapterFor(source) ?: throw IOException("此插件没有已审阅的移植适配器")
        if (hasUnsupportedOriginOverride(adapter, source)) {
            throw IOException("此插件自定义 siteUrl 请使用原 Android 插件宿主")
        }
        val site = Cms.Site()
        // This key is consumed only by the internal DRPY state identity; the
        // external source object and its playback/history ownership stay intact.
        site.key = if (adapter == "dm84-v1") {
            source.key
        } else {
            JSONArray()
                .put("guard-adapter")
                .put(adapter)
                .put(source.key)
                .toString()
        }
        site.name = source.name
        site.api = "csp_Drpy"
        site.type = 3
        site.playUrl = source.playUrl
        site.searchable = source.searchable
        site.headers.putAll(
            Cms.inheritedHeaders(config.origin, result.getString("origin"), source.headers)
        )
        site.ext = JSONObject().put("rule", rule).put("origin", result.getString("origin"))
        return site
    }
}
