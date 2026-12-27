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

    private val EP_NUM_RE = Regex("""(?:S\d{1,2}E(\d{1,4})|第\s*(\d{1,4})\s*[集话話回期]|\bEP?(\d{1,4})\b)""", RegexOption.IGNORE_CASE)

    @JvmStatic
    fun resolveBoundEpisodeNumber(episodeName: String?): Int? {
        val raw = episodeName?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val match = EP_NUM_RE.find(raw) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull()
    }

    @JvmStatic
    fun formatBoundLoadingTitle(
        a: MainActivity,
        siteKey: String?,
        video: Cms.Video?,
        episode: Cms.Episode?,
    ): String {
        val rawTitle = video?.title?.trim().orEmpty()
        val rawEp = episode?.name?.trim().orEmpty()
        val isLive = a.playerChrome?.isLiveStream == true
        val boundRec = if (!isLive) {
            SeriesScrapeStore.load(a, siteKey, video?.id, rawTitle, video?.year)
        } else {
            null
        }
        val baseTitle = PlayerChrome.decodeDisplayEntities(
            boundRec?.matchedTitle?.trim().orEmpty().ifEmpty { rawTitle }
        )
        val totalEps = a.activeLine?.episodes?.size
            ?: video?.lines?.firstOrNull()?.episodes?.size
            ?: 0
        val multi = !isLive && totalEps > 1
        val epNum = resolveBoundEpisodeNumber(rawEp)
        val curIdx1Based = (a.playbackControls?.episodeIndex() ?: -1).let { if (it >= 0) it + 1 else 0 }
        val lookupKey = if (epNum != null && epNum > 0) epNum else curIdx1Based
        val boundEpTitle = if (lookupKey > 0) {
            boundRec?.officialEpisodeTitles?.get(lookupKey)?.trim().orEmpty()
        } else {
            ""
        }
        val metaTitle = TvEpisodeMetadata.fromSource(episode)?.title?.trim().orEmpty().ifEmpty { boundEpTitle }

        val out = if (multi) {
            val numPrefix = if (lookupKey > 0) "第 ${lookupKey} 集" else ""
            val epLabel = when {
                numPrefix.isNotEmpty() &&
                    metaTitle.isNotEmpty() &&
                    !metaTitle.equals(numPrefix, ignoreCase = true) &&
                    !metaTitle.equals(baseTitle, ignoreCase = true) -> "$numPrefix · $metaTitle"
                numPrefix.isNotEmpty() -> numPrefix
                metaTitle.isNotEmpty() && !metaTitle.equals(baseTitle, ignoreCase = true) -> metaTitle
                else -> ""
            }
            when {
                baseTitle.isNotEmpty() && epLabel.isNotEmpty() -> "$baseTitle · $epLabel"
                baseTitle.isNotEmpty() -> baseTitle
                else -> epLabel
            }
        } else {
            baseTitle.ifEmpty {
                if (metaTitle.isNotEmpty()) metaTitle else rawEp
            }
        }
        return KinoPlayerChromeSupport.clampLoadingText(out, 34)
    }

    @JvmStatic
    fun formatEpisodeTagOnly(c: PlayerChrome, video: Cms.Video?, episode: Cms.Episode?): String {
        val base = video?.title?.trim() ?: ""
        val rawEp = episode?.name?.trim() ?: ""
        val totalEps = c.a.activeLine?.episodes?.size ?: 0
        val multi = !c.isLiveStream && totalEps > 1
        val curIdx1Based = (c.a.playbackControls?.episodeIndex() ?: -1).let { if (it >= 0) it + 1 else 0 }
        val epNum = resolveBoundEpisodeNumber(rawEp)
        val lookupKey = if (epNum != null && epNum > 0) epNum else curIdx1Based

        val boundRec = if (!c.isLiveStream) {
            SeriesScrapeStore.load(c.a, c.artworkSiteKey, video?.id, base, video?.year)
        } else {
            null
        }
        val boundBase = boundRec?.matchedTitle?.trim().orEmpty().ifEmpty { base }
        val boundEpTitle = if (lookupKey > 0) {
            boundRec?.officialEpisodeTitles?.get(lookupKey)?.trim().orEmpty()
        } else {
            ""
        }
        val metaTitle = TvEpisodeMetadata.fromSource(episode)?.title?.trim().orEmpty().ifEmpty { boundEpTitle }

        if (multi) {
            val countSuffix = "共 ${totalEps} 集"
            val numPrefix = if (lookupKey > 0) "第 ${lookupKey} 集" else ""
            val subTitle =
                if (metaTitle.isNotEmpty() &&
                    !metaTitle.equals(numPrefix, ignoreCase = true) &&
                    !metaTitle.equals(boundBase, ignoreCase = true) &&
                    !metaTitle.equals(base, ignoreCase = true)
                ) {
                    metaTitle
                } else {
                    ""
                }
            val head = when {
                numPrefix.isNotEmpty() && subTitle.isNotEmpty() -> "$numPrefix · $subTitle"
                numPrefix.isNotEmpty() -> numPrefix
                subTitle.isNotEmpty() -> subTitle
                else -> ""
            }
            return if (head.isNotEmpty()) "$head  ·  $countSuffix" else countSuffix
        }

        if (metaTitle.isNotEmpty() &&
            !metaTitle.equals(boundBase, ignoreCase = true) &&
            !metaTitle.equals(base, ignoreCase = true) &&
            !KinoPlayerChromeSupport.isGenericEpisodeLabel(metaTitle)
        ) {
            return metaTitle
        }
        return ""
    }

    @JvmStatic
    fun bindPlaybackArtisticTitle(c: PlayerChrome, video: Cms.Video?, episode: Cms.Episode?) {
        val a = c.a
        val serial = ++c.hudLogoSerial
        val target = c.persistentTitleLogo
        val base = video?.title?.trim() ?: ""
        val boundOverride =
            if (!c.isLiveStream) SeriesScrapeStore.load(a, c.artworkSiteKey, video?.id, base, video?.year)
            else null
        val boundTitle = boundOverride?.matchedTitle?.trim().orEmpty()
        var epTag = formatEpisodeTagOnly(c, video, episode)
        val displayTitle = PlayerChrome.decodeDisplayEntities(
            boundTitle.ifEmpty { base }.ifEmpty { epTag }
        )
        epTag = PlayerChrome.decodeDisplayEntities(epTag)
        c.modernEpisodeLabel?.let { labelView ->
            val showEp =
                epTag.isNotEmpty() &&
                    !epTag.equals(displayTitle, ignoreCase = true) &&
                    !epTag.equals(base, ignoreCase = true)
            labelView.isSingleLine = true
            labelView.ellipsize = TextUtils.TruncateAt.END
            labelView.text = if (showEp) epTag else ""
            labelView.visibility = if (showEp) View.VISIBLE else View.GONE
        }
        val yearStr = boundOverride?.year?.trim().orEmpty().ifEmpty { video?.year ?: "" }
        val cleanYear = TvArtisticTitleView.extractFourDigitYear(yearStr)
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(displayTitle)
        val boundLogo = boundOverride?.logoUrl?.trim().orEmpty()
        val cachedLogo =
            if (!c.isLiveStream && boundLogo.isNotEmpty()) {
                boundLogo
            } else if (!c.isLiveStream && cleanTitle.isNotEmpty()) {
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
