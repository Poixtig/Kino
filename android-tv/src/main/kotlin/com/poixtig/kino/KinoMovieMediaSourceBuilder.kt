// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.TvSubtitleSource
import org.json.JSONObject

/**
 * MediaItem, DRM (local ClearKey JWK + Widevine/PlayReady license URL), external subtitle
 * configuration, and MediaSource assembly extracted from [MoviePlayer].
 */
internal object KinoMovieMediaSourceBuilder {

    @JvmStatic
    fun resolveLocalClearKeyJson(options: JSONObject?): String? {
        val drm = options?.optJSONObject("drm")
        if (drm != null) {
            val explicit = drm.optString("clearKeyJson", "").trim()
            if (explicit.isNotEmpty()) return explicit
        }
        val scheme = if (drm == null) {
            options?.optString("drmScheme").orEmpty()
        } else {
            drm.optString("scheme", drm.optString("type"))
        }
        if (!LiveQualityPolicy.isClearKeyScheme(scheme)) return null
        val rawLicense = if (drm == null) {
            options?.optString("drmLicenseUrl").orEmpty()
        } else {
            drm.optString("licenseUrl", drm.optString("licenseUri", drm.optString("licenseKey")))
        }
        return LiveQualityPolicy.normalizeClearKeyJwkJson(rawLicense)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun playbackSource(p: MoviePlayer, address: Uri): MediaSource {
        val factory = p.mediaSourceFactory
            ?: throw IllegalStateException("MediaSourceFactory is not initialized")
        val opts = p.options
        val localClearKeyJson = resolveLocalClearKeyJson(opts)
        if (!localClearKeyJson.isNullOrEmpty()) {
            val callback = LocalMediaDrmCallback(localClearKeyJson.toByteArray(Charsets.UTF_8))
            val drmManager = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .setMultiSession(false)
                .build(callback)
            factory.setDrmSessionManagerProvider { drmManager }
        }
        val item = mediaItem(p, address, localClearKeyJson != null)
        val localCfg = item.localConfiguration
        val loadControl = p.loadControl
        val isLocalFile =
            "file".equals(address.scheme, ignoreCase = true) ||
                (address.scheme == null && address.toString().startsWith("/"))
        val isLiveStream = opts != null && opts.optBoolean("live", false)
        val isProgressiveVod =
            !p.ijkMode &&
                !isLiveStream &&
                Util.inferContentTypeForUriAndMimeType(address, localCfg?.mimeType) ==
                C.CONTENT_TYPE_OTHER
        if (loadControl != null) {
            loadControl.localFile = isLocalFile
            loadControl.progressiveVod = isProgressiveVod
            loadControl.liveStream = isLiveStream
        }
        // Reduce loader handoffs while the playback thread configures a codec for a direct movie.
        val directFactory = p.directMovieFactory
        val directMovie =
            directFactory != null &&
                isProgressiveVod &&
                localCfg?.drmConfiguration == null &&
                localClearKeyJson == null &&
                (localCfg?.subtitleConfigurations?.isEmpty() != false)
        val subFactory = p.subtitleDataSourceFactory
        val video: MediaSource = when {
            directMovie && directFactory != null -> directFactory.createMediaSource(item)
            p.televisionSubtitles && subFactory != null -> TvSubtitleSource.create(factory, subFactory, item)
            else -> factory.createMediaSource(item)
        }
        val extra = opts?.optJSONObject("extra")
        val audio = extra?.optString("audio").orEmpty()
        if (!Cms.isHttp(audio)) return video
        return MergingMediaSource(true, video, factory.createMediaSource(MediaItem.fromUri(audio)))
    }

    @JvmStatic
    @Throws(Exception::class)
    fun mediaItem(p: MoviePlayer, address: Uri, usingLocalClearKey: Boolean): MediaItem {
        val opts = p.options
        val item = MediaItem.Builder().setUri(address)
        val mime = p.mediaMime
        if (mime != null &&
            (p.explicitMediaMime ||
                MimeTypes.APPLICATION_M3U8.equals(mime, ignoreCase = true) ||
                MimeTypes.APPLICATION_MPD.equals(mime, ignoreCase = true) ||
                MimeTypes.APPLICATION_SS.equals(mime, ignoreCase = true))
        ) {
            item.setMimeType(mime)
        }
        if (opts != null && opts.optBoolean("live", false)) {
            item.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(5500L)
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.03f)
                    .build(),
            )
        }
        val tracks = ArrayList<MediaItem.SubtitleConfiguration>()
        val subtitles = opts?.optJSONArray("subtitles")
        if (subtitles != null) {
            for (i in 0 until subtitles.length()) {
                val sub = subtitles.optJSONObject(i) ?: continue
                val subUrl = sub.optString("url")
                if (subUrl.isEmpty()) continue
                tracks.add(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                        .setMimeType(MediaOptions.subtitleMime(subUrl, sub.optString("mimeType")))
                        .setLabel(sub.optString("name", "外挂字幕"))
                        .setLanguage(sub.optString("language", "zh"))
                        .setSelectionFlags(if (i == subtitles.length() - 1) C.SELECTION_FLAG_DEFAULT else 0)
                        .build(),
                )
            }
        }
        item.setSubtitleConfigurations(tracks)
        if (!usingLocalClearKey && opts != null) {
            val drm = opts.optJSONObject("drm")
            val scheme = if (drm == null) {
                opts.optString("drmScheme")
            } else {
                drm.optString("scheme", drm.optString("type"))
            }
            val license = if (drm == null) {
                opts.optString("drmLicenseUrl")
            } else {
                drm.optString("licenseUrl", drm.optString("licenseUri"))
            }
            if (scheme.isNotEmpty()) {
                val uuid = Util.getDrmUuid(scheme)
                if (uuid == null || !Cms.isHttp(license)) {
                    throw IllegalArgumentException("来源缺少有效DRM许可配置")
                }
                val licenseHeaders = LinkedHashMap<String, String>()
                val drmHeaders = drm?.optJSONObject("headers")
                if (drmHeaders != null) {
                    MediaOptions.headers(licenseHeaders, drmHeaders)
                }
                item.setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(uuid)
                        .setLicenseUri(license)
                        .setLicenseRequestHeaders(licenseHeaders)
                        .build(),
                )
            }
        }
        return item.build()
    }
}
