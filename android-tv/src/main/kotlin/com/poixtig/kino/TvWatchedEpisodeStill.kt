/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.graphics.Bitmap
import android.util.Log
import android.view.WindowManager
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/** A bounded in-memory album of frames the user actually watched in this subscription. */
internal object TvWatchedEpisodeStill {
    private val lock = Any()
    private var scope = WeakReference<Cms.Config>(null)
    private var scheduled = WeakReference<VideoOutput>(null)
    private val images = LinkedHashMap<String, Bitmap>(16, 0.75f, true)

    @JvmStatic
    fun trimMemory() {
        synchronized(images) {
            images.clear()
        }
    }

    @JvmStatic
    fun key(site: Cms.Site?, video: Cms.Video?, line: Cms.Line?, episode: Cms.Episode?): String {
        if (site == null || video == null || line == null || episode == null) return ""
        val fields = arrayOf(site.key, site.api, video.id, line.name, episode.name, episode.url)
        return try {
            val hash = MessageDigest.getInstance("SHA-256")
            for (s in fields) {
                if (s.isNullOrEmpty()) return ""
                val bytes = s.toByteArray(StandardCharsets.UTF_8)
                hash.update((bytes.size ushr 24).toByte())
                hash.update((bytes.size ushr 16).toByte())
                hash.update((bytes.size ushr 8).toByte())
                hash.update(bytes.size.toByte())
                hash.update(bytes)
            }
            BigInteger(1, hash.digest()).toString(16)
        } catch (_: NoSuchAlgorithmException) {
            ""
        }
    }

    @JvmStatic
    fun unique(video: Cms.Video?, line: Cms.Line?, ep: Cms.Episode?): Boolean {
        if (video == null ||
            line == null ||
            line.name == null ||
            ep == null ||
            ep.name == null ||
            ep.url == null
        ) {
            return false
        }
        var exactLine = false
        for (next in video.lines) {
            if (line.name != next.name) continue
            if (next !== line || exactLine) return false
            exactLine = true
        }
        if (!exactLine) return false
        var exactEpisode = false
        for (next in line.episodes) {
            if (ep.name != next.name || ep.url != next.url) continue
            if (next !== ep || exactEpisode) return false
            exactEpisode = true
        }
        return exactEpisode
    }

    private fun enabled(a: MainActivity?): Boolean {
        if (a == null ||
            a.config == null ||
            !a.isTvDevice() ||
            a.privateMode ||
            a.switchingPrivacy ||
            a.isFinishing || a.isDestroyed
        ) {
            return false
        }
        val prefsEnabled = a.prefs?.getBoolean(Prefs.TV_EPISODE_CARDS, true) ?: true
        if (!prefsEnabled) return false
        val flags = a.window?.attributes?.flags ?: 0
        return (flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
    }

    @JvmStatic
    fun get(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
    ): Bitmap? {
        if (!enabled(a)) return null
        val activity = a ?: return null
        val cacheKey = key(site, video, line, ep)
        if (cacheKey.isEmpty()) return null
        synchronized(lock) {
            if (images.isEmpty() || scope.get() !== activity.config) return null
            val bitmap = images[cacheKey]
            return if (bitmap == null || bitmap.isRecycled) null else bitmap
        }
    }

    @JvmStatic
    fun restricted(item: JSONObject?): Boolean {
        if (item == null) return false
        if (item.optBoolean("live") ||
            item.optInt("live", 0) != 0 ||
            item.optBoolean("is_live") ||
            item.optInt("is_live", 0) != 0 ||
            item.has("drm") ||
            item.has("drmScheme") ||
            item.has("drmLicenseUrl") ||
            item.has("licenseUrl") ||
            item.has("licenseUri") ||
            item.has("clearKey")
        ) {
            return true
        }
        val media = item.optJSONObject("media")
        return media != null && restricted(media)
    }

    @JvmStatic
    fun afterFirstFrame(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        resolved: Cms.Episode?,
        surface: VideoOutput?,
        player: MoviePlayer?,
        session: Int,
    ) {
        if (a == null || site == null || surface == null || player == null) return
        val ep = a.activeEpisode
        val line = a.activeLine
        if (!enabled(a)) return
        synchronized(lock) {
            if (scheduled.get() === surface) return
            scheduled = WeakReference(surface)
        }
        if (!TvEpisodeMetadata.externalAllowed(false, false, true, site) ||
            "live" == site.key ||
            resolved == null ||
            ep == null ||
            restricted(ep.details) ||
            restricted(ep.media) ||
            restricted(resolved.media)
        ) {
            return
        }
        if (!unique(video, line, ep)) {
            debug("skipped=identity")
            return
        }
        val owner = a.config
        val cacheKey = key(site, video, line, ep)
        if (cacheKey.isEmpty()) return
        synchronized(lock) {
            if (scope.get() !== owner) {
                images.clear()
                scope = WeakReference(owner)
            }
            if (images.containsKey(cacheKey)) return
        }
        val capture =
            object : Runnable {
                var attempts = 0

                fun current(): Boolean {
                    val scopeMatches = synchronized(lock) { scope.get() === owner }
                    return enabled(a) &&
                        a.config === owner &&
                        scopeMatches &&
                        a.player === player &&
                        a.playbackSessionId == session &&
                        a.activeEpisode === ep &&
                        a.activeLine === line &&
                        surface.isAttachedToWindow &&
                        surface.isShown &&
                        surface.hasWindowFocus()
                }

                override fun run() {
                    if (!current()) return
                    if (!player.canRememberVisibleFrame() || player.getDuration() <= 0) {
                        debug("skipped=track")
                        return
                    }
                    attempts++
                    surface.readEpisodePicture(
                        player.getVideoWidth(),
                        player.getVideoHeight(),
                    ) { image ->
                        if (image != null &&
                            current() &&
                            player.canRememberVisibleFrame() &&
                            containsPicture(image)
                        ) {
                            synchronized(lock) {
                                if (scope.get() === owner) {
                                    images[cacheKey] = image
                                    if (images.size > 12) {
                                        val oldest = images.keys.iterator()
                                        if (oldest.hasNext()) {
                                            images.remove(oldest.next())
                                        }
                                    }
                                    debug("stored=watched")
                                    return@readEpisodePicture
                                }
                            }
                        }
                        image?.recycle()
                        if (attempts == 1 && current()) {
                            surface.postDelayed(this, 2400L)
                        } else if (current()) {
                            debug("skipped=surface")
                        }
                    }
                }
            }
        surface.postDelayed(capture, 1400L)
    }

    private fun debug(state: String) {
        if (Log.isLoggable("KinoDetailPerf", Log.DEBUG)) {
            Log.d("KinoDetailPerf", "episode_picture $state")
        }
    }

    private fun containsPicture(image: Bitmap): Boolean {
        if (image.width < 9 || image.height < 5) return false
        var min = 255
        var max = 0
        for (y in 1..5) {
            for (x in 1..9) {
                val pixel = image.getPixel(image.width * x / 10, image.height * y / 6)
                if ((pixel ushr 24) < 128) continue
                val luma =
                    (77 * ((pixel shr 16) and 255) +
                        150 * ((pixel shr 8) and 255) +
                        29 * (pixel and 255)) shr 8
                if (luma < min) min = luma
                if (luma > max) max = luma
            }
        }
        return max - min >= 12
    }
}
