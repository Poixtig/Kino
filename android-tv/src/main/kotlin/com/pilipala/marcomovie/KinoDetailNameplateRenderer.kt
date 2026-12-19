// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.poixtig.kino.ui.KinoDetailUiPolicy
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Detail-screen hero metadata nameplate, Obsidian media-spec badges, cloud-skip badge, and native
 * brand rating strip rendering extracted from [TvV17DetailScreen].
 */
internal object KinoDetailNameplateRenderer {

    @JvmStatic
    fun rebuildNameplateBadges(s: TvV17DetailScreen) {
        val host = s.host ?: return
        val nameplateRow = s.nameplateRow ?: return
        val ratingsRow = s.ratingsRow ?: return
        val video = s.video
        if (video == null) {
            s.lastNameplateSig = ""
            s.lastRatingsSig = ""
            s.lastPrefetchedDualKey = ""
            nameplateRow.removeAllViews()
            ratingsRow.removeAllViews()
            nameplateRow.visibility = View.GONE
            ratingsRow.visibility = View.GONE
            return
        }

        // Row 1a: Clean typographic metadata line (year · region · runtime · genre)
        val factTokens =
            ImmersivePoster.buildOfficialFactBadges(
                video,
                s.officialDetails,
                s.detectedSeasonCount,
            )
        val factLine = KinoDetailUiPolicy.formatFactLine(factTokens, s.resolvedSeasonYear)

        var bookmark = s.currentBookmark
        val site = s.site
        if (bookmark == null && site != null && video.id != null) {
            for (entry in host.watchHistory()) {
                if (entry != null && site.key == entry.site && video.id == entry.id) {
                    bookmark = entry
                    break
                }
            }
        }
        var activeLine: Cms.Line? = null
        var activeEpisode: Cms.Episode? = null
        val lines = video.lines
        if (lines != null && lines.isNotEmpty()) {
            val lineIdx = max(0, min(s.activeInlineLineIdx, lines.size - 1))
            activeLine = lines[lineIdx]
            val episodes = activeLine?.episodes
            if (episodes != null && episodes.isNotEmpty()) {
                activeEpisode = episodes[0]
                if (bookmark != null &&
                    activeLine?.name == bookmark.line &&
                    bookmark.episode != null
                ) {
                    for (ep in episodes) {
                        if (ep != null && bookmark.episode == ep.name) {
                            activeEpisode = ep
                            break
                        }
                    }
                }
            }
        }
        if (activeLine != null && activeEpisode != null) {
            val dualKey =
                (site?.key ?: "") +
                    "|" +
                    (video.id ?: "") +
                    "|" +
                    (activeLine.name ?: "") +
                    "|" +
                    (activeEpisode.name ?: "") +
                    "|" +
                    (activeEpisode.url ?: "")
            if (dualKey != s.lastPrefetchedDualKey) {
                s.lastPrefetchedDualKey = dualKey
                PlaybackController.prefetchDetailDualLines(
                    host,
                    site,
                    video,
                    activeLine,
                    activeEpisode,
                )
            }
        }

        // Row 1b: Obsidian monochrome media spec badges (up to 4, fallback to frosted pill)
        val specs = MediaBadgeView.extractForHero(host, video.remarks, activeLine, activeEpisode)
        val npSig = StringBuilder(factLine)
        if (specs != null) {
            val maxSpecs = min(4, specs.size)
            for (i in 0 until maxSpecs) {
                val sp = specs[i]
                npSig.append('|').append(sp.id ?: sp.label)
            }
        }
        val skipSource = s.cloudSkipBadgeSource ?: ""
        npSig.append('|').append(skipSource)
        val nextNpSig = npSig.toString()
        if (nextNpSig != s.lastNameplateSig) {
            s.lastNameplateSig = nextNpSig
            nameplateRow.removeAllViews()
            if (factLine.isNotEmpty()) {
                val metaText = host.text(factLine, 14f, 0xf2f5f7fa.toInt())
                metaText.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                metaText.setSingleLine(true)
                metaText.includeFontPadding = false
                if (!TvGlassTier.isWeakTvGpu()) {
                    UiCompat.setShadowLayer(
                        metaText,
                        host.dp(5f).toFloat(),
                        0f,
                        host.dp(1f).toFloat(),
                        0x99000000.toInt(),
                    )
                }
                metaText.setPadding(0, host.dp(2f), host.dp(6f), host.dp(2f))
                nameplateRow.addView(metaText, ViewGroup.LayoutParams(-2, -2))
            }
            if (specs != null) {
                val maxSpecs = min(4, specs.size)
                val badgeH = host.dp(22f)
                for (i in 0 until maxSpecs) {
                    val sp = specs[i]
                    var badgeView: View? = KinoObsidianBadges.createBadgeView(host, sp.id, badgeH)
                    if (badgeView == null) {
                        badgeView = KinoObsidianBadges.createBadgeView(host, sp.label, badgeH)
                    }
                    if (badgeView == null) {
                        badgeView = MediaBadgeView.createPill(host, sp, false, true)
                    }
                    nameplateRow.addView(
                        badgeView,
                        ViewGroup.LayoutParams(-2, if (badgeView is ImageView) badgeH else -2),
                    )
                }
            }
            if (skipSource.isNotEmpty()) {
                val skipPill =
                    s.buildNameplatePill("云端跳过", 0xfff2f5f7.toInt(), 0x26ffffff, 0x52ffffff)
                nameplateRow.addView(skipPill, ViewGroup.LayoutParams(-2, -2))
            }
            nameplateRow.visibility =
                if (nameplateRow.childCount > 0) View.VISIBLE else View.GONE
        }

        // Row 2: Authentic native brand vector rating icons + crisp bold white score text
        var db = s.resolvedDouban
        if (db < 2.0) {
            db = Cms.parseValidDoubanScore(video.doubanScore)
        }
        val nextRatingsSig =
            KinoDetailUiPolicy.buildRatingsSignature(
                s.resolvedImdb,
                s.resolvedTmdb,
                db,
                s.resolvedRt,
                s.resolvedPopcorn,
                s.resolvedMetacritic,
            )
        if (nextRatingsSig != s.lastRatingsSig) {
            s.lastRatingsSig = nextRatingsSig
            ratingsRow.removeAllViews()
            if (s.resolvedImdb in 1.0..10.0) {
                ratingsRow.addView(
                    s.buildNativeRatingItem(
                        TvV17DetailScreen.RATING_IMDB,
                        String.format(Locale.US, "%.1f", s.resolvedImdb),
                        "detail-imdb-rating",
                    ),
                    ViewGroup.LayoutParams(-2, -2),
                )
            }
            if (s.resolvedTmdb in 1.0..10.0) {
                ratingsRow.addView(
                    s.buildNativeRatingItem(
                        TvV17DetailScreen.RATING_TMDB,
                        String.format(Locale.US, "%.1f", s.resolvedTmdb),
                        "detail-tmdb-rating",
                    ),
                    ViewGroup.LayoutParams(-2, -2),
                )
            }
            if (db in 2.0..9.9) {
                ratingsRow.addView(
                    s.buildNativeRatingItem(
                        TvV17DetailScreen.RATING_DOUBAN,
                        String.format(Locale.US, "%.1f", db),
                        "detail-douban-rating",
                    ),
                    ViewGroup.LayoutParams(-2, -2),
                )
            }
            if (s.resolvedRt in 1..100) {
                ratingsRow.addView(
                    s.buildNativeRatingItem(
                        TvV17DetailScreen.RATING_RT,
                        "${s.resolvedRt}%",
                        "detail-rt-rating",
                    ),
                    ViewGroup.LayoutParams(-2, -2),
                )
            }
            if (s.resolvedPopcorn in 1..100) {
                ratingsRow.addView(
                    s.buildNativeRatingItem(
                        TvV17DetailScreen.RATING_POPCORN,
                        "${s.resolvedPopcorn}%",
                        "detail-popcorn-rating",
                    ),
                    ViewGroup.LayoutParams(-2, -2),
                )
            }
            if (s.resolvedMetacritic in 1..100) {
                ratingsRow.addView(
                    s.buildNativeRatingItem(
                        TvV17DetailScreen.RATING_MC,
                        s.resolvedMetacritic.toString(),
                        "detail-mc-rating",
                    ),
                    ViewGroup.LayoutParams(-2, -2),
                )
            }
            ratingsRow.visibility = if (ratingsRow.childCount > 0) View.VISIBLE else View.GONE
        }
    }
}
