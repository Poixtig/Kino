// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.poixtig.kino.hud.StartSpecBanner
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Artistic title/logo binding, spec badge pill rendering, persistent corner logo lifecycle, and
 * wall-clock / sleep-timer HUD synchronization extracted from [PlayerChrome].
 */
internal object PlayerChromeHudAndLogoSupport {
    @JvmStatic
    fun formatCardTitle(c: PlayerChrome, video: Cms.Video?, episode: Cms.Episode?): String {
        val base = video?.title?.trim() ?: ""
        val ep = episode?.name?.trim() ?: ""
        val multi = c.a.activeLine?.episodes?.size?.let { it > 1 } == true
        if (ep.isNotEmpty() && !ep.equals(base, ignoreCase = true)) {
            if (multi ||
                (ep != "正片" &&
                    !ep.equals("HD", ignoreCase = true) &&
                    !ep.equals("4K", ignoreCase = true) &&
                    !ep.equals("1080P", ignoreCase = true) &&
                    ep != "超清")
            ) {
                return if (base.isEmpty()) ep else "$base · $ep"
            }
        }
        return base.ifEmpty { ep }
    }

    private val SIZE_PREFIX_RE = Regex("""^\[\s*[0-9.]+\s*(?:GB|MB|KB|TB|G|M)\s*]\s*""", RegexOption.IGNORE_CASE)
    private val FILE_EXT_RE = Regex("""\.(?:mkv|mp4|ts|m2ts|avi|mov|flv|iso|rmvb|webm)$""", RegexOption.IGNORE_CASE)
    private val TECH_NOISE_RE = Regex(
        """(?:\[[^\]]*(?:1080p|2160p|4k|720p|remux|bluray|bdrip|web-dl|x265|x264|hevc|10bit|hdr|dts|aac|flac|jp|chs|cht|gb|mb)[^\]]*]|\b(?:2160p|1080p|720p|4k|uhd|hdr10\+?|hdr|dv|dolby|vision|remux|bluray|blu-ray|bdrip|web-dl|webrip|x265|x264|h265|h264|hevc|avc|10bit|8bit|dts-hd|dts|atmos|truehd|ac3|eac3|aac|flac|ma\.?5\.1|5\.1|7\.1|jp\.bd|gbr|theatrical|proper|repack)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val EP_NUM_RE = Regex("""(?:S\d{1,2}E(\d{1,4})|第\s*(\d{1,4})\s*[集话話回期]|\bEP?(\d{1,4})\b)""", RegexOption.IGNORE_CASE)
    private val DOT_UNDERSCORE_RE = Regex("""[._]+""")
    private val TRAILING_DASH_RE = Regex("""\s*-\s*$""")
    private val MULTI_SPACE_RE = Regex("""\s{2,}""")
    private val PURE_EP_ZH_RE = Regex("""^第?\s*\d+\s*[集话話]?$""")
    private val PURE_EP_SE_RE = Regex("""^S\d{1,2}E\d{1,4}$""", RegexOption.IGNORE_CASE)

    @JvmStatic
    fun formatEpisodeTagOnly(c: PlayerChrome, video: Cms.Video?, episode: Cms.Episode?): String {
        val base = video?.title?.trim() ?: ""
        val cleanBase = TvTitleNormalizer.cleanDisplayTitle(base)?.trim().orEmpty().ifEmpty { base }
        val rawEp = episode?.name?.trim() ?: ""
        val totalEps = c.a.activeLine?.episodes?.size ?: 0
        val multi = totalEps > 1
        val curIdx1Based = (c.a.playbackControls?.episodeIndex() ?: -1).let { if (it >= 0) it + 1 else 0 }

        // Check scraped / embedded episode metadata title first
        val metaTitle = TvEpisodeMetadata.fromSource(episode)?.title?.trim().orEmpty()
        var cleaned = SIZE_PREFIX_RE.replace(rawEp, "").trim()
        cleaned = FILE_EXT_RE.replace(cleaned, "").trim()
        val epNumMatch = EP_NUM_RE.find(cleaned)
        val epNum = epNumMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toIntOrNull()

        cleaned = TECH_NOISE_RE.replace(cleaned, " ")
            .replace(DOT_UNDERSCORE_RE, " ")
            .replace(TRAILING_DASH_RE, "")
            .replace(MULTI_SPACE_RE, " ")
            .trim()
        if (cleanBase.isNotEmpty()) {
            cleaned = cleaned.replace(cleanBase, "", ignoreCase = true)
                .replace("【】", "")
                .replace("[]", "")
                .trim(' ', '-', '·', '|', '_', '【', '】', '[', ']')
        }

        val countSuffix = if (multi) "共 ${totalEps} 集" else ""
        if (multi) {
            val numPrefix = when {
                epNum != null && epNum > 0 -> "第 ${epNum} 集"
                curIdx1Based > 0 -> "第 ${curIdx1Based} 集"
                else -> ""
            }
            val subTitle = when {
                metaTitle.isNotEmpty() && !metaTitle.equals(numPrefix, ignoreCase = true) && !metaTitle.equals(cleanBase, ignoreCase = true) -> metaTitle
                cleaned.isNotEmpty() &&
                    !cleaned.equals(cleanBase, ignoreCase = true) &&
                    !cleaned.equals(numPrefix, ignoreCase = true) &&
                    !PURE_EP_ZH_RE.matches(cleaned) &&
                    !PURE_EP_SE_RE.matches(cleaned) -> cleaned
                else -> ""
            }
            val head = when {
                numPrefix.isNotEmpty() && subTitle.isNotEmpty() -> "$numPrefix · $subTitle"
                numPrefix.isNotEmpty() -> numPrefix
                subTitle.isNotEmpty() -> subTitle
                else -> rawEp
            }
            return if (head.isNotEmpty()) "$head  ·  $countSuffix" else countSuffix
        }

        if (rawEp.isEmpty() || rawEp.equals(base, ignoreCase = true) || KinoPlayerChromeSupport.isGenericEpisodeLabel(rawEp)) {
            return ""
        }
        val singleLabel = metaTitle.ifEmpty { cleaned }
        if (singleLabel.isEmpty() || singleLabel.equals(cleanBase, ignoreCase = true)) return ""
        return singleLabel
    }

    @JvmStatic
    fun bindPlaybackArtisticTitle(c: PlayerChrome, video: Cms.Video?, episode: Cms.Episode?) {
        val a = c.a
        val serial = ++c.hudLogoSerial
        val target = c.persistentTitleLogo
        val base = video?.title?.trim() ?: ""
        var epTag = formatEpisodeTagOnly(c, video, episode)
        val rawDisplayTitle = PlayerChrome.decodeDisplayEntities(base.ifEmpty { epTag })
        val cleanedDisplayTitle =
            if (!c.isLiveStream) TvTitleNormalizer.cleanDisplayTitle(rawDisplayTitle)
            else rawDisplayTitle
        val displayTitle =
            if (!cleanedDisplayTitle.isNullOrBlank()) cleanedDisplayTitle.trim()
            else rawDisplayTitle
        epTag = PlayerChrome.decodeDisplayEntities(epTag)
        val cleanedEp =
            if (!c.isLiveStream) TvTitleNormalizer.cleanDisplayTitle(epTag) else epTag
        c.modernEpisodeLabel?.let { labelView ->
            val duplicateMovieName =
                !c.isLiveStream &&
                    cleanedEp != null &&
                    cleanedEp.trim().equals(displayTitle, ignoreCase = true)
            val showEp =
                epTag.isNotEmpty() &&
                    !epTag.equals(displayTitle, ignoreCase = true) &&
                    !epTag.equals(rawDisplayTitle, ignoreCase = true) &&
                    !duplicateMovieName
            labelView.isSingleLine = true
            labelView.ellipsize = TextUtils.TruncateAt.END
            labelView.text = if (showEp) epTag else ""
            labelView.visibility = if (showEp) View.VISIBLE else View.GONE
        }
        val yearStr = video?.year ?: ""
        val cleanYear = TvArtisticTitleView.extractFourDigitYear(yearStr)
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(displayTitle)
        val cachedLogo =
            if (!c.isLiveStream && cleanTitle.isNotEmpty()) {
                ImmersivePoster.peekResolvedLogoUrl(a, c.artworkSiteKey, video) ?: ""
            } else {
                ""
            }
        c.resolvedClearLogoUrl = cachedLogo
        target?.setTitleContent(displayTitle, "", cleanYear, cachedLogo)
        c.syncComposeChromeState()
        if (!c.isLiveStream && cachedLogo.isEmpty() && cleanTitle.isNotEmpty()) {
            val ticket = a.generation
            val itemSnap = video
            val likelySeries =
                (a.activeLine?.episodes?.size?.let { it > 1 } == true) ||
                    (video?.lines?.firstOrNull()?.episodes?.size?.let { it > 1 } == true)
            try {
                TvClearLogoResolver.LOGO_POOL.execute {
                    val resolved = try {
                        TvClearLogoResolver.resolveClearLogoSync(
                            a.applicationContext,
                            c.artworkSiteKey,
                            itemSnap,
                            cleanTitle,
                            cleanYear,
                            likelySeries
                        ) ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                    if (resolved.isEmpty()) return@execute
                    a.ui.post {
                        if (serial != c.hudLogoSerial ||
                            ticket != a.generation ||
                            a.isFinishing ||
                            a.playerChrome !== c
                        ) {
                            return@post
                        }
                        c.resolvedClearLogoUrl = resolved
                        target?.updateLogoUrl(resolved)
                        c.syncComposeChromeState()
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
        }
    }

    @JvmStatic
    fun renderBadgePills(c: PlayerChrome, badges: List<String>?) {
        val badgeRow = c.badgeRow ?: return
        if (c.modernTv) {
            badgeRow.removeAllViews()
            badgeRow.visibility = View.GONE
            return
        }
        val safeBadges = badges ?: emptyList()
        val a = c.a
        val u = PlayerChrome.modernUnit(a)
        val sig = StringBuilder()
        sig.append((u * 100f).roundToInt()).append(':').append(if (c.modernTv) '0' else '1').append(':')
        for (i in safeBadges.indices) {
            if (i > 0) sig.append('|')
            sig.append(safeBadges[i])
        }
        val nextSig = sig.toString()
        if (nextSig == c.lastBadgeSignature) return
        c.lastBadgeSignature = nextSig
        badgeRow.removeAllViews()
        val badgeUnit = u * if (c.modernTv) 0.96f else 1.12f
        val gapPx = (u * if (c.modernTv) 6.5f else 7.5f).roundToInt()
        val obsidianH = (badgeUnit * 22f).roundToInt()
        val expanded = LinkedHashSet<String>()
        for (label in safeBadges) {
            if (label.isEmpty()) continue
            for (token in KinoObsidianBadges.expandBadgeTokens(label)) {
                if (token.isNotEmpty()) expanded.add(token)
            }
        }
        var addedIdx = 0
        for (token in expanded) {
            val badge: View =
                KinoObsidianBadges.createBadgeView(a, token, obsidianH)
                    ?: TvSpecBadgeView(a, token, badgeUnit)
            val targetW = badge.layoutParams?.width?.takeIf { it > 0 } ?: -2
            val targetH = if (badge is ImageView) obsidianH else -2
            val lp = LinearLayout.LayoutParams(targetW, targetH)
            if (addedIdx > 0) lp.leftMargin = gapPx
            badgeRow.addView(badge, lp)
            addedIdx++
        }
    }

    @JvmStatic
    fun renderMobileInlineSpecBadges(c: PlayerChrome, badges: List<StartSpecBanner.Badge>?) {
        val row = c.mobileSpecBadgeRow ?: return
        val a = c.a
        row.removeAllViews()
        if (badges.isNullOrEmpty()) {
            row.visibility = View.GONE
            return
        }
        val solid = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val limit = min(3, badges.size)
        for (i in 0 until limit) {
            val b = badges[i]
            val pill = a.text(b.label, 10.5f, b.textArgb)
            pill.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            pill.isSingleLine = true
            pill.includeFontPadding = false
            pill.gravity = Gravity.CENTER
            pill.setPadding(a.dp(6f), a.dp(2f), a.dp(6f), a.dp(2f))
            val bg = a.bg(if (solid) b.solidFillArgb else b.fillArgb, 5f)
            bg.setStroke(max(1, a.dp(1f)), b.strokeArgb)
            pill.background = bg
            val lp = LinearLayout.LayoutParams(-2, -2)
            if (i > 0) lp.leftMargin = a.dp(4f)
            row.addView(pill, lp)
        }
        row.visibility = View.VISIBLE
    }

    @JvmStatic
    fun isEffectivePersistentLogo(c: PlayerChrome): Boolean =
        when (c.persistentLogoMode) {
            2 -> true
            1 -> !c.videoFillsScreen
            else -> false
        }

    @JvmStatic
    fun applyPersistentLogoSettings(c: PlayerChrome) {
        val logo = c.persistentTitleLogo ?: return
        val a = c.a
        val prefs = a.prefs ?: return
        val wasEnabled = c.persistentLogoEnabled
        c.persistentLogoMode = PlayerChrome.resolvePersistentLogoMode(prefs)
        val position =
            PlayerChrome.logoOption(prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION, 0), 0)
        val size =
            PlayerChrome.logoOption(prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE, 1), 1)
        val density = max(1f, a.resources.displayMetrics.density)
        val barLayout = KinoPlayerChromeSupport.computeArtisticTitleBarLayout(
            c.lastVideoScreenW,
            c.lastVideoScreenH,
            c.lastVideoRenderedW,
            c.lastVideoRenderedH,
            size,
            density
        )
        if (c.lastVideoScreenW > 0 && c.lastVideoScreenH > 0) {
            c.videoFillsScreen = !barLayout.hasUsableBar
        }
        c.persistentLogoEnabled = isEffectivePersistentLogo(c)
        logo.setMaxLogoBoundsPx(barLayout.maxLogoWidthPx, barLayout.maxLogoHeightPx)
        logo.setMaxTextWidthPx(barLayout.maxTextWidthPx)
        logo.setMaxTextHeightPx(barLayout.maxTextHeightPx)
        val params = FrameLayout.LayoutParams(-2, -2, PlayerChrome.logoGravity(position))
        val mx = barLayout.marginHorizontalPx
        val my = barLayout.marginVerticalPx
        params.setMargins(mx, my, mx, my)
        logo.layoutParams = params
        if (c.persistentLogoEnabled != wasEnabled) c.cornerEligible = false
        syncPersistentLogoVisibility(c)
    }

    @JvmStatic
    fun fadeCornerTitle(c: PlayerChrome) {
        val a = c.a ?: return
        val logo = c.persistentTitleLogo ?: return
        if (a.playerChrome !== c) return
        if (!c.cornerEligible || isEffectivePersistentLogo(c)) return
        if (a.reduced) {
            logo.visibility = View.GONE
        } else {
            logo.animate()
                .alpha(0f)
                .setDuration(250L)
                .withEndAction {
                    val cur = c.persistentTitleLogo
                    if (cur != null && !isEffectivePersistentLogo(c)) {
                        cur.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    @JvmStatic
    fun syncPersistentLogoVisibility(c: PlayerChrome) {
        val logo = c.persistentTitleLogo ?: return
        val a = c.a
        if (a.controlsVisible && a.playerChrome === c) c.manualHudShown = true
        val effectivePersist = isEffectivePersistentLogo(c)
        c.persistentLogoEnabled = effectivePersist
        val eligible =
            effectivePersist &&
                !a.controlsVisible &&
                a.prepared &&
                !c.quietStartup &&
                !a.miniMode &&
                (Build.VERSION.SDK_INT < 24 || !a.isInPictureInPictureMode)
        if (eligible == c.cornerEligible) {
            if (!eligible && logo.visibility != View.GONE) {
                logo.removeCallbacks(c.fadeCorner)
                logo.animate().cancel()
                logo.visibility = View.GONE
            } else if (eligible && (logo.visibility != View.VISIBLE || logo.alpha < 0.99f)) {
                logo.removeCallbacks(c.fadeCorner)
                logo.animate().cancel()
                logo.visibility = View.VISIBLE
                logo.alpha = 1f
            }
            return
        }
        c.cornerEligible = eligible
        logo.removeCallbacks(c.fadeCorner)
        logo.animate().cancel()
        logo.visibility = if (eligible) View.VISIBLE else View.GONE
        if (!eligible) return
        logo.alpha = if (a.reduced) 1f else 0f
        if (!a.reduced) logo.animate().alpha(1f).setDuration(250L).start()
    }

    @JvmStatic
    fun syncClockViews(c: PlayerChrome) {
        syncPersistentLogoVisibility(c)
        val a = c.a
        val prefs = a.prefs
        val now = c.formatWallTime()
        val timeChanged = now != c.lastWallClock
        if (timeChanged) {
            c.lastWallClock = now
        }
        if (a.isTvDevice()) {
            val hudEnabled = prefs?.getBoolean(Prefs.TV_PLAYER_TOP_RIGHT_HUD, true) ?: true
            val showHud =
                PlayerChrome.shouldShowTvTopRightHud(true, hudEnabled, a.miniMode, a.controlsVisible)
            val suppressLiveHud =
                PlayerChrome.shouldSuppressLiveHudRedraws(true, c.hdrSurfaceActive, a.controlsVisible)
            val topRightHud = c.tvTopRightHud
            if (topRightHud != null) {
                val targetVis = if (showHud) View.VISIBLE else View.GONE
                val wasHudHidden = topRightHud.visibility != View.VISIBLE
                if (topRightHud.visibility != targetVis) {
                    topRightHud.visibility = targetVis
                }
                if (showHud) {
                    val layer = a.playbackLayer
                    val isTopMost =
                        layer != null &&
                            layer.childCount > 0 &&
                            layer.getChildAt(layer.childCount - 1) === topRightHud
                    if (PlayerChrome.shouldBringTopRightHudToFront(
                            showHud, wasHudHidden, suppressLiveHud, isTopMost
                        )
                    ) {
                        topRightHud.bringToFront()
                    }
                    val needsInitialProgress =
                        wasHudHidden || (c.hudProgressView != null && c.hudProgressView.length() == 0)
                    val player = a.player
                    if (player != null && a.prepared && needsInitialProgress) {
                        val rawPos = player.getCurrentPosition()
                        val displayPos =
                            a.playbackControls?.displayPosition(rawPos) ?: rawPos
                        c.updatePlaybackHud(displayPos, player.getDuration(), c.isLiveStream)
                    }
                }
            }
            val persistentClock = c.persistentClock
            if (showHud &&
                persistentClock != null &&
                PlayerChrome.shouldRefreshHudText(
                    c.lastPersistentClockText, now, persistentClock.length() > 0
                )
            ) {
                c.lastPersistentClockText = now
                persistentClock.text = c.styledWallTime(now)
            }
            if (showHud && !suppressLiveHud) {
                syncSleepHudPill(c, SystemClock.elapsedRealtime())
            }
            val wallClock = c.wallClock
            if (wallClock != null) {
                if (a.controlsVisible && hudEnabled) {
                    if (now != c.lastWallClockText || wallClock.text.isEmpty()) {
                        c.lastWallClockText = now
                        wallClock.text = c.styledWallTime(now)
                    }
                    if (wallClock.visibility != View.VISIBLE) {
                        wallClock.visibility = View.VISIBLE
                    }
                } else if (wallClock.visibility != View.GONE) {
                    wallClock.visibility = View.GONE
                }
            }
            return
        }
        val alwaysShow =
            !a.miniMode && (prefs?.getBoolean(Prefs.PLAYER_ALWAYS_SHOW_CLOCK, false) ?: false)
        c.persistentClock?.let { clock ->
            if (timeChanged || clock.text.isEmpty()) {
                clock.text = c.styledWallTime(now)
            }
            clock.visibility = if (alwaysShow) View.VISIBLE else View.GONE
        }
        c.wallClock?.let { clock ->
            if (timeChanged) {
                clock.text = c.styledWallTime(now)
            }
            clock.visibility = if (alwaysShow) View.GONE else View.VISIBLE
        }
    }

    @JvmStatic
    fun syncSleepHudPill(c: PlayerChrome, elapsedMs: Long) {
        val pill = c.sleepHudPill ?: return
        val label = PlaybackControls.SESSION_SLEEP_TIMER.formatLivePillLabel(elapsedMs)
        if (label.isEmpty()) {
            c.lastSleepHudText = ""
            if (pill.visibility != View.GONE) {
                pill.visibility = View.GONE
            }
            return
        }
        if (label != c.lastSleepHudText) {
            c.lastSleepHudText = label
            pill.text = label
        }
        if (pill.visibility != View.VISIBLE) {
            pill.visibility = View.VISIBLE
        }
    }
}
