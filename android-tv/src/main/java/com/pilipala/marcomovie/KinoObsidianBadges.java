package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads monochrome Obsidian media spec badges (MIT licensed, nuvio-badge-kit) from assets.
 */
final class KinoObsidianBadges {
    private static final Map<String, String> KEY_TO_FILE = new HashMap<>();
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(48);

    static {
        // Resolution
        KEY_TO_FILE.put("8k", "2f4ed7d2bfbe5072b4a54640dc57a23c.webp");
        KEY_TO_FILE.put("4k", "616993824dd4c80e103a69aeee7fc437.webp");
        KEY_TO_FILE.put("2160p", "616993824dd4c80e103a69aeee7fc437.webp");
        KEY_TO_FILE.put("uhd", "616993824dd4c80e103a69aeee7fc437.webp");
        KEY_TO_FILE.put("1440p", "6d847e4ebbf295080ce43db96928dc4c.webp");
        KEY_TO_FILE.put("2k", "6d847e4ebbf295080ce43db96928dc4c.webp");
        KEY_TO_FILE.put("1080p", "9d8e68d4764a05e2bd51f0a97b1bde1f.webp");
        KEY_TO_FILE.put("fhd", "9d8e68d4764a05e2bd51f0a97b1bde1f.webp");
        KEY_TO_FILE.put("720p", "edef42f93bf13b68e8adafaa4953677d.webp");
        KEY_TO_FILE.put("576p", "7ec078a36be9d84eadb4d8c03c3404b9.webp");
        KEY_TO_FILE.put("480p", "d7b3a54c5bbc4a74020688471306cf44.webp");

        // HDR & Color
        KEY_TO_FILE.put("dolby_vision", "e9eec9ebc93cb177ea8c09586d3c33e9.webp");
        KEY_TO_FILE.put("dolby vision", "e9eec9ebc93cb177ea8c09586d3c33e9.webp");
        KEY_TO_FILE.put("dv", "e9eec9ebc93cb177ea8c09586d3c33e9.webp");
        KEY_TO_FILE.put("杜比视界", "e9eec9ebc93cb177ea8c09586d3c33e9.webp");
        KEY_TO_FILE.put("hdr10+", "092155d784f851581526c65ee9fb669c.webp");
        KEY_TO_FILE.put("hdr10plus", "092155d784f851581526c65ee9fb669c.webp");
        KEY_TO_FILE.put("hdr10", "a1cef888ef36eabcbda530fd8e86d81a.webp");
        KEY_TO_FILE.put("hdr", "da41ca8379ad66d980517a0cc33bddc9.webp");
        KEY_TO_FILE.put("hlg", "55f933ce4b7ba2c0565922b4db00d2d2.webp");
        KEY_TO_FILE.put("10bit", "4541c9ff7aad0f01cf0fcd888fc4ad83.webp");
        KEY_TO_FILE.put("10-bit", "4541c9ff7aad0f01cf0fcd888fc4ad83.webp");
        KEY_TO_FILE.put("12bit", "5251eb1e5341da9b6d6c8283a407ce92.webp");
        KEY_TO_FILE.put("imax", "fb16325b1586ebf6f271e29793b2d8b1.webp");
        KEY_TO_FILE.put("60fps", "df7579202222ba9f020e9d4dec0fcf1a.webp");
        KEY_TO_FILE.put("hfr", "df7579202222ba9f020e9d4dec0fcf1a.webp");

        // Audio
        KEY_TO_FILE.put("atmos", "c86159aa3740dad6e23ecde58bcdb448.webp");
        KEY_TO_FILE.put("dolby atmos", "c86159aa3740dad6e23ecde58bcdb448.webp");
        KEY_TO_FILE.put("杜比全景声", "c86159aa3740dad6e23ecde58bcdb448.webp");
        KEY_TO_FILE.put("dtsx", "ed45307547d379a88ecc1b15e6da9ffc.webp");
        KEY_TO_FILE.put("dts:x", "ed45307547d379a88ecc1b15e6da9ffc.webp");
        KEY_TO_FILE.put("truehd", "4b9f758d0a831e04bff099ff3fe131ba.webp");
        KEY_TO_FILE.put("dolby truehd", "4b9f758d0a831e04bff099ff3fe131ba.webp");
        KEY_TO_FILE.put("dts-hd ma", "c225adb3c5cf19d9599d8ca3238361db.webp");
        KEY_TO_FILE.put("dts-hd-ma", "c225adb3c5cf19d9599d8ca3238361db.webp");
        KEY_TO_FILE.put("dts-hd", "56087ab4110e3914aec1a22e959e4541.webp");
        KEY_TO_FILE.put("dtshd", "56087ab4110e3914aec1a22e959e4541.webp");
        KEY_TO_FILE.put("lpcm", "3f979d38d4c803588011ee4d5d80ec37.webp");
        KEY_TO_FILE.put("flac", "3189ccc7ea0d1a5d68bad8a77d904d1b.webp");
        KEY_TO_FILE.put("ddp", "6d00d5d407589919ba2bca47a4b01223.webp");
        KEY_TO_FILE.put("dd+", "6d00d5d407589919ba2bca47a4b01223.webp");
        KEY_TO_FILE.put("eac3", "6d00d5d407589919ba2bca47a4b01223.webp");
        KEY_TO_FILE.put("e-ac-3", "6d00d5d407589919ba2bca47a4b01223.webp");
        KEY_TO_FILE.put("dolby digital plus", "6d00d5d407589919ba2bca47a4b01223.webp");
        KEY_TO_FILE.put("dd", "4bdbebbcf81c372c71fc09138ddf5e27.webp");
        KEY_TO_FILE.put("ac3", "4bdbebbcf81c372c71fc09138ddf5e27.webp");
        KEY_TO_FILE.put("ac-3", "4bdbebbcf81c372c71fc09138ddf5e27.webp");
        KEY_TO_FILE.put("dolby digital", "4bdbebbcf81c372c71fc09138ddf5e27.webp");
        KEY_TO_FILE.put("dts", "d00a1f0ca0583efa9d6afdf1741d78af.webp");
        KEY_TO_FILE.put("aac", "2d69183b1e8171947205b18a0b5ccdd4.webp");
        KEY_TO_FILE.put("opus", "ba42b5ce028e59b8089a5e6d8b4eaef4.webp");
        KEY_TO_FILE.put("mp3", "e7507543575773339881e4fb446709e1.webp");

        // Channels
        KEY_TO_FILE.put("7.1", "fd172f5365bed2c824c0d8d64377fe53.webp");
        KEY_TO_FILE.put("7.1ch", "fd172f5365bed2c824c0d8d64377fe53.webp");
        KEY_TO_FILE.put("6.1", "04eda8e067ad8aeeaec987ecb7f73f96.webp");
        KEY_TO_FILE.put("5.1", "8e737f7dc44cd6c6a5c45e526e5c884b.webp");
        KEY_TO_FILE.put("5.1ch", "8e737f7dc44cd6c6a5c45e526e5c884b.webp");
        KEY_TO_FILE.put("2.0", "8107dc3364d67dce0f07e19cb2bd03fe.webp");
        KEY_TO_FILE.put("2.0ch", "8107dc3364d67dce0f07e19cb2bd03fe.webp");

        // Source
        KEY_TO_FILE.put("remux", "564b608d4f8b70ac6eccf107c705739c.webp");
        KEY_TO_FILE.put("bluray remux", "564b608d4f8b70ac6eccf107c705739c.webp");
        KEY_TO_FILE.put("iso", "7983adda359e8816a0050eb90bf28319.webp");
        KEY_TO_FILE.put("full disc", "7983adda359e8816a0050eb90bf28319.webp");
        KEY_TO_FILE.put("原盘", "7983adda359e8816a0050eb90bf28319.webp");
        KEY_TO_FILE.put("uhd bluray", "ae9bd8640cea9b6c54d54f7e9bb6485b.webp");
        KEY_TO_FILE.put("uhd blu-ray", "ae9bd8640cea9b6c54d54f7e9bb6485b.webp");
        KEY_TO_FILE.put("bluray", "5c7806249544ef24bb7e4bef691ec030.webp");
        KEY_TO_FILE.put("blu-ray", "5c7806249544ef24bb7e4bef691ec030.webp");
        KEY_TO_FILE.put("蓝光", "5c7806249544ef24bb7e4bef691ec030.webp");
        KEY_TO_FILE.put("web-dl", "f61c55e40e6ba8b088b840d887692d98.webp");
        KEY_TO_FILE.put("webdl", "f61c55e40e6ba8b088b840d887692d98.webp");
        KEY_TO_FILE.put("webrip", "8af00705d1406709a590208cb9f5e8e2.webp");
        KEY_TO_FILE.put("hdtv", "191c0a84fd95b7e9a7b1dd61e51e76f6.webp");
        KEY_TO_FILE.put("dvdrip", "8cd82578e289f3d2621eb5edf0c13985.webp");

        // Codec
        KEY_TO_FILE.put("av1", "7dcbc0ef44b359841917604b22f43010.webp");
        KEY_TO_FILE.put("hevc", "8a17d65a51204245d8f722684f0feb96.webp");
        KEY_TO_FILE.put("h265", "8a17d65a51204245d8f722684f0feb96.webp");
        KEY_TO_FILE.put("h.265", "8a17d65a51204245d8f722684f0feb96.webp");
        KEY_TO_FILE.put("h264", "58dda01fb28f0b5c8899cb85c299ef09.webp");
        KEY_TO_FILE.put("h.264", "58dda01fb28f0b5c8899cb85c299ef09.webp");
        KEY_TO_FILE.put("avc", "58dda01fb28f0b5c8899cb85c299ef09.webp");
        KEY_TO_FILE.put("vp9", "51a6a9229957729e67dec1d1350b656b.webp");
        KEY_TO_FILE.put("vc1", "bef570bd37b749e4c7ecd3008131c816.webp");
    }

    private KinoObsidianBadges() {}

    static String resolveAssetFile(String idOrLabel) {
        if (idOrLabel == null) return null;
        String norm = idOrLabel.trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) return null;
        String direct = KEY_TO_FILE.get(norm);
        if (direct != null) return direct;
        // Handle compound labels like "Dolby VISION · ATMOS" or "TRUEHD ATMOS"
        if (norm.contains("atmos")) return KEY_TO_FILE.get("atmos");
        if (norm.contains("truehd")) return KEY_TO_FILE.get("truehd");
        if (norm.contains("dts:x") || norm.contains("dtsx")) return KEY_TO_FILE.get("dtsx");
        if (norm.contains("dts-hd ma")) return KEY_TO_FILE.get("dts-hd ma");
        if (norm.contains("dts-hd")) return KEY_TO_FILE.get("dts-hd");
        if (norm.contains("dolby vision") || norm.contains("杜比视界")) return KEY_TO_FILE.get("dolby vision");
        if (norm.contains("hdr10+")) return KEY_TO_FILE.get("hdr10+");
        if (norm.contains("hdr10")) return KEY_TO_FILE.get("hdr10");
        if (norm.contains("hdr")) return KEY_TO_FILE.get("hdr");
        if (norm.contains("remux")) return KEY_TO_FILE.get("remux");
        if (norm.contains("bluray") || norm.contains("blu-ray") || norm.contains("蓝光")) return KEY_TO_FILE.get("bluray");
        if (norm.contains("web-dl")) return KEY_TO_FILE.get("web-dl");
        if (norm.contains("hevc") || norm.contains("265")) return KEY_TO_FILE.get("hevc");
        if (norm.contains("avc") || norm.contains("264")) return KEY_TO_FILE.get("avc");
        if (norm.contains("av1")) return KEY_TO_FILE.get("av1");
        if (norm.contains("eac3") || norm.contains("dd+")) return KEY_TO_FILE.get("ddp");
        if (norm.contains("ac3") || norm.contains("dolby audio")) return KEY_TO_FILE.get("dd");
        if (norm.contains("hlg")) return KEY_TO_FILE.get("hlg");
        if (norm.contains("flac")) return KEY_TO_FILE.get("flac");
        if (norm.contains("lpcm") || norm.contains("pcm")) return KEY_TO_FILE.get("lpcm");
        if (norm.contains("opus")) return KEY_TO_FILE.get("opus");
        if (norm.contains("aac")) return KEY_TO_FILE.get("aac");
        if (norm.contains("mp3")) return KEY_TO_FILE.get("mp3");
        if (norm.contains("dts")) return KEY_TO_FILE.get("dts");
        if (norm.contains("8k")) return KEY_TO_FILE.get("8k");
        if (norm.contains("4k") || norm.contains("2160p")) return KEY_TO_FILE.get("4k");
        if (norm.contains("1440p") || norm.contains("2k")) return KEY_TO_FILE.get("2k");
        if (norm.contains("1080p")) return KEY_TO_FILE.get("1080p");
        if (norm.contains("720p")) return KEY_TO_FILE.get("720p");
        if (norm.contains("7.1")) return KEY_TO_FILE.get("7.1");
        if (norm.contains("6.1")) return KEY_TO_FILE.get("6.1");
        if (norm.contains("5.1")) return KEY_TO_FILE.get("5.1");
        if (norm.contains("2.0")) return KEY_TO_FILE.get("2.0");
        return null;
    }

    /**
     * Splits compound player badge strings (e.g. "AAC 2.0", "DD+ ATMOS 7.1", "DOLBY P8 · 4K")
     * into discrete Obsidian badge keys when all parts are recognized, so individual bundled
     * monochrome .webp icons are rendered instead of falling back to plain text capsules.
     */
    static List<String> expandBadgeTokens(String rawLabel) {
        List<String> out = new ArrayList<>(3);
        if (rawLabel == null) return out;
        String trimmed = rawLabel.trim();
        if (trimmed.isEmpty()) return out;
        String norm = trimmed.toLowerCase(Locale.ROOT);
        if (KEY_TO_FILE.containsKey(norm)) {
            out.add(norm);
            return out;
        }
        // Compound Dolby Vision profile + resolution (e.g. "DOLBY P8 · 4K")
        if (norm.contains("dolby") && (norm.contains("·") || norm.contains("p5") || norm.contains("p7") || norm.contains("p8"))) {
            out.add("dolby vision");
            if (norm.contains("4k") || norm.contains("2160")) out.add("4k");
            else if (norm.contains("2k") || norm.contains("1440")) out.add("2k");
            else if (norm.contains("1080")) out.add("1080p");
            else if (norm.contains("720")) out.add("720p");
            return out;
        }
        // Extract trailing channel layout if paired with an audio codec (e.g. "AAC 2.0", "DD+ 5.1")
        String channel = null;
        if (norm.contains("7.1")) channel = "7.1";
        else if (norm.contains("6.1")) channel = "6.1";
        else if (norm.contains("5.1")) channel = "5.1";
        else if (norm.contains("2.0")) channel = "2.0";

        boolean hasAtmos = norm.contains("atmos");
        String codec = null;
        if (norm.contains("truehd")) codec = "truehd";
        else if (norm.contains("dts:x") || norm.contains("dtsx")) codec = "dtsx";
        else if (norm.contains("dts-hd ma")) codec = "dts-hd ma";
        else if (norm.contains("dts-hd")) codec = "dts-hd";
        else if (norm.contains("dd+") || norm.contains("ddp") || norm.contains("eac3")) codec = "ddp";
        else if (norm.contains("dolby audio") || norm.contains("ac3") || norm.equals("dd")) codec = "dd";
        else if (norm.contains("flac")) codec = "flac";
        else if (norm.contains("lpcm") || norm.contains("pcm")) codec = "lpcm";
        else if (norm.contains("opus")) codec = "opus";
        else if (norm.contains("aac")) codec = "aac";
        else if (norm.contains("mp3")) codec = "mp3";
        else if (norm.contains("dts")) codec = "dts";

        if (codec != null || hasAtmos || channel != null) {
            if (codec != null) out.add(codec);
            if (hasAtmos) out.add("atmos");
            if (channel != null) out.add(channel);
            if (!out.isEmpty()) return out;
        }
        out.add(trimmed);
        return out;
    }

    static Bitmap loadBitmap(Context context, String idOrLabel) {
        if (context == null) return null;
        String file = resolveAssetFile(idOrLabel);
        if (file == null) return null;
        Bitmap cached = CACHE.get(file);
        if (cached != null && !cached.isRecycled()) return cached;
        try (InputStream is = context.getAssets().open("badges/obsidian/" + file)) {
            Bitmap bmp = BitmapFactory.decodeStream(is);
            if (bmp != null) {
                CACHE.put(file, bmp);
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static ImageView createBadgeView(Context context, String idOrLabel, int heightPx) {
        Bitmap bmp = loadBitmap(context, idOrLabel);
        if (bmp == null) return null;
        ImageView iv = new ImageView(context);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(true);
        iv.setMaxHeight(heightPx);
        iv.setMinimumHeight(heightPx);
        return iv;
    }
}
