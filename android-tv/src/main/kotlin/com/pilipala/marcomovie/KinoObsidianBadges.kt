// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.util.Locale

/**
 * Loads monochrome Obsidian media spec badges (MIT licensed, nuvio-badge-kit) from assets.
 */
internal object KinoObsidianBadges {
    private val KEY_TO_FILE: Map<String, String> = mapOf(
        // Resolution
        "8k" to "2f4ed7d2bfbe5072b4a54640dc57a23c.webp",
        "4k" to "616993824dd4c80e103a69aeee7fc437.webp",
        "2160p" to "616993824dd4c80e103a69aeee7fc437.webp",
        "uhd" to "616993824dd4c80e103a69aeee7fc437.webp",
        "1440p" to "6d847e4ebbf295080ce43db96928dc4c.webp",
        "2k" to "6d847e4ebbf295080ce43db96928dc4c.webp",
        "1080p" to "9d8e68d4764a05e2bd51f0a97b1bde1f.webp",
        "fhd" to "9d8e68d4764a05e2bd51f0a97b1bde1f.webp",
        "720p" to "edef42f93bf13b68e8adafaa4953677d.webp",
        "576p" to "7ec078a36be9d84eadb4d8c03c3404b9.webp",
        "480p" to "d7b3a54c5bbc4a74020688471306cf44.webp",
        // HDR & Color
        "dolby_vision" to "e9eec9ebc93cb177ea8c09586d3c33e9.webp",
        "dolby vision" to "e9eec9ebc93cb177ea8c09586d3c33e9.webp",
        "dv" to "e9eec9ebc93cb177ea8c09586d3c33e9.webp",
        "杜比视界" to "e9eec9ebc93cb177ea8c09586d3c33e9.webp",
        "hdr10+" to "092155d784f851581526c65ee9fb669c.webp",
        "hdr10plus" to "092155d784f851581526c65ee9fb669c.webp",
        "hdr10" to "a1cef888ef36eabcbda530fd8e86d81a.webp",
        "hdr" to "da41ca8379ad66d980517a0cc33bddc9.webp",
        "hlg" to "55f933ce4b7ba2c0565922b4db00d2d2.webp",
        "10bit" to "4541c9ff7aad0f01cf0fcd888fc4ad83.webp",
        "10-bit" to "4541c9ff7aad0f01cf0fcd888fc4ad83.webp",
        "12bit" to "5251eb1e5341da9b6d6c8283a407ce92.webp",
        "imax" to "fb16325b1586ebf6f271e29793b2d8b1.webp",
        "60fps" to "df7579202222ba9f020e9d4dec0fcf1a.webp",
        "hfr" to "df7579202222ba9f020e9d4dec0fcf1a.webp",
        // Audio
        "atmos" to "c86159aa3740dad6e23ecde58bcdb448.webp",
        "dolby atmos" to "c86159aa3740dad6e23ecde58bcdb448.webp",
        "杜比全景声" to "c86159aa3740dad6e23ecde58bcdb448.webp",
        "dtsx" to "ed45307547d379a88ecc1b15e6da9ffc.webp",
        "dts:x" to "ed45307547d379a88ecc1b15e6da9ffc.webp",
        "truehd" to "4b9f758d0a831e04bff099ff3fe131ba.webp",
        "dolby truehd" to "4b9f758d0a831e04bff099ff3fe131ba.webp",
        "dts-hd ma" to "c225adb3c5cf19d9599d8ca3238361db.webp",
        "dts-hd-ma" to "c225adb3c5cf19d9599d8ca3238361db.webp",
        "dts-hd" to "56087ab4110e3914aec1a22e959e4541.webp",
        "dtshd" to "56087ab4110e3914aec1a22e959e4541.webp",
        "lpcm" to "3f979d38d4c803588011ee4d5d80ec37.webp",
        "flac" to "3189ccc7ea0d1a5d68bad8a77d904d1b.webp",
        "ddp" to "6d00d5d407589919ba2bca47a4b01223.webp",
        "dd+" to "6d00d5d407589919ba2bca47a4b01223.webp",
        "eac3" to "6d00d5d407589919ba2bca47a4b01223.webp",
        "e-ac-3" to "6d00d5d407589919ba2bca47a4b01223.webp",
        "dolby digital plus" to "6d00d5d407589919ba2bca47a4b01223.webp",
        "dd" to "4bdbebbcf81c372c71fc09138ddf5e27.webp",
        "ac3" to "4bdbebbcf81c372c71fc09138ddf5e27.webp",
        "ac-3" to "4bdbebbcf81c372c71fc09138ddf5e27.webp",
        "dolby digital" to "4bdbebbcf81c372c71fc09138ddf5e27.webp",
        "dts" to "d00a1f0ca0583efa9d6afdf1741d78af.webp",
        "aac" to "2d69183b1e8171947205b18a0b5ccdd4.webp",
        "opus" to "ba42b5ce028e59b8089a5e6d8b4eaef4.webp",
        "mp3" to "e7507543575773339881e4fb446709e1.webp",
        // Channels
        "7.1" to "fd172f5365bed2c824c0d8d64377fe53.webp",
        "7.1ch" to "fd172f5365bed2c824c0d8d64377fe53.webp",
        "6.1" to "04eda8e067ad8aeeaec987ecb7f73f96.webp",
        "5.1" to "8e737f7dc44cd6c6a5c45e526e5c884b.webp",
        "5.1ch" to "8e737f7dc44cd6c6a5c45e526e5c884b.webp",
        "2.0" to "8107dc3364d67dce0f07e19cb2bd03fe.webp",
        "2.0ch" to "8107dc3364d67dce0f07e19cb2bd03fe.webp",
        // Source
        "remux" to "564b608d4f8b70ac6eccf107c705739c.webp",
        "bluray remux" to "564b608d4f8b70ac6eccf107c705739c.webp",
        "iso" to "7983adda359e8816a0050eb90bf28319.webp",
        "full disc" to "7983adda359e8816a0050eb90bf28319.webp",
        "原盘" to "7983adda359e8816a0050eb90bf28319.webp",
        "uhd bluray" to "ae9bd8640cea9b6c54d54f7e9bb6485b.webp",
        "uhd blu-ray" to "ae9bd8640cea9b6c54d54f7e9bb6485b.webp",
        "bluray" to "5c7806249544ef24bb7e4bef691ec030.webp",
        "blu-ray" to "5c7806249544ef24bb7e4bef691ec030.webp",
        "蓝光" to "5c7806249544ef24bb7e4bef691ec030.webp",
        "web-dl" to "f61c55e40e6ba8b088b840d887692d98.webp",
        "webdl" to "f61c55e40e6ba8b088b840d887692d98.webp",
        "webrip" to "8af00705d1406709a590208cb9f5e8e2.webp",
        "hdtv" to "191c0a84fd95b7e9a7b1dd61e51e76f6.webp",
        "dvdrip" to "8cd82578e289f3d2621eb5edf0c13985.webp",
        // Codec
        "av1" to "7dcbc0ef44b359841917604b22f43010.webp",
        "hevc" to "8a17d65a51204245d8f722684f0feb96.webp",
        "h265" to "8a17d65a51204245d8f722684f0feb96.webp",
        "h.265" to "8a17d65a51204245d8f722684f0feb96.webp",
        "h264" to "58dda01fb28f0b5c8899cb85c299ef09.webp",
        "h.264" to "58dda01fb28f0b5c8899cb85c299ef09.webp",
        "avc" to "58dda01fb28f0b5c8899cb85c299ef09.webp",
        "vp9" to "51a6a9229957729e67dec1d1350b656b.webp",
        "vc1" to "bef570bd37b749e4c7ecd3008131c816.webp"
    )

    private val CACHE = LruCache<String, Bitmap>(48)

    @JvmStatic
    fun resolveAssetFile(idOrLabel: String?): String? {
        if (idOrLabel == null) return null
        val norm = idOrLabel.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return null
        KEY_TO_FILE[norm]?.let { return it }
        return when {
            norm.contains("atmos") -> KEY_TO_FILE["atmos"]
            norm.contains("truehd") -> KEY_TO_FILE["truehd"]
            norm.contains("dts:x") || norm.contains("dtsx") -> KEY_TO_FILE["dtsx"]
            norm.contains("dts-hd ma") -> KEY_TO_FILE["dts-hd ma"]
            norm.contains("dts-hd") -> KEY_TO_FILE["dts-hd"]
            norm.contains("dolby vision") || norm.contains("杜比视界") -> KEY_TO_FILE["dolby vision"]
            norm.contains("hdr10+") -> KEY_TO_FILE["hdr10+"]
            norm.contains("hdr10") -> KEY_TO_FILE["hdr10"]
            norm.contains("hdr") -> KEY_TO_FILE["hdr"]
            norm.contains("remux") -> KEY_TO_FILE["remux"]
            norm.contains("bluray") || norm.contains("blu-ray") || norm.contains("蓝光") -> KEY_TO_FILE["bluray"]
            norm.contains("web-dl") -> KEY_TO_FILE["web-dl"]
            norm.contains("hevc") || norm.contains("265") -> KEY_TO_FILE["hevc"]
            norm.contains("avc") || norm.contains("264") -> KEY_TO_FILE["avc"]
            norm.contains("av1") -> KEY_TO_FILE["av1"]
            norm.contains("eac3") || norm.contains("dd+") -> KEY_TO_FILE["ddp"]
            norm.contains("ac3") || norm.contains("dolby audio") -> KEY_TO_FILE["dd"]
            norm.contains("hlg") -> KEY_TO_FILE["hlg"]
            norm.contains("flac") -> KEY_TO_FILE["flac"]
            norm.contains("lpcm") || norm.contains("pcm") -> KEY_TO_FILE["lpcm"]
            norm.contains("opus") -> KEY_TO_FILE["opus"]
            norm.contains("aac") -> KEY_TO_FILE["aac"]
            norm.contains("mp3") -> KEY_TO_FILE["mp3"]
            norm.contains("dts") -> KEY_TO_FILE["dts"]
            norm.contains("8k") -> KEY_TO_FILE["8k"]
            norm.contains("4k") || norm.contains("2160p") -> KEY_TO_FILE["4k"]
            norm.contains("1440p") || norm.contains("2k") -> KEY_TO_FILE["2k"]
            norm.contains("1080p") -> KEY_TO_FILE["1080p"]
            norm.contains("720p") -> KEY_TO_FILE["720p"]
            norm.contains("7.1") -> KEY_TO_FILE["7.1"]
            norm.contains("6.1") -> KEY_TO_FILE["6.1"]
            norm.contains("5.1") -> KEY_TO_FILE["5.1"]
            norm.contains("2.0") -> KEY_TO_FILE["2.0"]
            else -> null
        }
    }

    /**
     * Splits compound player badge strings (e.g. "AAC 2.0", "DD+ ATMOS 7.1", "DOLBY P8 · 4K")
     * into discrete Obsidian badge keys when all parts are recognized.
     */
    @JvmStatic
    fun expandBadgeTokens(rawLabel: String?): List<String> {
        val out = ArrayList<String>(3)
        if (rawLabel == null) return out
        val trimmed = rawLabel.trim()
        if (trimmed.isEmpty()) return out
        val norm = trimmed.lowercase(Locale.ROOT)
        if (KEY_TO_FILE.containsKey(norm)) {
            out.add(norm)
            return out
        }
        if (norm.contains("dolby") &&
            (norm.contains("·") || norm.contains("p5") || norm.contains("p7") || norm.contains("p8"))
        ) {
            out.add("dolby vision")
            when {
                norm.contains("4k") || norm.contains("2160") -> out.add("4k")
                norm.contains("2k") || norm.contains("1440") -> out.add("2k")
                norm.contains("1080") -> out.add("1080p")
                norm.contains("720") -> out.add("720p")
            }
            return out
        }
        val channel = when {
            norm.contains("7.1") -> "7.1"
            norm.contains("6.1") -> "6.1"
            norm.contains("5.1") -> "5.1"
            norm.contains("2.0") -> "2.0"
            else -> null
        }
        val hasAtmos = norm.contains("atmos")
        val codec = when {
            norm.contains("truehd") -> "truehd"
            norm.contains("dts:x") || norm.contains("dtsx") -> "dtsx"
            norm.contains("dts-hd ma") -> "dts-hd ma"
            norm.contains("dts-hd") -> "dts-hd"
            norm.contains("dd+") || norm.contains("ddp") || norm.contains("eac3") -> "ddp"
            norm.contains("dolby audio") || norm.contains("ac3") || norm == "dd" -> "dd"
            norm.contains("flac") -> "flac"
            norm.contains("lpcm") || norm.contains("pcm") -> "lpcm"
            norm.contains("opus") -> "opus"
            norm.contains("aac") -> "aac"
            norm.contains("mp3") -> "mp3"
            norm.contains("dts") -> "dts"
            else -> null
        }
        if (codec != null || hasAtmos || channel != null) {
            if (codec != null) out.add(codec)
            if (hasAtmos) out.add("atmos")
            if (channel != null) out.add(channel)
            if (out.isNotEmpty()) return out
        }
        out.add(trimmed)
        return out
    }

    @JvmStatic
    fun loadBitmap(context: Context?, idOrLabel: String?): Bitmap? {
        if (context == null) return null
        val file = resolveAssetFile(idOrLabel) ?: return null
        val cached = CACHE.get(file)
        if (cached != null && !cached.isRecycled) return cached
        return try {
            context.assets.open("badges/obsidian/$file").use { stream ->
                val bmp = BitmapFactory.decodeStream(stream)
                if (bmp != null) CACHE.put(file, bmp)
                bmp
            }
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun createBadgeView(context: Context?, idOrLabel: String?, heightPx: Int): ImageView? {
        val bmp = loadBitmap(context, idOrLabel) ?: return null
        val ctx = context ?: return null
        return ImageView(ctx).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            maxHeight = heightPx
            minimumHeight = heightPx
        }
    }
}
