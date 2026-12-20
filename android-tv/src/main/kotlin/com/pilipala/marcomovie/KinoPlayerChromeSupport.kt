// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

/**
 * Pure formatting, HUD visibility policy, and custom Liquid-Glass overlay glyph views extracted
 * from [PlayerChrome].
 */
object KinoPlayerChromeSupport {

    private val LOADING_SIZE_TAG_PATTERN: Pattern = Pattern.compile(
        "(?i)[\\[\\(【（]\\s*(\\d+(?:\\.\\d+)?\\s*(?:TB|GB|MB|GiB|MiB))\\s*[\\]\\)】）]"
    )
    private val LOADING_EPISODE_MARKER_PATTERN: Pattern = Pattern.compile(
        "(?i)(第\\s*\\d+\\s*[集话期]|(?:^|[^a-z0-9])(S\\d{1,2}E\\d{1,3}|EP?\\d{1,3})(?:$|[^a-z0-9]))"
    )
    private val LOADING_RAW_RELEASE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:\\.(?:mkv|mp4|m4v|avi|ts|m2ts|mov|webm|flv)(?:$|[^a-z0-9])|" +
            "(?:^|[^a-z0-9])(?:web[-.]?dl|webrip|bluray|remux|2160p|1080p|720p|" +
            "h\\.?265|h\\.?264|x265|x264|hevc|ddp\\d|atmos|hdr10)(?:$|[^a-z0-9]))"
    )
    private val NUMERIC_ENTITY_PATTERN: Pattern = Pattern.compile("&#(x[0-9a-fA-F]+|[0-9]+);")
    private val TRAILING_MEDIA_EXT_REGEX = Regex("(?i)\\.(?:mkv|mp4|m4v|avi|ts|m2ts|mov|webm|flv)$")
    private val WHITESPACE_REGEX = Regex("\\s+")

    @JvmStatic
    fun isGenericEpisodeLabel(ep: String?): Boolean {
        if (ep == null) return false
        return "正片" == ep ||
            "HD".equals(ep, ignoreCase = true) ||
            "4K".equals(ep, ignoreCase = true) ||
            "1080P".equals(ep, ignoreCase = true) ||
            "超清" == ep
    }

    @JvmStatic
    fun formatStyle1HeaderTitle(
        videoTitle: String?,
        episodeName: String?,
        @Suppress("UNUSED_PARAMETER") siteName: String?,
        @Suppress("UNUSED_PARAMETER") lineName: String?
    ): String {
        val base = videoTitle?.trim().orEmpty()
        val ep = episodeName?.trim().orEmpty()
        val sb = StringBuilder()
        if (base.isNotEmpty()) sb.append(base)
        if (ep.isNotEmpty() && !ep.equals(base, ignoreCase = true)) {
            if (!isGenericEpisodeLabel(ep) || sb.isEmpty()) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append(ep)
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun addUniqueBadgeLabel(out: MutableList<String>, label: String?) {
        if (label.isNullOrEmpty()) return
        for (existing in out) {
            if (existing.equals(label, ignoreCase = true)) return
        }
        out.add(label)
    }

    @JvmStatic
    fun findChannelEnrichedAudio(trackBadges: List<String>?, baseAudioLabel: String?): String {
        if (trackBadges == null || baseAudioLabel == null) return ""
        val baseUpper = baseAudioLabel.uppercase(Locale.ROOT)
        for (raw in trackBadges) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val upper = trimmed.uppercase(Locale.ROOT)
            if (upper == baseUpper) continue
            if (upper.startsWith("$baseUpper ") && !upper.contains("ATMOS")) {
                return trimmed
            }
        }
        return ""
    }

    @JvmStatic
    fun isExtraAudioBadge(raw: String?): Boolean {
        if (raw == null) return false
        val u = raw.trim().uppercase(Locale.ROOT)
        return u.startsWith("DTS") ||
            u.startsWith("DOLBY AUDIO") ||
            u.startsWith("DD+") ||
            u.startsWith("DD ") ||
            "DD" == u ||
            u.startsWith("DD5") ||
            u.startsWith("AC3") ||
            u.startsWith("OPUS") ||
            u.startsWith("LPCM") ||
            u.startsWith("PCM") ||
            u.startsWith("MP3")
    }

    @JvmStatic
    fun isEngineBadge(raw: String?): Boolean {
        if (raw == null) return false
        val t = raw.trim()
        return t.startsWith("MPV") ||
            "原生播放" == t ||
            "IJK 播放" == t ||
            "软解播放" == t ||
            "系统播放" == t
    }

    @JvmStatic
    fun formatResolutionSubline(width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return ""
        val maxDim = max(width, height)
        val tier = when {
            maxDim >= 7000 -> "8K"
            maxDim >= 3600 -> "4K"
            maxDim >= 2400 -> "2K"
            maxDim >= 1800 -> "1080P"
            maxDim >= 1200 -> "720P"
            else -> "SD"
        }
        return "${width}×${height} · $tier"
    }

    @JvmStatic
    fun resolveLoadingCardMaxWidthPx(
        containerWidth: Int,
        sideMarginPx: Int,
        minWidthPx: Int,
        maxCapPx: Int
    ): Int {
        val safeCap = max(1, maxCapPx)
        val safeMin = max(1, min(minWidthPx, safeCap))
        if (containerWidth <= 0) return safeCap
        val available = max(1, containerWidth - max(0, sideMarginPx) * 2)
        return max(min(safeMin, available), min(safeCap, available))
    }

    @JvmStatic
    fun decodeDisplayEntities(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        if (raw.indexOf('&') < 0) return raw
        var s = raw
            .replace("& -39;", "'")
            .replace("&#-39;", "'")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&#X27;", "'")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
        if (s.indexOf("&#") >= 0) {
            val m = NUMERIC_ENTITY_PATTERN.matcher(s)
            val sb = StringBuffer()
            while (m.find()) {
                try {
                    val tok = m.group(1) ?: continue
                    val code = if (tok.startsWith("x") || tok.startsWith("X")) {
                        tok.substring(1).toInt(16)
                    } else {
                        tok.toInt(10)
                    }
                    // Guard against invalid UTF-16 surrogate codepoints (0xD800..0xDFFF)
                    if (code in 32..0x10FFFF && code !in 0xD800..0xDFFF) {
                        m.appendReplacement(
                            sb,
                            Matcher.quoteReplacement(String(Character.toChars(code)))
                        )
                    }
                } catch (_: Throwable) {
                }
            }
            m.appendTail(sb)
            s = sb.toString()
        }
        return s
    }

    @JvmStatic
    fun formatLoadingSubtitle(videoTitle: String?, episodeName: String?): String {
        val title = videoTitle?.trim().orEmpty()
        val ep = episodeName?.trim().orEmpty()
        val out = if (ep.isEmpty() || ep.equals(title, ignoreCase = true) || isGenericEpisodeLabel(ep)) {
            title
        } else {
            val rawFilename = ep.length > 26 || LOADING_RAW_RELEASE_PATTERN.matcher(ep).find()
            if (rawFilename) {
                val epMarker = extractEpisodeMarker(ep)
                val sizeTag = extractSizeTag(ep)
                when {
                    title.isNotEmpty() -> when {
                        epMarker.isNotEmpty() -> "$title · $epMarker"
                        sizeTag.isNotEmpty() -> "$title · $sizeTag"
                        else -> title
                    }
                    epMarker.isNotEmpty() ->
                        if (sizeTag.isEmpty()) epMarker else "$epMarker · $sizeTag"
                    else -> {
                        val cleaned = LOADING_SIZE_TAG_PATTERN
                            .matcher(ep)
                            .replaceAll(" ")
                            .replace(TRAILING_MEDIA_EXT_REGEX, "")
                            .replace(WHITESPACE_REGEX, " ")
                            .trim()
                        cleaned.ifEmpty { ep }
                    }
                }
            } else {
                if (title.isEmpty()) ep else "$title · $ep"
            }
        }
        return clampLoadingText(out, 34)
    }

    @JvmStatic
    fun extractEpisodeMarker(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val m = LOADING_EPISODE_MARKER_PATTERN.matcher(raw)
        if (!m.find()) return ""
        val g2 = m.group(2)
        val token = if (!g2.isNullOrEmpty()) g2 else m.group(1)
        return token?.replace(WHITESPACE_REGEX, "")?.uppercase(Locale.ROOT).orEmpty()
    }

    @JvmStatic
    fun extractSizeTag(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val m = LOADING_SIZE_TAG_PATTERN.matcher(raw)
        if (!m.find()) return ""
        return m.group(1)?.replace(WHITESPACE_REGEX, "")?.uppercase(Locale.ROOT).orEmpty()
    }

    @JvmStatic
    fun clampLoadingText(text: String?, maxChars: Int): String {
        if (text == null) return ""
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed
        return trimmed.substring(0, max(1, maxChars - 1)).trim() + "…"
    }

    @JvmStatic
    fun shouldSuppressLiveHudRedraws(
        tvDevice: Boolean,
        hdrSurfaceActive: Boolean,
        controlsVisible: Boolean
    ): Boolean = tvDevice && hdrSurfaceActive && !controlsVisible

    @JvmStatic
    fun shouldShowTvTopRightHud(
        tvDevice: Boolean,
        hudEnabled: Boolean,
        miniMode: Boolean,
        controlsVisible: Boolean
    ): Boolean = tvDevice && hudEnabled && !miniMode && !controlsVisible

    @JvmStatic
    fun resolveProgressOnlyMode(
        requestedProgressOnly: Boolean,
        @Suppress("UNUSED_PARAMETER") slimProgressEnabled: Boolean
    ): Boolean = requestedProgressOnly

    @JvmStatic
    fun shouldShowSlimProgressBar(
        controlsVisible: Boolean,
        miniMode: Boolean,
        live: Boolean,
        prepared: Boolean,
        durationMs: Int,
        slimProgressEnabled: Boolean
    ): Boolean = !controlsVisible && !miniMode && !live && prepared && durationMs > 0 && slimProgressEnabled

    @JvmStatic
    fun shouldBringTopRightHudToFront(
        showHud: Boolean,
        wasHudHidden: Boolean,
        suppressLiveHud: Boolean,
        isTopMost: Boolean
    ): Boolean = showHud && (wasHudHidden || (!suppressLiveHud && !isTopMost))

    @JvmStatic
    fun shouldRefreshHudText(
        previous: String?,
        current: String?,
        hasDisplayedText: Boolean
    ): Boolean = !hasDisplayedText || previous != current

    data class ArtisticTitleBarLayout(
        val hasUsableBar: Boolean,
        val topBottomBarPx: Int,
        val sideBarPx: Int,
        val maxLogoWidthPx: Int,
        val maxLogoHeightPx: Int,
        val maxTextWidthPx: Int,
        val maxTextHeightPx: Int,
        val marginHorizontalPx: Int,
        val marginVerticalPx: Int,
    )

    /**
     * Computes whether the video leaves a usable letterbox/pillarbox black bar and dynamically
     * fits the artistic title bounds and margins strictly inside that black bar so it never
     * bleeds into the active video frame.
     */
    @JvmStatic
    fun computeArtisticTitleBarLayout(
        screenW: Int,
        screenH: Int,
        renderedW: Int,
        renderedH: Int,
        sizeOption: Int,
        density: Float,
    ): ArtisticTitleBarLayout {
        val d = max(1f, density)
        val clampedSize = sizeOption.coerceIn(0, 2)
        val topBarPx =
            if (screenH > 0 && renderedH > 0 && renderedH < screenH) {
                max(0, (screenH - renderedH) / 2)
            } else {
                0
            }
        val sideBarPx =
            if (screenW > 0 && renderedW > 0 && renderedW < screenW) {
                max(0, (screenW - renderedW) / 2)
            } else {
                0
            }
        val minTopBarPx = max(Math.round(26f * d), Math.round(screenH * 0.048f))
        val minSideBarPx = max(Math.round(96f * d), Math.round(screenW * 0.09f))
        val hasTopBar = screenH > 0 && topBarPx >= minTopBarPx
        val hasSideBar = screenW > 0 && sideBarPx >= minSideBarPx
        val hasUsableBar = hasTopBar || hasSideBar
        val barScale = when (clampedSize) {
            0 -> 0.72f
            2 -> 1.00f
            else -> 0.86f
        }
        val baseMargin = Math.round(22f * d)
        if (hasTopBar) {
            val padY = Math.round(topBarPx * 0.14f).coerceIn(Math.round(4f * d), Math.round(12f * d))
            val availH = max(Math.round(18f * d), topBarPx - padY * 2)
            val targetH = Math.round(availH * barScale).coerceIn(Math.round(18f * d), availH)
            val marginY = max(padY, (topBarPx - targetH) / 2)
            val maxScreenW = if (screenW > 0) Math.round(screenW * 0.36f) else Math.round(360f * d)
            val maxLogoW = min(maxScreenW, max(Math.round(targetH * 3.8f), Math.round(96f * d)))
            val maxTextW = min(maxScreenW, max(Math.round(targetH * 4.8f), Math.round(140f * d)))
            return ArtisticTitleBarLayout(
                hasUsableBar = true,
                topBottomBarPx = topBarPx,
                sideBarPx = sideBarPx,
                maxLogoWidthPx = maxLogoW,
                maxLogoHeightPx = targetH,
                maxTextWidthPx = maxTextW,
                maxTextHeightPx = targetH,
                marginHorizontalPx = baseMargin,
                marginVerticalPx = marginY,
            )
        }
        if (hasSideBar) {
            val padX = Math.round(sideBarPx * 0.10f).coerceIn(Math.round(6f * d), Math.round(18f * d))
            val availW = max(Math.round(64f * d), sideBarPx - padX * 2)
            val targetW = Math.round(availW * barScale).coerceIn(Math.round(64f * d), availW)
            val desiredH = Math.round((32 + 16 * clampedSize) * d)
            val maxSideH = max(Math.round(20f * d), Math.round(targetW * 0.45f))
            val targetH = min(desiredH, maxSideH)
            val marginX = max(padX, (sideBarPx - targetW) / 2)
            return ArtisticTitleBarLayout(
                hasUsableBar = true,
                topBottomBarPx = topBarPx,
                sideBarPx = sideBarPx,
                maxLogoWidthPx = targetW,
                maxLogoHeightPx = targetH,
                maxTextWidthPx = targetW,
                maxTextHeightPx = targetH,
                marginHorizontalPx = marginX,
                marginVerticalPx = baseMargin,
            )
        }
        val fallbackLogoW = Math.round((96 + 48 * clampedSize) * d)
        val fallbackH = Math.round((32 + 16 * clampedSize) * d)
        val fallbackTextW = Math.round((160 + 60 * clampedSize) * d)
        return ArtisticTitleBarLayout(
            hasUsableBar = false,
            topBottomBarPx = topBarPx,
            sideBarPx = sideBarPx,
            maxLogoWidthPx = fallbackLogoW,
            maxLogoHeightPx = fallbackH,
            maxTextWidthPx = fallbackTextW,
            maxTextHeightPx = fallbackH,
            marginHorizontalPx = baseMargin,
            marginVerticalPx = baseMargin,
        )
    }

    @JvmStatic
    fun logoOption(value: Int, fallback: Int): Int =
        if (value in 0..2) value else fallback

    @JvmStatic
    fun logoGravity(position: Int): Int = when (position) {
        1 -> Gravity.LEFT or Gravity.BOTTOM
        2 -> Gravity.RIGHT or Gravity.BOTTOM
        else -> Gravity.LEFT or Gravity.TOP
    }
}

/** Subtle unobtrusive frosted pause circle shown when TV pauses without opening HUD. */
class KinoMinimalPauseBadge(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = min(w, h) * 0.5f
        paint.style = Paint.Style.FILL
        paint.color = 0x99141822.toInt()
        canvas.drawCircle(cx, cy, r - 1f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1.2f, r * 0.045f)
        paint.color = 0x38FFFFFF
        canvas.drawCircle(cx, cy, r - paint.strokeWidth, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xF2FFFFFF.toInt()
        val bw = r * 0.17f
        val bh = r * 0.33f
        val gap = r * 0.12f
        val cr = r * 0.07f
        rect.set(cx - gap - bw, cy - bh, cx - gap, cy + bh)
        canvas.drawRoundRect(rect, cr, cr, paint)
        rect.set(cx + gap, cy - bh, cx + gap + bw, cy + bh)
        canvas.drawRoundRect(rect, cr, cr, paint)
    }
}

/** Center playback state glyph (loading ring / pause bars / play triangle). */
class KinoStateGlyph(
    private val host: MainActivity
) : View(host) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val barRect = RectF()
    private val playPath = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        paint.color = 0x99303034.toInt()
        canvas.drawCircle(cx, cy, w * 0.5f, paint)
        paint.color = MainActivity.WHITE
        if (!host.prepared) {
            paint.strokeWidth = host.dp(3f).toFloat()
            paint.style = Paint.Style.STROKE
            canvas.drawCircle(cx, cy, host.dp(12f).toFloat(), paint)
            paint.style = Paint.Style.FILL
            return
        }
        if (host.playing) {
            barRect.set(
                cx - host.dp(10f),
                cy - host.dp(13f),
                cx - host.dp(3f),
                cy + host.dp(13f)
            )
            canvas.drawRoundRect(barRect, host.dp(2f).toFloat(), host.dp(2f).toFloat(), paint)
            barRect.set(
                cx + host.dp(3f),
                cy - host.dp(13f),
                cx + host.dp(10f),
                cy + host.dp(13f)
            )
            canvas.drawRoundRect(barRect, host.dp(2f).toFloat(), host.dp(2f).toFloat(), paint)
        } else {
            val p = playPath
            p.rewind()
            p.moveTo(cx - host.dp(8f), cy - host.dp(14f))
            p.lineTo(cx + host.dp(15f), cy)
            p.lineTo(cx - host.dp(8f), cy + host.dp(14f))
            p.close()
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = host.dp(3f).toFloat()
            paint.style = Paint.Style.FILL_AND_STROKE
            canvas.drawPath(p, paint)
            paint.style = Paint.Style.FILL
        }
    }
}

/** Monochrome Liquid-Glass padlock glyph for player lock toggle. */
class KinoPadlockGlyph(
    private val host: MainActivity,
    private val closed: Boolean,
    private val color: Int
) : View(host) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val stroke = max(host.dp(1.6f).toFloat(), w * 0.105f)
        paint.reset()
        paint.isAntiAlias = true
        paint.color = color
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        val bodyW = w * 0.68f
        val bodyH = h * 0.48f
        val bodyLeft = cx - bodyW * 0.5f
        val bodyTop = h * 0.44f
        rect.set(bodyLeft, bodyTop, bodyLeft + bodyW, bodyTop + bodyH)
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(rect, w * 0.14f, w * 0.14f, paint)

        val shackleW = bodyW * 0.62f
        val shackleLeft = cx - shackleW * 0.5f
        val shackleTop = if (closed) h * 0.13f else h * 0.08f
        rect.set(shackleLeft, shackleTop, shackleLeft + shackleW, shackleTop + shackleW)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        if (closed) {
            canvas.drawArc(rect, 180f, 180f, false, paint)
            canvas.drawLine(shackleLeft, shackleTop + shackleW * 0.5f, shackleLeft, bodyTop, paint)
            canvas.drawLine(
                shackleLeft + shackleW,
                shackleTop + shackleW * 0.5f,
                shackleLeft + shackleW,
                bodyTop,
                paint
            )
        } else {
            canvas.drawArc(rect, 195f, 165f, false, paint)
            canvas.drawLine(
                shackleLeft + shackleW,
                shackleTop + shackleW * 0.5f,
                shackleLeft + shackleW,
                bodyTop,
                paint
            )
        }

        paint.style = Paint.Style.FILL
        paint.color = 0xFF181A22.toInt()
        canvas.drawCircle(cx, bodyTop + bodyH * 0.48f, max(1.2f, w * 0.075f), paint)
    }
}
