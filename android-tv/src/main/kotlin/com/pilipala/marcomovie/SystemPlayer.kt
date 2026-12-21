// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoLanServerRuntime
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.Objects
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.max

/** Optional Android system backend. It owns no ExoPlayer instance or public files. */
class SystemPlayer(host: Context) : MoviePlayer(host, false) {
    private val sysContext: Context = host.applicationContext
    private val sysMain = Handler(Looper.getMainLooper())
    private val audio: AudioManager? = sysContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val captionFiles = ArrayList<File>()
    private val externalTracks = HashSet<Int>()

    private var nativePlayer: MediaPlayer? = null
    private var sysPreparedListener: OnPreparedListener? = null
    private var sysCompletionListener: OnCompletionListener? = null
    private var sysSizeListener: OnVideoSizeChangedListener? = null
    private var sysErrorListener: OnErrorListener? = null
    private var sysSubtitleListener: SubtitleListener? = null
    private var sysCueListener: CueListener? = null
    private var prepared = false
    private var focusHeld = false
    @Volatile private var sysReleased = false
    @Volatile private var sysPrepareStarted = 0L
    @Volatile private var sysFirstFrameMs = -1L
    @Volatile private var sysCurrentSurface: Surface? = null
    @Volatile private var firstFrameRenderedOnCurrentSurface = false
    @Volatile private var sysHasVideoTrack: Boolean? = null
    private var width = 0
    private var height = 0
    private var captionVersion = 0
    private var speed = 1f
    @Volatile private var sysLastError = ""
    private var mediaUri: Uri? = null
    private var sysHeaders: Map<String, String> = Collections.emptyMap()
    private var sysOptions = JSONObject()
    @Volatile private var systemPendingSeekGen = 0L

    private val focusChange = AudioManager.OnAudioFocusChangeListener { change ->
        if (sysReleased || nativePlayer == null) return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> onMain<Unit?> {
                if (!sysReleased) nativePlayer?.setVolume(0.2f, 0.2f)
                null
            }
            AudioManager.AUDIOFOCUS_GAIN -> onMain<Unit?> {
                if (!sysReleased) nativePlayer?.setVolume(1f, 1f)
                null
            }
        }
    }

    init {
        onMain<Unit?> {
            val mp = MediaPlayer()
            nativePlayer = mp
            mp.setOnSeekCompleteListener { player ->
                if (!sysReleased && prepared) {
                    val actual = max(0, player.currentPosition)
                    confirmSeekCompleted(systemPendingSeekGen)
                    observeSeekPosition(actual.toLong())
                }
            }
            mp.setOnPreparedListener { player ->
                if (sysReleased) return@setOnPreparedListener
                prepared = true
                val detectedVideo = detectVideoTrackPresent(player)
                sysHasVideoTrack = detectedVideo
                notifyFileOpened()
                notifyVideoTrackPresence(detectedVideo)
                sysPreparedListener?.onPrepared(this@SystemPlayer)
                val tracks = sysOptions.optJSONArray("subtitles")
                if (tracks != null) {
                    for (i in 0 until tracks.length()) {
                        val track = tracks.optJSONObject(i) ?: continue
                        val url = track.optString("url")
                        if (url.isEmpty()) continue
                        try {
                            addExternalSubtitle(
                                Uri.parse(url),
                                track.optString("name", "外挂字幕"),
                                MediaOptions.subtitleMime(url, track.optString("mimeType"))
                            )
                        } catch (_: RuntimeException) {
                            sysLastError = "系统播放器仅支持外挂SRT字幕；其他格式请选择Media3"
                        }
                    }
                }
            }
            mp.setOnCompletionListener {
                if (!sysReleased) sysCompletionListener?.onCompletion(this@SystemPlayer)
            }
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (sysReleased) return@setOnVideoSizeChangedListener
                width = w
                height = h
                sysSizeListener?.onVideoSizeChanged(this@SystemPlayer, w, h)
            }
            mp.setOnInfoListener { _, what, _ ->
                if (sysReleased) return@setOnInfoListener false
                when (what) {
                    MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                        val surface = sysCurrentSurface
                        if (surface != null && surface.isValid) {
                            val elapsed = if (sysPrepareStarted > 0L) {
                                max(0L, SystemClock.elapsedRealtime() - sysPrepareStarted)
                            } else {
                                0L
                            }
                            if (sysFirstFrameMs < 0L) sysFirstFrameMs = elapsed
                            firstFrameRenderedOnCurrentSurface = true
                            notifyFirstFrameRendered(surface, sysFirstFrameMs)
                        }
                    }
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> if (prepared) notifyBufferingChanged(true, -1)
                    MediaPlayer.MEDIA_INFO_BUFFERING_END -> notifyBufferingChanged(false, 100)
                }
                false
            }
            mp.setOnErrorListener { _, what, extra ->
                if (sysReleased) return@setOnErrorListener true
                prepared = false
                sysLastError = "SYSTEM_${what}_$extra"
                sysErrorListener == null || sysErrorListener!!.onError(this@SystemPlayer, what, extra)
            }
            mp.setOnTimedTextListener { _, text ->
                if (!sysReleased) caption(text?.text ?: "")
            }
            if (Build.VERSION.SDK_INT >= 28) Api28SubtitleHelper.attach(this@SystemPlayer)
            null
        }
    }

    private object Api28SubtitleHelper {
        fun attach(owner: SystemPlayer) {
            owner.nativePlayer?.setOnSubtitleDataListener({ player, data ->
                if (owner.released || data == null) return@setOnSubtitleDataListener
                val tracks = player.trackInfo
                val index = data.trackIndex
                if (index < 0 || index >= tracks.size) return@setOnSubtitleDataListener
                val mime = mime(tracks[index])
                if (!textMime(mime)) return@setOnSubtitleDataListener
                val text = String(data.data, StandardCharsets.UTF_8)
                owner.caption(plainCaption(text))
                val version = owner.captionVersion
                owner.main.postDelayed({
                    if (!owner.released && owner.prepared && version == owner.captionVersion) {
                        owner.caption("")
                    }
                }, max(100L, data.durationUs / 1000L))
            }, owner.main)
        }
    }

    override fun networkSpeedBytesPerSec(): Long = -1L

    override fun setAudioAttributes(attributes: AudioAttributes?) {
        onMain<Unit?> {
            check()
            nativePlayer?.setAudioAttributes(attributes)
            null
        }
    }

    override fun setDataSource(ignored: Context?, uri: Uri?, requestHeaders: Map<String, String>?) {
        if (uri == null) return
        onMain<Unit?> {
            check()
            mediaUri = uri
            sysHeaders = Collections.unmodifiableMap(LinkedHashMap(requestHeaders ?: emptyMap()))
            nativePlayer?.setDataSource(sysContext, uri, sysHeaders)
            null
        }
    }

    private fun detectVideoTrackPresent(player: MediaPlayer): Boolean {
        if (width > 0 && height > 0) return true
        try {
            if (player.videoWidth > 0 && player.videoHeight > 0) return true
        } catch (_: Throwable) {
        }
        try {
            val info = player.trackInfo
            if (info != null) {
                for (track in info) {
                    if (track != null && track.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                        return true
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    override fun setSurface(surface: Surface?) {
        onMain<Unit?> {
            if (sysReleased || nativePlayer == null) {
                if (surface == null) {
                    sysCurrentSurface = null
                    firstFrameRenderedOnCurrentSurface = false
                    return@onMain null
                }
                check()
            }
            if (surface !== sysCurrentSurface) {
                sysCurrentSurface = surface
                firstFrameRenderedOnCurrentSurface = false
            }
            nativePlayer?.setSurface(surface)
            null
        }
    }

    override fun setOnPreparedListener(listener: OnPreparedListener?) {
        onMain<Unit?> { sysPreparedListener = listener; null }
    }

    override fun setOnCompletionListener(listener: OnCompletionListener?) {
        onMain<Unit?> { sysCompletionListener = listener; null }
    }

    override fun setOnVideoSizeChangedListener(listener: OnVideoSizeChangedListener?) {
        onMain<Unit?> { sysSizeListener = listener; null }
    }

    override fun setOnErrorListener(listener: OnErrorListener?) {
        onMain<Unit?> { sysErrorListener = listener; null }
    }

    override fun setSubtitleListener(listener: SubtitleListener?) {
        onMain<Unit?> { sysSubtitleListener = listener; null }
    }

    override fun setCuesListener(listener: CueListener?) {
        onMain<Unit?> { sysCueListener = listener; null }
    }

    override fun setOptions(metadata: JSONObject?) {
        onMain<Unit?> {
            check()
            sysOptions = if (metadata != null) JSONObject(metadata.toString()) else JSONObject()
            val drm = sysOptions.optJSONObject("drm")
            val scheme = drm?.optString("scheme", drm.optString("type")) ?: sysOptions.optString("drmScheme")
            if (scheme.isNotEmpty()) throw IllegalArgumentException("此DRM来源请使用Media3播放器")
            null
        }
    }

    override fun prepareAsync() {
        onMain<Unit?> {
            check()
            prepared = false
            resetSeekClockState()
            systemPendingSeekGen = 0L
            sysFirstFrameMs = -1L
            firstFrameRenderedOnCurrentSurface = false
            sysHasVideoTrack = null
            sysPrepareStarted = SystemClock.elapsedRealtime()
            nativePlayer?.prepareAsync()
            null
        }
    }

    override fun start() {
        onMain<Unit?> {
            check()
            if (audio != null && !focusHeld) {
                @Suppress("DEPRECATION")
                focusHeld = audio.requestAudioFocus(
                    focusChange, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN
                ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            nativePlayer?.start()
            notifyPlayIntent(true)
            null
        }
    }

    override fun pause() {
        onMain<Unit?> {
            val mp = nativePlayer
            if (!sysReleased && prepared && mp != null && mp.isPlaying) mp.pause()
            notifyPlayIntent(false)
            null
        }
    }

    override fun seekTo(position: Int) {
        onMain<Unit?> {
            check()
            val mp = nativePlayer
            if (prepared && mp != null) {
                val clamped = max(0, position)
                val prePos = max(0, mp.currentPosition)
                systemPendingSeekGen = beginSeek(clamped, prePos)
                mp.seekTo(clamped)
            }
            caption("")
            null
        }
    }

    override fun isPlaying(): Boolean = onMain {
        val mp = nativePlayer
        !sysReleased && prepared && mp != null && mp.isPlaying
    }

    override fun getCurrentPosition(): Int = onMain {
        val mp = nativePlayer
        if (sysReleased || !prepared || mp == null) 0 else max(0, mp.currentPosition)
    }

    override fun getDuration(): Int = onMain {
        val mp = nativePlayer
        if (sysReleased || !prepared || mp == null) 0 else max(0, mp.duration)
    }

    override fun videoResolution(): String = onMain {
        if (sysReleased || width <= 0 || height <= 0) "分辨率未知"
        else KinoSystemPlayerMetadataAndBadgeSupport.formatVideoResolution(
            width, height, detectVideoRangeOrCodecLabel(), detectAudioLabel()
        )
    }

    override fun activeVideoMimeType(): String = onMain {
        if (sysReleased || !prepared) return@onMain ""
        try {
            val info = nativePlayer?.trackInfo ?: return@onMain ""
            for (track in info) {
                if (track == null || track.trackType != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) continue
                val fmt = track.format ?: continue
                val m = fmt.getString(MediaFormat.KEY_MIME)
                if (!m.isNullOrEmpty()) return@onMain m
            }
        } catch (_: Throwable) {
        }
        ""
    }

    override fun isHdrVideo(): Boolean = onMain {
        if (sysReleased || !prepared) return@onMain false
        try {
            val info = nativePlayer?.trackInfo ?: emptyArray()
            for (track in info) {
                if (track == null || track.trackType != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) continue
                val fmt = track.format ?: continue
                val m = fmt.getString(MediaFormat.KEY_MIME)
                if (m != null && m.lowercase(Locale.ROOT).contains("dolby-vision")) return@onMain true
                if (Build.VERSION.SDK_INT >= 24) {
                    if (fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        val tr = fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                        if (tr == MediaFormat.COLOR_TRANSFER_ST2084 || tr == MediaFormat.COLOR_TRANSFER_HLG) {
                            return@onMain true
                        }
                    }
                    if (fmt.containsKey(MediaFormat.KEY_COLOR_STANDARD) &&
                        fmt.getInteger(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT2020
                    ) {
                        return@onMain true
                    }
                }
            }
        } catch (_: Throwable) {
        }
        KinoSystemPlayerMetadataAndBadgeSupport.isHdrFromMetadata(width, height, combinedMetadataLower())
    }

    private fun combinedMetadataLower(): String =
        KinoSystemPlayerMetadataAndBadgeSupport.combinedMetadataLower(sysOptions, mediaUri)

    private fun detectVideoRangeOrCodecLabel(): String {
        var codecLabel = ""
        try {
            if (prepared) {
                val info = nativePlayer?.trackInfo ?: emptyArray()
                for (track in info) {
                    if (track == null || track.trackType != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) continue
                    val fmt = track.format ?: continue
                    val ml = fmt.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
                    if (ml.contains("dolby-vision")) return "DOLBY VISION"
                    if (Build.VERSION.SDK_INT >= 24 && fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        val tr = fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                        if (tr == MediaFormat.COLOR_TRANSFER_ST2084) return "HDR10"
                        if (tr == MediaFormat.COLOR_TRANSFER_HLG) return "HLG HDR"
                    }
                    codecLabel = when {
                        ml.contains("hevc") || ml.contains("h265") -> "HEVC"
                        ml.contains("av01") || ml.contains("av1") -> "AV1"
                        ml.contains("avc") || ml.contains("h264") -> "H.264"
                        else -> codecLabel
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return KinoSystemPlayerMetadataAndBadgeSupport.detectVideoRangeOrCodecFromMeta(
            combinedMetadataLower(), codecLabel
        )
    }

    private fun detectAudioLabel(): String {
        try {
            if (prepared) {
                val mp = nativePlayer ?: return ""
                val info = mp.trackInfo ?: return ""
                val sel = mp.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                var chosen = if (sel in info.indices) info[sel] else null
                if (chosen == null) {
                    chosen = info.firstOrNull {
                        it != null && it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                    }
                }
                val fmt = chosen?.format
                if (fmt != null) {
                    val ml = fmt.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
                    val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else 0
                    val label = KinoSystemPlayerMetadataAndBadgeSupport.formatAudioLabel(ml, ch)
                    if (label.isNotEmpty()) return label
                }
            }
        } catch (_: Throwable) {
        }
        return ""
    }

    override fun getVideoWidth(): Int = onMain { if (sysReleased) 0 else width }

    override fun getVideoHeight(): Int = onMain { if (sysReleased) 0 else height }

    override fun getAudioSessionId(): Int = onMain {
        if (sysReleased) return@onMain 0
        try {
            nativePlayer?.audioSessionId ?: 0
        } catch (_: RuntimeException) {
            0
        }
    }

    override fun getLastError(): String = onMain { sysLastError }

    override fun getFailureMessage(code: Int): String =
        "系统播放器无法播放。可切换到 Media3 尝试内置解码扩展，或刷新线路。"

    override fun playbackInfo(): String =
        "Android 系统播放器\n${getVideoWidth()} × ${getVideoHeight()}\n系统管理解码器，不使用应用的 FFmpeg、AV1、VP9 扩展。"

    override fun getFirstFrameMs(): Long = sysFirstFrameMs

    override fun hasConfirmedVideoTrack(): Boolean? = sysHasVideoTrack

    override fun hasRenderedFirstFrameOnCurrentSurface(): Boolean = firstFrameRenderedOnCurrentSurface

    override fun videoOutputStateName(): String = when {
        sysHasVideoTrack == false -> "AUDIO_ONLY"
        firstFrameRenderedOnCurrentSurface -> "FIRST_FRAME_RENDERED"
        prepared -> "DECODER_PREPARED"
        else -> "NONE"
    }

    override fun decoderDiagnostics(): JSONObject {
        val info = JSONObject()
        try {
            info.put("engine", "system")
            info.put("width", width)
            info.put("height", height)
            info.put("first_frame_ms", sysFirstFrameMs)
            info.put("output_state", videoOutputStateName())
            sysHasVideoTrack?.let { info.put("has_video_track", it) }
            if (sysLastError.isNotEmpty()) info.put("last_error", sysLastError)
        } catch (_: Exception) {
        }
        return info
    }

    override fun setSpeed(value: Float) {
        onMain<Unit?> {
            check()
            if (value < 0.25f || value > 3f) throw IllegalArgumentException("不支持的播放速度")
            val mp = nativePlayer
            if (prepared && mp != null && Build.VERSION.SDK_INT >= 23) {
                try {
                    val wasPlaying = mp.isPlaying
                    mp.playbackParams = PlaybackParams().setSpeed(value)
                    if (!wasPlaying && mp.isPlaying) mp.pause()
                } catch (_: RuntimeException) {
                    sysLastError = "系统播放器不支持当前倍速调节，建议切换 Media3 或 MPV 内核"
                }
            }
            speed = value
            null
        }
    }

    override fun getSpeed(): Float = onMain { speed }

    override fun setRepeatOne(repeat: Boolean) {
        onMain<Unit?> {
            check()
            try {
                nativePlayer?.isLooping = repeat
            } catch (_: RuntimeException) {
            }
            null
        }
    }

    private fun safeTrackInfo(): Array<MediaPlayer.TrackInfo?> {
        if (!prepared) return emptyArray()
        return try {
            nativePlayer?.trackInfo ?: emptyArray()
        } catch (_: RuntimeException) {
            emptyArray()
        }
    }

    private fun safeSelectedTrack(nativeType: Int): Int {
        if (!prepared) return -1
        return try {
            nativePlayer?.getSelectedTrack(nativeType) ?: -1
        } catch (_: RuntimeException) {
            -1
        }
    }

    private fun tracks(type: Int): List<Int> {
        val matching = ArrayList<Int>()
        if (!prepared) return matching
        val info = safeTrackInfo()
        for (i in info.indices) {
            val track = info[i] ?: continue
            val nativeType = try {
                track.trackType
            } catch (_: RuntimeException) {
                continue
            }
            if (type == 1 && nativeType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                matching.add(i)
            } else if (type == 3 &&
                (nativeType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT ||
                    nativeType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE) &&
                textMime(mime(track))
            ) {
                matching.add(i)
            }
        }
        return matching
    }

    override fun trackLabels(type: Int): List<String> = onMain {
        check()
        val labels = ArrayList<String>()
        val info = safeTrackInfo()
        for (index in tracks(type)) {
            if (index !in info.indices) continue
            val track = info[index] ?: continue
            var language: String? = null
            var trackType = MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_UNKNOWN
            try {
                language = track.language
                trackType = track.trackType
            } catch (_: RuntimeException) {
            }
            val selected = safeSelectedTrack(trackType)
            labels.add(
                KinoSystemPlayerMetadataAndBadgeSupport.formatTrackLabel(
                    language, type, labels.size + 1, externalTracks.contains(index), selected == index
                )
            )
        }
        labels
    }

    override fun selectTrack(type: Int, index: Int) {
        onMain<Unit?> {
            check()
            val matching = tracks(type)
            if (index == -2 && type == 3) {
                for (nativeType in intArrayOf(
                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT,
                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                )) {
                    val selected = safeSelectedTrack(nativeType)
                    if (selected >= 0) {
                        try {
                            nativePlayer?.deselectTrack(selected)
                        } catch (_: RuntimeException) {
                        }
                    }
                }
                caption("")
                return@onMain null
            }
            val chosen = if (index == -1) 0 else index
            if (chosen !in matching.indices) return@onMain null
            try {
                nativePlayer?.selectTrack(matching[chosen])
            } catch (_: RuntimeException) {
            }
            null
        }
    }

    override fun addExternalSubtitle(subtitle: Uri?, name: String?, mime: String?) {
        val uri = subtitle ?: return
        val type = MediaOptions.subtitleMime(uri.toString(), mime)
        if ("application/x-subrip" != type) {
            throw IllegalArgumentException("系统播放器仅支持外挂SRT字幕；请选择Media3播放其他字幕格式")
        }
        onMain<Unit?> {
            check()
            if (!prepared) throw IllegalStateException("请等待视频开始播放")
            null
        }
        KinoExecutors.executeIo {
            var file: File? = null
            var posted = false
            try {
                val tmp = File.createTempFile("movie-subtitle-", ".srt", sysContext.cacheDir)
                file = tmp
                subtitleInput(uri).use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        var n: Int
                        while (input.read(buffer).also { n = it } != -1) {
                            if (sysReleased) throw InterruptedIOException("Player released")
                            total += n
                            if (total > 2 * 1024 * 1024) throw IOException("字幕文件超过2MiB")
                            out.write(buffer, 0, n)
                        }
                    }
                }
                posted = sysMain.post {
                    val mp = nativePlayer
                    if (sysReleased || !prepared || mp == null) {
                        tmp.delete()
                        return@post
                    }
                    try {
                        val before = mp.trackInfo.size
                        mp.addTimedTextSource(tmp.absolutePath, MediaPlayer.MEDIA_MIMETYPE_TEXT_SUBRIP)
                        captionFiles.add(tmp)
                        val tracks = mp.trackInfo
                        for (i in before until tracks.size) {
                            if (tracks[i].trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT) {
                                externalTracks.add(i)
                                mp.selectTrack(i)
                                break
                            }
                        }
                    } catch (unsupported: Exception) {
                        tmp.delete()
                        sysLastError = "外挂SRT字幕加载失败：${unsupported.javaClass.simpleName}"
                    }
                }
            } catch (error: Exception) {
                sysLastError = "外挂SRT字幕读取失败：${error.javaClass.simpleName}"
            } finally {
                if (!posted) file?.delete()
            }
        }
    }

    @Throws(IOException::class)
    private fun subtitleInput(uri: Uri): InputStream {
        val scheme = uri.scheme
        if ("content".equals(scheme, ignoreCase = true) || "file".equals(scheme, ignoreCase = true)) {
            return sysContext.contentResolver.openInputStream(uri)
                ?: throw FileNotFoundException("字幕文件无法读取")
        }
        if (!"https".equals(scheme, ignoreCase = true) && !"http".equals(scheme, ignoreCase = true)) {
            throw IOException("字幕地址不受支持")
        }
        var next = URL(uri.toString())
        val request = LinkedHashMap<String, String>()
        for ((k, v) in sysHeaders) {
            if (k.equals("User-Agent", ignoreCase = true) ||
                k.equals("Referer", ignoreCase = true) ||
                (mediaUri != null && Objects.equals(mediaUri?.host, uri.host))
            ) {
                request[k] = v
            }
        }
        for (i in 0 until 6) {
            val connection = ProxyAddress.openHttpConnection(next)
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = false
            for ((k, v) in request) connection.setRequestProperty(k, v)
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                if (location == null) {
                    connection.disconnect()
                    throw IOException("字幕重定向缺少地址")
                }
                val redirected = URL(next, location)
                if (redirected.protocol != "http" && redirected.protocol != "https") {
                    connection.disconnect()
                    throw IOException("字幕重定向协议不受支持")
                }
                if (!next.host.equals(redirected.host, ignoreCase = true)) {
                    val it = request.keys.iterator()
                    while (it.hasNext()) {
                        val key = it.next()
                        if (key.equals("Cookie", ignoreCase = true) || key.equals("Authorization", ignoreCase = true)) {
                            it.remove()
                        }
                    }
                }
                connection.disconnect()
                next = redirected
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                throw IOException("字幕返回HTTP $code")
            }
            val input = connection.inputStream
            return object : FilterInputStream(input) {
                @Throws(IOException::class)
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        connection.disconnect()
                    }
                }
            }
        }
        throw IOException("字幕重定向次数过多")
    }

    private fun caption(text: CharSequence?) {
        captionVersion++
        sysSubtitleListener?.text(text ?: "")
        sysCueListener?.let { listener ->
            val cues = if (text.isNullOrEmpty()) {
                emptyList()
            } else {
                listOf(Cue.Builder().setText(text).build())
            }
            listener.cues(CueGroup(cues, 0))
        }
    }

    override fun mediaBadges(): List<String> = onMain {
        if (sysReleased) ArrayList(0)
        else KinoSystemPlayerMetadataAndBadgeSupport.buildMediaBadges(
            width, height, detectVideoRangeOrCodecLabel(), detectAudioLabel()
        )
    }

    override fun release() {
        onMain<Unit?> {
            if (sysReleased) return@onMain null
            sysReleased = true
            markBaseReleased()
            prepared = false
            sysCurrentSurface = null
            firstFrameRenderedOnCurrentSurface = false
            val retiring = nativePlayer
            nativePlayer = null
            if (retiring != null) {
                RELEASE_WORKER.execute {
                    try {
                        retiring.release()
                    } catch (failure: RuntimeException) {
                        AppLog.w("SystemPlayer", "Native player release failed", failure)
                    }
                }
            }
            if (audio != null && focusHeld) {
                @Suppress("DEPRECATION")
                audio.abandonAudioFocus(focusChange)
            }
            focusHeld = false
            sysMain.removeCallbacksAndMessages(null)
            for (file in captionFiles) file.delete()
            captionFiles.clear()
            caption("")
            null
        }
    }

    override fun check() {
        if (sysReleased) throw IllegalStateException("Player released")
    }

    override fun <T> onMain(work: Callable<T>): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                work.call()
            } catch (e: RuntimeException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException(e)
            }
        }
        val job = FutureTask(work)
        if (!sysMain.post(job)) throw IllegalStateException("Main looper unavailable")
        return try {
            job.get(15, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Player call interrupted")
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is RuntimeException) throw cause
            throw IllegalStateException(cause)
        } catch (_: TimeoutException) {
            job.cancel(false)
            throw IllegalStateException("Player UI thread timed out")
        }
    }

    companion object {
        private val RELEASE_WORKER: Executor =
            KinoLanServerRuntime.openSession("kino-mediaplayer-release", 1, 32)

        private fun mime(track: MediaPlayer.TrackInfo): String = try {
            track.format?.getString(MediaFormat.KEY_MIME).orEmpty()
        } catch (_: Exception) {
            ""
        }

        private fun textMime(mime: String?): Boolean =
            KinoSystemPlayerMetadataAndBadgeSupport.isTextMime(mime)

        private fun plainCaption(text: String?): String =
            KinoSystemPlayerMetadataAndBadgeSupport.plainCaption(text)
    }
}
