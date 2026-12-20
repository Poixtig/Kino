// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import org.json.JSONObject

/**
 * Community skip JSON parsers (SkipDB, TheIntroDB), time formatting, and window merger
 * extracted from [TvCommunitySkipClient].
 */
internal object KinoCommunitySkipParserSupport {

    @JvmStatic
    fun parseSkipDbJson(
        body: String?,
        durationSec: Int,
        now: Long,
    ): TvCommunitySkipClient.SkipWindow? {
        if (body == null || !body.trim().startsWith("{")) return null
        try {
            val root = JSONObject(body)
            val segs = root.optJSONObject("segments") ?: return null
            var introStartSec = 0
            var introEndSec = 0
            var outroLeadSec = 0
            var adjusted = false
            var refDurSec = 0

            val recap = segs.optJSONObject("recap")
            var recapStart = -1
            var recapEnd = -1
            if (recap != null) {
                val rs = (recap.optLong("start_ms", 0L) / 1000L).toInt()
                val re = (recap.optLong("end_ms", 0L) / 1000L).toInt()
                if (re > rs + 5 && re <= 600) {
                    recapStart = maxOf(0, rs)
                    recapEnd = re
                }
            }

            val intro = segs.optJSONObject("intro")
            if (intro != null) {
                val sMs = intro.optLong("start_ms", 0L)
                val eMs = intro.optLong("end_ms", 0L)
                if (eMs > 5_000L && eMs < 600_000L && eMs > sMs + 5_000L) {
                    introStartSec = (maxOf(0L, sMs) / 1000L).toInt()
                    introEndSec = (eMs / 1000L).toInt()
                    if (intro.optBoolean("adjusted", false) ||
                        !"exact".equals(intro.optString("match", "exact"), ignoreCase = true)
                    ) {
                        adjusted = true
                    }
                }
            }
            if (introEndSec > 5 && recapEnd > 0 && introStartSec >= recapEnd && (introStartSec - recapEnd) <= 15) {
                introStartSec = recapStart
            }

            val outro = segs.optJSONObject("outro")
            if (outro != null) {
                val startSec = (outro.optLong("start_ms", 0L) / 1000L).toInt()
                val endSec = (outro.optLong("end_ms", 0L) / 1000L).toInt()
                if (endSec > 180) refDurSec = endSec
                val baseDur = if (refDurSec > 180) refDurSec else durationSec
                if (baseDur > 180 && startSec > 120 && startSec < baseDur - 5) {
                    val lead = baseDur - startSec
                    if (lead in 10..600) {
                        outroLeadSec = lead
                        if (outro.optBoolean("adjusted", false) ||
                            !"exact".equals(outro.optString("match", "exact"), ignoreCase = true)
                        ) {
                            adjusted = true
                        }
                    }
                }
            }

            if (introEndSec > 5 || outroLeadSec > 5) {
                val conf =
                    TvCommunitySkipClient.evaluateDurationConfidence(
                        durationSec,
                        refDurSec,
                        adjusted,
                        false,
                    )
                if (conf == TvCommunitySkipClient.CONFIDENCE_REJECTED) {
                    return TvCommunitySkipClient.SkipWindow(
                        0,
                        0,
                        0,
                        "SkipDB",
                        now,
                        TvCommunitySkipClient.CONFIDENCE_REJECTED,
                        refDurSec,
                        false,
                        true,
                        "",
                    )
                }
                return TvCommunitySkipClient.SkipWindow(
                    introStartSec,
                    introEndSec,
                    outroLeadSec,
                    "SkipDB",
                    now,
                    conf,
                    refDurSec,
                    false,
                    false,
                    "",
                )
            }
        } catch (_: Throwable) {
        }
        return null
    }

    @JvmStatic
    fun parseTheIntroDbJson(
        body: String?,
        durationSec: Int,
        now: Long,
    ): TvCommunitySkipClient.SkipWindow? {
        if (body == null || !body.trim().startsWith("{")) return null
        try {
            val root = JSONObject(body)
            var introStartSec = 0
            var introEndSec = 0
            var outroLeadSec = 0
            var refDurSec = 0
            var groupDurMs = root.optLong("groupDurationMs", 0L)
            if (groupDurMs <= 0L) groupDurMs = root.optLong("group_duration_ms", 0L)
            if (groupDurMs > 60_000L) refDurSec = (groupDurMs / 1000L).toInt()

            var recapStart = -1
            var recapEnd = -1
            val recaps = root.optJSONArray("recap")
            if (recaps != null && recaps.length() > 0) {
                val seg = recaps.optJSONObject(0)
                if (seg != null && !seg.isNull("end_ms")) {
                    val startMs = if (seg.isNull("start_ms")) 0L else seg.optLong("start_ms", 0L)
                    val rs = (maxOf(0L, startMs) / 1000L).toInt()
                    val re = (seg.optLong("end_ms", 0L) / 1000L).toInt()
                    if (re > rs + 5 && re <= 600) {
                        recapStart = rs
                        recapEnd = re
                    }
                }
            }

            val intros = root.optJSONArray("intro")
            if (intros != null && intros.length() > 0) {
                val seg = intros.optJSONObject(0)
                if (seg != null) {
                    val startMs = if (seg.isNull("start_ms")) 0L else seg.optLong("start_ms", 0L)
                    val endMs = if (seg.isNull("end_ms")) 0L else seg.optLong("end_ms", 0L)
                    if (endMs > 5_000L && endMs < 600_000L) {
                        introStartSec = (maxOf(0L, startMs) / 1000L).toInt()
                        introEndSec = (endMs / 1000L).toInt()
                    }
                }
            }
            if (introEndSec > 5 && recapEnd > 0 && introStartSec >= recapEnd && (introStartSec - recapEnd) <= 15) {
                introStartSec = recapStart
            }

            val credits = root.optJSONArray("credits")
            val baseDur = if (refDurSec > 180) refDurSec else durationSec
            if (credits != null && credits.length() > 0 && baseDur > 180) {
                val seg = credits.optJSONObject(0)
                if (seg != null && !seg.isNull("start_ms")) {
                    val startSec = (seg.optLong("start_ms", 0L) / 1000L).toInt()
                    if (startSec > 120 && startSec < baseDur - 5) {
                        val lead = baseDur - startSec
                        if (lead in 10..600) {
                            outroLeadSec = lead
                        }
                    }
                }
            }

            if (introEndSec > 5 || outroLeadSec > 5) {
                val conf =
                    TvCommunitySkipClient.evaluateDurationConfidence(
                        durationSec,
                        refDurSec,
                        false,
                        false,
                    )
                if (conf == TvCommunitySkipClient.CONFIDENCE_REJECTED) {
                    return TvCommunitySkipClient.SkipWindow(
                        0,
                        0,
                        0,
                        "TheIntroDB",
                        now,
                        TvCommunitySkipClient.CONFIDENCE_REJECTED,
                        refDurSec,
                        false,
                        true,
                        "",
                    )
                }
                return TvCommunitySkipClient.SkipWindow(
                    introStartSec,
                    introEndSec,
                    outroLeadSec,
                    "TheIntroDB",
                    now,
                    conf,
                    refDurSec,
                    false,
                    false,
                    "",
                )
            }
        } catch (_: Throwable) {
        }
        return null
    }

    @JvmStatic
    fun formatSec(sec: Int): String {
        val s = maxOf(0, sec)
        val m = s / 60
        val r = s % 60
        return String.format(Locale.US, "%02d:%02d", m, r)
    }

    @JvmStatic
    fun formatRange(startSec: Int, endSec: Int): String {
        return "${formatSec(startSec)}–${formatSec(endSec)}"
    }

    @JvmStatic
    fun mergeWindows(
        primary: TvCommunitySkipClient.SkipWindow?,
        secondary: TvCommunitySkipClient.SkipWindow?,
        now: Long,
    ): TvCommunitySkipClient.SkipWindow? {
        if (primary == null || !primary.valid()) {
            return if (secondary != null && secondary.valid()) secondary else null
        }
        if (secondary == null || !secondary.valid()) return primary
        val iStart = if (primary.introEndSec > 5) primary.introStartSec else secondary.introStartSec
        val iEnd = if (primary.introEndSec > 5) primary.introEndSec else secondary.introEndSec
        val oLead = if (primary.outroLeadSec > 5) primary.outroLeadSec else secondary.outroLeadSec
        val conf = minOf(primary.confidence, secondary.confidence)
        val refDur =
            if (primary.referenceDurationSec > 0) primary.referenceDurationSec
            else secondary.referenceDurationSec
        var src = primary.source
        if ((primary.introEndSec <= 5 && secondary.introEndSec > 5) ||
            (primary.outroLeadSec <= 5 && secondary.outroLeadSec > 5)
        ) {
            src = if (primary.source.isEmpty()) secondary.source else "${primary.source}+${secondary.source}"
        }
        return TvCommunitySkipClient.SkipWindow(
            iStart,
            iEnd,
            oLead,
            src,
            now,
            conf,
            refDur,
            primary.seasonNeighborFallback && secondary.seasonNeighborFallback,
            false,
            if (primary.checkedSources.isNotEmpty()) primary.checkedSources else secondary.checkedSources,
        )
    }
}
