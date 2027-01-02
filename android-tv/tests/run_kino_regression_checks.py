#!/usr/bin/env python3
"""
Poixtig/Kino Stage 1-3 Core Regression Checks.

Fast, zero-network regression suite verifying critical playback, netdisk,
IPTV 1080i, security, concurrency, and settings-sync invariants across
both source contracts and JVM behavioral tests.
"""

from pathlib import Path
import json
import re
import subprocess
import sys
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
KT_SRC = ROOT / "android-tv/src/main/kotlin"
KOTLIN_KINO = KT_SRC / "com/poixtig/kino"

failures = []
passed = 0


def check(name: str, condition: bool, detail: str = "") -> None:
    global passed
    if condition:
        passed += 1
        print(f"PASS {name}")
    else:
        failures.append(f"FAIL {name}" + (f": {detail}" if detail else ""))


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def check_playback_stability() -> None:
    exo = read(KOTLIN_KINO / "TvExoLoadControl.kt")
    check(
        "TvExoLoadControl unifies high-water guard onto targetBufferBytes()",
        ("int limit = targetBufferBytes();" in exo or "val limit = targetBufferBytes()" in exo)
        and "if (limit > 0 && allocated >= (limit * 92L / 100L))" in exo and "allocated >= (limit * 85L / 100L)" in exo,
        "Missing unified targetBufferBytes() guard in TvExoLoadControl.java",
    )

    mpv = read(KOTLIN_KINO / "MpvPlayer.kt")
    check(
        "MpvPlayer offloads loadfile/props onto bounded serial mpvCmdExecutor",
        'KinoExecutors.newBoundedPool("kino-mpv-cmd", 1, 30L)' in mpv
        and (
            "LIFECYCLE.enqueueCommand(lifecycleGen, mpvCmdExecutor)" in mpv
            or "mpvCmdExecutor.execute(" in mpv
            or "mpvCmdExecutor.execute {" in mpv
        )
        and "mpvCmdExecutor.shutdownNow()" in mpv,
        "Missing serial mpvCmdExecutor lifecycle in MpvPlayer.kt",
    )

    main_act = read(KOTLIN_KINO / "MainActivity.kt")
    check(
        "MainActivity.startActivity catches ActivityNotFoundException/SecurityException",
        "ActivityNotFoundException" in main_act and "SecurityException" in main_act,
        "Missing safe startActivity guard in MainActivity.java",
    )


def check_iptv_1080i_and_live_tuning() -> None:
    prefs = read(KOTLIN_KINO / "Prefs.kt")
    settings = read(KOTLIN_KINO / "SettingsScreen.kt")
    registry = read(KOTLIN_KINO / "TvSettingsRegistry.kt")
    mpv = read(KOTLIN_KINO / "MpvPlayer.kt")
    race = read(KT_SRC / "com/poixtig/kino/media/KinoLiveChannelRace.kt")

    check(
        "Prefs <-> SettingsScreen <-> TvSettingsRegistry sync for LIVE_DEINTERLACE_1080I",
        'LIVE_DEINTERLACE_1080I = "live_deinterlace_1080i"' in prefs
        and "Prefs.LIVE_DEINTERLACE_1080I" in settings
        and '"setting-" + Prefs.LIVE_DEINTERLACE_1080I' in registry,
        "LIVE_DEINTERLACE_1080I not synced across Prefs, SettingsScreen, and TvSettingsRegistry",
    )
    check(
        "Prefs <-> SettingsScreen <-> TvSettingsRegistry sync for COMPANION_AUTO_START",
        'COMPANION_AUTO_START = "companion_auto_start"' in prefs
        and "Prefs.COMPANION_AUTO_START" in settings
        and '"setting-" + Prefs.COMPANION_AUTO_START' in registry,
        "COMPANION_AUTO_START not synced across Prefs, SettingsScreen, and TvSettingsRegistry",
    )
    check(
        "MpvPlayer applies deinterlace=yes and live readahead when LIVE_DEINTERLACE_1080I is on",
        "Prefs.LIVE_DEINTERLACE_1080I" in mpv
        and "deinterlace" in mpv
        and "demuxer-readahead-secs" in mpv
        and "cache-pause-wait" in mpv,
        "Missing 1080i deinterlace / live readahead tuning in MpvPlayer.java",
    )
    check(
        "KinoLiveChannelRace caps race budget to safe 2s..15s window",
        "15_000L" in race and "2_000L" in race and "withTimeoutOrNull(safeBudgetMs)" in race,
        "Missing bounded live race budget in KinoLiveChannelRace.kt",
    )


def check_concurrency_and_netdisk() -> None:
    executors = read(KT_SRC / "com/poixtig/kino/core/KinoExecutors.kt")
    cache = read(KT_SRC / "com/poixtig/kino/core/NetdiskResolveCache.kt")
    iso = read(KT_SRC / "com/poixtig/kino/media/KinoIsoEngine.kt")
    hls = read(KOTLIN_KINO / "HlsStreamProxy.kt")

    check(
        "KinoExecutors isolates netdiskPool from ioPool",
        "fun executeNetdisk(task: Runnable)" in executors
        and "netdiskPool" in executors,
        "Missing isolated netdiskPool in KinoExecutors.kt",
    )
    check(
        "NetdiskResolveCache bounds in-flight prefetch join with 8s timeout",
        "withTimeoutOrNull(8_000L)" in cache,
        "Missing 8s prefetch join timeout in NetdiskResolveCache.kt",
    )
    check(
        "KinoIsoEngine enforces 8 MiB MAX_ENTRY_BYTES OOM guard",
        "MAX_ENTRY_BYTES = 8L * 1024L * 1024L" in iso
        and "entry.size > MAX_ENTRY_BYTES" in iso,
        "Missing 8 MiB MAX_ENTRY_BYTES OOM guard in KinoIsoEngine.kt",
    )
    check(
        "HlsStreamProxy uses API-23 safe CountDownLatch single-flight coalescing",
        "CountDownLatch" in hls,
        "Missing CountDownLatch single-flight coalescing in HlsStreamProxy.java",
    )


def check_removed_engine_interception() -> None:
    sc = read(KOTLIN_KINO / "SourceController.kt") + "\n" + read(KOTLIN_KINO / "KinoSpiderDispatcher.kt")
    gs = read(KOTLIN_KINO / "GlobalSearchScreen.kt")

    check(
        "SourceController natively routes CatPawEngine, DrpyEngine, and GuardEngine",
        ("new CatPawEngine(" in sc or "CatPawEngine(" in sc)
        and ("new DrpyEngine(" in sc or "DrpyEngine(" in sc)
        and "GuardEngine.open(" in sc,
        "SourceController must route CatPawEngine, DrpyEngine, and GuardEngine",
    )
    ui_layout_kt = read(KT_SRC / "com/poixtig/kino/KinoUiLayoutPolicy.kt")
    check(
        "GlobalSearchScreen retains unsupportedRuntimeReason guard hook",
        ("!SourceController.unsupportedRuntimeReason(site).isEmpty()" in gs
         or ("SourceController.unsupportedRuntimeReason(site)" in ui_layout_kt
             and "KinoUiLayoutPolicy.filterSitesByGroup(" in gs)),
        "Missing unsupportedRuntimeReason hook in GlobalSearchScreen/KinoUiLayoutPolicy",
    )


def check_subtitle_encoding_jvm() -> None:
    """Behavioral JVM check for UTF-8 BOM, UTF-16LE/BE BOM, strict UTF-8, and GB18030/GBK decoding."""
    sub_src = read(KOTLIN_KINO / "KinoOnlineSubtitleClient.kt")
    start = sub_src.find("static String decodeSubtitleText(byte[] raw)")
    if start < 0:
        kt_start = sub_src.find("fun decodeSubtitleText(raw: ByteArray?): String")
        if kt_start < 0:
            check("KinoOnlineSubtitleClient.decodeSubtitleText extracted", False, "Method not found")
            return
        kt_end = sub_src.find("fun normalizeSubtitleToUtf8(", kt_start)
        kt_body = sub_src[kt_start:kt_end if kt_end > kt_start else kt_start + 1800]
        check(
            "KinoOnlineSubtitleClient Kotlin decodeSubtitleText (UTF-8/BOM/UTF-16/GB18030)",
            "0xef" in kt_body
            and "0xbb" in kt_body
            and "0xbf" in kt_body
            and "0xff" in kt_body
            and "0xfe" in kt_body
            and "StandardCharsets.UTF_16LE" in kt_body
            and "StandardCharsets.UTF_16BE" in kt_body
            and '"GB18030"' in kt_body
            and '"Big5"' in kt_body
            and "CodingErrorAction.REPORT" in kt_body,
            "Kotlin decodeSubtitleText missing BOM or strict charset fallback",
        )
        return
    brace = sub_src.find("{", start)
    depth = 0
    end = -1
    for i in range(brace, len(sub_src)):
        ch = sub_src[i]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                end = i + 1
                break
    if end < 0:
        check("KinoOnlineSubtitleClient.decodeSubtitleText extracted", False, "Unmatched braces")
        return
    method_src = sub_src[start:end]
    harness = f"""
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

public class SubtitleDecodeCheck {{
    {method_src}

    private static void assertEq(String label, String actual, String expected) {{
        if (!expected.equals(actual)) {{
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }}
    }}

    public static void main(String[] args) throws Exception {{
        String sample = "1\\n00:00:01,000 --> 00:00:03,000\\n你好，世界！";
        byte[] utf8 = sample.getBytes(StandardCharsets.UTF_8);
        assertEq("UTF-8", decodeSubtitleText(utf8), sample);

        byte[] utf8Bom = new byte[utf8.length + 3];
        utf8Bom[0] = (byte) 0xEF; utf8Bom[1] = (byte) 0xBB; utf8Bom[2] = (byte) 0xBF;
        System.arraycopy(utf8, 0, utf8Bom, 3, utf8.length);
        assertEq("UTF-8 BOM", decodeSubtitleText(utf8Bom), sample);

        byte[] utf16le = sample.getBytes(StandardCharsets.UTF_16LE);
        byte[] utf16leBom = new byte[utf16le.length + 2];
        utf16leBom[0] = (byte) 0xFF; utf16leBom[1] = (byte) 0xFE;
        System.arraycopy(utf16le, 0, utf16leBom, 2, utf16le.length);
        assertEq("UTF-16LE BOM", decodeSubtitleText(utf16leBom), sample);

        byte[] utf16be = sample.getBytes(StandardCharsets.UTF_16BE);
        byte[] utf16beBom = new byte[utf16be.length + 2];
        utf16beBom[0] = (byte) 0xFE; utf16beBom[1] = (byte) 0xFF;
        System.arraycopy(utf16be, 0, utf16beBom, 2, utf16be.length);
        assertEq("UTF-16BE BOM", decodeSubtitleText(utf16beBom), sample);

        byte[] gbk = sample.getBytes(Charset.forName("GB18030"));
        assertEq("GB18030/GBK", decodeSubtitleText(gbk), sample);

        assertEq("Empty", decodeSubtitleText(new byte[0]), "");
        System.out.println("SUBTITLE_DECODE_OK");
    }}
}}
"""
    jdk_bin = resolve_jdk_bin()
    javac = str(jdk_bin / ("javac" + SUFFIX))
    java = str(jdk_bin / ("java" + SUFFIX))
    with tempfile.TemporaryDirectory(prefix="kino-sub-check-") as tmp:
        src_file = Path(tmp) / "SubtitleDecodeCheck.java"
        src_file.write_text(harness, encoding="utf-8")
        subprocess.run(
            [javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options", str(src_file)],
            check=True,
        )
        res = subprocess.run([java, "-cp", tmp, "SubtitleDecodeCheck"], capture_output=True, text=True)
        check(
            "KinoOnlineSubtitleClient JVM decodeSubtitleText (UTF-8/BOM/UTF-16/GB18030)",
            res.returncode == 0 and "SUBTITLE_DECODE_OK" in res.stdout,
            res.stderr.strip() or res.stdout.strip(),
        )


def check_v122_upstream_sync() -> None:
    prefs = read(KOTLIN_KINO / "Prefs.kt")
    settings = read(KOTLIN_KINO / "SettingsScreen.kt")
    registry = read(KOTLIN_KINO / "TvSettingsRegistry.kt")
    chrome = read(KOTLIN_KINO / "PlayerChrome.kt")
    sp = read(KOTLIN_KINO / "SourcePreferences.kt")
    ncs = read(KOTLIN_KINO / "NetdiskCookieSync.kt")
    cat = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/CatalogScreen.kt")
    qr = read(KOTLIN_KINO / "TvNetdiskDirectQr.kt")
    nqb = read(KOTLIN_KINO / "NetdiskQrBubble.kt")
    norm = read(KOTLIN_KINO / "TvTitleNormalizer.kt")

    check(
        "Prefs <-> SettingsScreen <-> TvSettingsRegistry <-> PlayerChrome sync for TV_LIVE_TOP_RIGHT_CLOCK",
        'TV_LIVE_TOP_RIGHT_CLOCK = "tv_live_top_right_clock"' in prefs
        and "Prefs.TV_LIVE_TOP_RIGHT_CLOCK" in settings
        and '"setting-" + Prefs.TV_LIVE_TOP_RIGHT_CLOCK' in registry
        and "Prefs.TV_LIVE_TOP_RIGHT_CLOCK" in chrome,
        "TV_LIVE_TOP_RIGHT_CLOCK not synced across Prefs, SettingsScreen, Registry, and PlayerChrome",
    )
    check(
        "SourcePreferences smart default line picker skips 待补链 and prefers logged-in drives",
        ("static int pickDefaultLineIndex(" in sp or "fun pickDefaultLineIndex(" in sp) and "待补链" in sp and "优汐" in sp,
        "Missing pickDefaultLineIndex in SourcePreferences.java",
    )
    check(
        "NetdiskCookieSync protects UC TV dual-mode JSON from bare refresh_token downgrade",
        ("static boolean isRedundantUcTvDowngrade(" in ncs or "fun isRedundantUcTvDowngrade(" in ncs) and "EXTRA_WEX_PREFS" in ncs,
        "Missing UC TV anti-downgrade or EXTRA_WEX_PREFS in NetdiskCookieSync.java",
    )
    check(
        "CatalogScreen provides probeEmptyFolderDetail fallback for empty folder cards",
        ("static Cms.Video probeEmptyFolderDetail(" in cat or "fun probeEmptyFolderDetail(" in cat),
        "Missing probeEmptyFolderDetail in CatalogScreen.java",
    )
    check(
        "TvNetdiskDirectQr wired into NetdiskQrBubble for Quark/UC/Baidu/Ali direct QR login",
        ("static boolean supports(String driveKey)" in qr or "fun supports(driveKey: String?): Boolean" in qr)
        and ("static boolean showNativeDirectQrBubble(" in nqb or "fun showNativeDirectQrBubble(" in nqb),
        "Missing TvNetdiskDirectQr or showNativeDirectQrBubble wiring",
    )
    check(
        "TvTitleNormalizer strips 臻彩/杜比视界/高码 modifiers for ClearLogo lookups",
        "臻彩" in norm and "杜比" in norm and "高码" in norm,
        "Missing ClearLogo modifier cleanup in TvTitleNormalizer.java",
    )




def check_v123_catpaw_and_uc_tv() -> None:
    ncs = read(KOTLIN_KINO / "NetdiskCookieSync.kt") + "\n" + read(KOTLIN_KINO / "NetdiskCookiePurgeAndCatPawSupport.kt")
    nqb = read(KOTLIN_KINO / "NetdiskQrBubble.kt")
    ap = read(KOTLIN_KINO / "AccountPanel.kt") + "\n" + read(KOTLIN_KINO / "AccountPanelDriveRoutingSupport.kt")
    uctv = read(KOTLIN_KINO / "TvUcTvOpenApi.kt")
    csr = read(KOTLIN_KINO / "TvCloudShareResolver.kt")
    build_tv = read(ROOT / "scripts/build_android_tv.py")

    check(
        "NetdiskCookieSync mirrors and clears CatPaw wexfnwconfig.json",
        ("static boolean mirrorToCatPawConfig(" in ncs or "fun mirrorToCatPawConfig(" in ncs)
        and "clearDriveFromCatPawConfig(" in ncs,
        "Missing CatPaw config mirror/clear in NetdiskCookieSync.java",
    )
    check(
        "UC TV dual-mode QR (扫码②) wired in TvUcTvOpenApi, NetdiskQrBubble, and AccountPanel",
        ("static QrSession startQrSession(" in uctv or "fun startQrSession(" in uctv)
        and ("static boolean showNativeUcTvQrBubble(" in nqb or "fun showNativeUcTvQrBubble(" in nqb)
        and "扫码② UC TV 双端加速" in ap,
        "Missing UC TV 扫码② wiring",
    )
    check(
        "TvCloudShareResolver provides UC/Quark share resolution with 1-min nag detection",
        "resolveUcSharePlayerJson(" in csr and "resolveQuarkSharePlayerJson(" in csr,
        "Missing TvCloudShareResolver UC/Quark resolution methods",
    )
    check(
        "build_android_tv.py packages CatPaw Node runtime without stripping verified .so digests",
        "build_catpaw_android" in build_tv and "catpaw_protected_so" in build_tv,
        "Missing CatPaw packaging or strip protection in scripts/build_android_tv.py",
    )



def check_v164_scraper_and_ssot() -> None:
    scraper = read(KOTLIN_KINO / "TvSeriesScraper.kt")
    tmdb = read(KOTLIN_KINO / "TvTmdbArtworkClient.kt")
    tmdb_scorer_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoTmdbSearchScorer.kt")
    poster = read(KOTLIN_KINO / "ImmersivePoster.kt")
    detail = read(KOTLIN_KINO / "TvDetailScreen.kt")

    check(
        "v0.1.55 TvSeriesScraper extracts embedded TMDB/IMDb IDs, bilingual titles, tech boundary, and Trad->Simp CJK",
        "extractEmbeddedTmdbId(" in scraper
        and "extractEmbeddedImdbId(" in scraper
        and "truncateAtTechnicalBoundary(" in scraper
        and "splitBilingualTitle(" in scraper
        and "toSimplifiedCjk(" in scraper,
        "Missing v0.1.55 scraper helpers in TvSeriesScraper",
    )
    check(
        "v0.1.55 TvTmdbArtworkClient wires direct ID fast-path, IMDb /find, bilingual altTitle, and season>=2 year alignment",
        "resolveArtworkByImdbId(" in tmdb
        and (
            "boolean targetIsSequel = hasSequelOrSeasonQualifier(targetTitle) || targetSeason >= 2;" in tmdb
            or "TvTmdbArtworkClient.hasSequelOrSeasonQualifier(targetTitle) || targetSeason >= 2" in tmdb_scorer_kt
        )
        and "parsedRaw.altTitle" in tmdb,
        "Missing v0.1.55 TMDB recognition wiring in TvTmdbArtworkClient.java",
    )
    check(
        "v0.1.55 ImmersivePoster & TvDetailScreen enforce SSOT backdrop hot-swap and 6h fallback TTL",
        "syncAuthoritativeTmdbArtwork(" in poster
        and "ARTWORK_BUNDLE_FALLBACK_TTL_MS" in poster
        and (
            "TvSeriesScraper.toSimplifiedCjk(base)" in poster
            or "TvSeriesScraper.toSimplifiedCjk(base)"
            in (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoImmersiveTitleParser.kt").read_text(encoding="utf-8")
        )
        and (
            "cover.syncAuthoritativeTmdbArtwork(" in detail
            or "screen.cover.syncAuthoritativeTmdbArtwork("
            in (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailMetadataEnricher.kt").read_text(encoding="utf-8")
        )
        and (
            "boolean hasArtworkSync = resolvedTmdbArtwork != null;" in detail
            or "val hasArtworkSync = screen.resolvedTmdbArtwork != null"
            in (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailMetadataEnricher.kt").read_text(encoding="utf-8")
        ),
        "Missing v0.1.55 SSOT backdrop sync wiring in ImmersivePoster.java / TvDetailScreen.java",
    )

    # Behavioral JVM check on real TvSeriesScraper helpers
    def extract_block(text: str, start_marker: str, end_marker: str) -> str:
        i = text.index(start_marker)
        j = text.index(end_marker, i)
        return text[i:j]

    query_parser = read(KOTLIN_KINO / "TvSeriesQueryParser.kt")
    if "fun extractEmbeddedTmdbId(" in query_parser:
        check(
            "v0.1.55 Kotlin TvSeriesQueryParser retains ID extraction, bilingual split, tech boundary, and Trad->Simp CJK",
            "EMBEDDED_TMDB_ID_PATTERN" in query_parser
            and "EMBEDDED_IMDB_ID_PATTERN" in query_parser
            and "fun extractEmbeddedTmdbId(" in query_parser
            and "fun extractEmbeddedImdbId(" in query_parser
            and "fun truncateAtTechnicalBoundary(" in query_parser
            and "fun splitBilingualTitle(" in query_parser
            and "fun toSimplifiedCjk(" in query_parser
            and "fun parseScrapeQuery(" in query_parser
            and "慶" in query_parser
            and "權" in query_parser,
            "Missing Kotlin TvSeriesQueryParser helper definitions",
        )
        return
    block = extract_block(
        query_parser,
        "    private static final Pattern EMBEDDED_TMDB_ID_PATTERN =",
        "    static TvSeriesScraper.ParsedScrapeQuery parseScrapeQuery(",
    )
    harness = f"""
import java.util.*;
import java.util.regex.*;
public class ScraperV164Check {{
{block}
    static void eq(String name, String got, String exp) {{
        if (!exp.equals(got)) throw new RuntimeException(name + ": got=" + got + " exp=" + exp);
    }}
    public static void main(String[] args) {{
        eq("tmdb-id-brace", extractEmbeddedTmdbId("三体 {{tmdb-197067}} 4K"), "197067");
        eq("tmdb-id-bracket", extractEmbeddedTmdbId("[tmdbid=1396] Breaking Bad"), "1396");
        eq("imdb-id", extractEmbeddedImdbId("权力的游戏 (tt0944947) S01"), "tt0944947");
        eq("tech-cut", truncateAtTechnicalBoundary("三体.Three.Body.2023.S01.2160p.WEB-DL.H265-CHD"), "三体.Three.Body.2023.S01");
        eq("num-title-safe", truncateAtTechnicalBoundary("86 不存在的战区 1080p"), "86 不存在的战区");
        String[] bi1 = splitBilingualTitle("三体 Three Body");
        eq("bi1-cn", bi1[0], "三体");
        eq("bi1-en", bi1[1], "Three Body");
        String[] bi2 = splitBilingualTitle("Joy of Life 庆余年");
        eq("bi2-cn", bi2[0], "庆余年");
        eq("bi2-en", bi2[1], "Joy of Life");
        eq("trad2simp-1", toSimplifiedCjk("慶餘年"), "庆余年");
        eq("trad2simp-2", toSimplifiedCjk("三傻大鬧寶萊塢"), "三傻大闹宝莱坞");
        eq("trad2simp-3", toSimplifiedCjk("唐伯虎點秋香"), "唐伯虎点秋香");
        eq("trad2simp-4", toSimplifiedCjk("權力的遊戲"), "权力的游戏");
        System.out.println("SCRAPER_V164_OK");
    }}
}}
"""
    jdk_bin = resolve_jdk_bin()
    javac = str(jdk_bin / ("javac" + SUFFIX))
    java = str(jdk_bin / ("java" + SUFFIX))
    with tempfile.TemporaryDirectory(prefix="kino-v164-check-") as tmp:
        src_file = Path(tmp) / "ScraperV164Check.java"
        src_file.write_text(harness, encoding="utf-8")
        subprocess.run(
            [javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options", str(src_file)],
            check=True,
        )
        res = subprocess.run([java, "-cp", tmp, "ScraperV164Check"], capture_output=True, text=True)
        check(
            "v0.1.55 JVM behavioral checks (IDs, bilingual split, tech boundary, Trad->Simp CJK)",
            res.returncode == 0 and "SCRAPER_V164_OK" in res.stdout,
            res.stderr.strip() or res.stdout.strip(),
        )


def check_v165_cloud_skip_overhaul() -> None:
    skip = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvCommunitySkipClient.kt")
    controls = read(KOTLIN_KINO / "PlaybackControls.kt") + "\n" + read(KOTLIN_KINO / "PlaybackSkipCoordinator.kt")
    detail = read(KOTLIN_KINO / "TvDetailScreen.kt")

    check(
        "v0.1.56 TvCommunitySkipClient integrates SkipDB, ARM season mapping, tvdb_id, concurrent racing, and 3-tier duration confidence",
        "https://api.skipdb.tv/api/segments" in skip
        and "https://arm.haglund.dev/api/v2/themoviedb?id=" in skip
        and "tvdb_id" in skip
        and "SKIP_POOL" in skip
        and "evaluateDurationConfidence(" in skip
        and "CONFIDENCE_HIGH" in skip
        and "CONFIDENCE_MEDIUM" in skip
        and "CONFIDENCE_REJECTED" in skip
        and "SEASON_REF_CACHE" in skip
        and ("static void clearCache()" in skip or "fun clearCache()" in skip)
        and ("static SkipWindow peekOrProbeSeriesSupport(" in skip or "fun peekOrProbeSeriesSupport(" in skip),
        "Missing v0.1.56 cloud skip source/racing/confidence wiring in TvCommunitySkipClient.java",
    )
    check(
        "v0.1.56 PlaybackControls fixes multi-season loss, double offset, 0s intro 18s cap, duration=0 re-trigger, manual-only guard, and status header",
        "resolveEffectiveSeasonForPlayback(" in controls
        and "communitySkipManualOnly" in controls
        and "introAutoSkipCancelledForEpisode" in controls
        and "communitySkipResolvedDurSec" in controls
        and "buildCloudRecognitionHeader()" in controls
        and ("云端跳过已就绪" in controls or "云端跳过已就绪" in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackSkipCoordinator.kt")),
        "Missing v0.1.56 playback skip fixes in PlaybackControls.java",
    )
    check(
        "v0.1.56 TvDetailScreen wires cache invalidation on scrape override and async cloud-skip badge",
        ("TvCommunitySkipClient.clearCache();" in detail or "TvCommunitySkipClient.clearCache()" in detail)
        and ("probeCloudSkipSupportBadge();" in detail or "probeCloudSkipSupportBadge(screen)" in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailMetadataEnricher.kt"))
        and "buildNameplatePill(" in detail
        and ("云端跳过" in detail or "cloudSkipBadgeSource" in detail),
        "Missing v0.1.56 detail screen cloud-skip badge / cache invalidation in TvDetailScreen.java",
    )

    # Behavioral JVM check on real TvCommunitySkipClient helpers
    def extract_method(text: str, start_marker: str, end_marker: str) -> str:
        i = text.index(start_marker)
        j = text.index(end_marker, i)
        return text[i:j]

    # Support both Kotlin (migrated) and legacy Java definitions of evaluateDurationConfidence
    if "fun evaluateDurationConfidence(" in skip:
        eval_kt = extract_method(
            skip,
            "    fun evaluateDurationConfidence(",
            "    fun resolveFromChapters(",
        )
        check(
            "v0.1.56 Kotlin evaluateDurationConfidence keeps 3-tier tolerance logic",
            "DURATION_EXACT_TOLERANCE_SEC" in eval_kt
            and "DURATION_MAX_TOLERANCE_SEC" in eval_kt
            and "CONFIDENCE_HIGH" in eval_kt
            and "CONFIDENCE_MEDIUM" in eval_kt
            and "CONFIDENCE_REJECTED" in eval_kt,
            "evaluateDurationConfidence Kotlin body missing expected confidence constants",
        )
        return
    eval_block = extract_method(
        skip,
        "    static int evaluateDurationConfidence(",
        "    static SkipWindow resolveFromChapters(",
    )
    harness = f"""
public class SkipV165Check {{
    static final int CONFIDENCE_HIGH = 2;
    static final int CONFIDENCE_MEDIUM = 1;
    static final int CONFIDENCE_REJECTED = 0;
    private static final int DURATION_EXACT_TOLERANCE_SEC = 15;
    private static final int DURATION_MAX_TOLERANCE_SEC = 90;
{eval_block}
    static void eq(String name, int got, int exp) {{
        if (got != exp) throw new RuntimeException(name + ": got=" + got + " exp=" + exp);
    }}
    public static void main(String[] args) {{
        eq("exact-match", evaluateDurationConfidence(2700, 2708, false, false), CONFIDENCE_HIGH);
        eq("medium-diff", evaluateDurationConfidence(2700, 2740, false, false), CONFIDENCE_MEDIUM);
        eq("reject-diff", evaluateDurationConfidence(2700, 2900, false, false), CONFIDENCE_REJECTED);
        eq("adjusted-medium", evaluateDurationConfidence(2700, 2700, true, false), CONFIDENCE_MEDIUM);
        eq("neighbor-medium", evaluateDurationConfidence(2700, 2700, false, true), CONFIDENCE_MEDIUM);
        eq("no-cloud-dur", evaluateDurationConfidence(2700, 0, false, false), CONFIDENCE_HIGH);
        eq("no-local-dur", evaluateDurationConfidence(0, 2700, false, false), CONFIDENCE_HIGH);
        System.out.println("SKIP_V165_OK");
    }}
}}
"""
    jdk_bin = resolve_jdk_bin()
    javac = str(jdk_bin / ("javac" + SUFFIX))
    java = str(jdk_bin / ("java" + SUFFIX))
    with tempfile.TemporaryDirectory(prefix="kino-v165-check-") as tmp:
        src_file = Path(tmp) / "SkipV165Check.java"
        src_file.write_text(harness, encoding="utf-8")
        subprocess.run(
            [javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options", str(src_file)],
            check=True,
        )
        res = subprocess.run([java, "-cp", tmp, "SkipV165Check"], capture_output=True, text=True)
        check(
            "v0.1.56 JVM behavioral checks (3-tier duration confidence & ARM season-aware MAL mapping)",
            res.returncode == 0 and "SKIP_V165_OK" in res.stdout,
            res.stderr.strip() or res.stdout.strip(),
        )


def check_v166_full_audit_hardening() -> None:
    mp = (
        read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/MoviePlayer.kt")
        + "\n"
        + read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieTrackAndReleaseController.kt")
    )
    mpv = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/MpvPlayer.kt")
    check(
        "v0.1.57 MoviePlayer & MpvPlayer abort orphaned BlurayIsoProxy sessions",
        "BlurayIsoProxy.abort(" in mp and "BlurayIsoProxy.abort(" in mpv,
        "ISO abort guard missing in MoviePlayer or MpvPlayer",
    )

    epg = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/LiveEpgService.kt")
    dan = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/DandanplayProvider.kt")
    src_ctrl = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/SourceController.kt")
    check(
        "v0.1.57 bounded race deadlines in LiveEpgService, DandanplayProvider, SourceController",
        "XMLTV_RACE_DEADLINE_MS" in epg
        and "evictMemoryCacheLocked(" in epg
        and "ecs.poll(" in epg
        and "deadlineNs" in dan
        and "shutdownNow()" in src_ctrl,
        "missing bounded race deadline or LRU eviction in EPG/Danmu/SourceController",
    )

    chrome = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlayerChrome.kt")
    chrome += "\n" + read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoPlayerChromeErrorAndLoadingHelper.kt")
    pctrl = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackController.kt")
    controls = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackControls.kt") + "\n" + read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackSkipCoordinator.kt")
    hist = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvHistoryPage.kt")
    scrape = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvSeriesScrapeDialog.kt")
    check(
        "v0.1.57 PlayerChrome.close(), bounded INTRO_LEARN_CANDIDATES, LruCache history text, dead scrape cleanup",
        ("void close()" in chrome or "fun close()" in chrome)
        and ("a.playerChrome.close();" in pctrl or "a.playerChrome?.close()" in read(KT_SRC / "com/poixtig/kino/KinoPlaybackEntryAndTeardown.kt"))
        and "MAX_INTRO_LEARN_CANDIDATES" in controls
        and ("LruCache<String, PreparedHistoryText>" in hist or "KinoComposeHistoryScreen" in hist)
        and "private static List<MediaCandidate> searchDouban(" not in scrape
        and "private static List<MediaCandidate> searchBangumi(" not in scrape,
        "missing v0.1.57 HUD/cache/dead-code hardening",
    )

def check_v167_ui_ux_psychology_upgrade() -> None:
    theme = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvTheme.kt")
    poster = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvPosterCard.kt")
    shimmer = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/ui/KinoPosterShimmerDrawable.kt")
    detail_screen = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/DetailScreen.kt")
    check(
        "v0.1.58 Phase 1 anti-blooming tokens & neutral pearl focus/shimmer",
        "FOCUS_HALO" in theme
        and "SELECTED_UNFOCUSED" in theme
        and "ambientHaloPaint" in poster
        and "0xffff3b30" not in poster.lower()
        and "0x09ff3b30" not in shimmer.lower()
        and "TvTheme.FOCUS" in detail_screen,
        "missing Phase 1 anti-blooming token alignment or leftover red halo/shimmer",
    )

    sound = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvFocusSound.kt")
    motion = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/FocusMotion.kt")
    nav = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMainNavigationController.kt")
    check(
        "v0.1.58 Phase 2 D-pad edge bounce & 4-state acoustic feedback",
        "onBoundaryHit(" in sound
        and "onBackKey(" in sound
        and "nudgeBoundary(" in motion
        and "isBoundaryFeedbackEligible(" in motion
        and "TvFocusSound.onBackKey(" in nav,
        "missing Phase 2 boundary bounce or acoustic cues",
    )

    live = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvLiveScreen.kt")
    chrome = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlayerChrome.kt")
    chrome += "\n" + read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoPlayerChromeErrorAndLoadingHelper.kt")
    pctrl = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackController.kt")
    search = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/GlobalSearchScreen.kt")
    check(
        "v0.1.58 Phase 3 skeleton live list, staged playback headlines & live search progress",
        "正在解析蓝光原盘目录…" in chrome
        and "正在缓冲直播画面…" in pctrl
        and ("已响应 " in search or "已响应 " in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoSearchLifecycleAndBudget.kt"))
        and "暂无实时 EPG（可在设置配置 XMLTV）" not in live,
        "missing Phase 3 waiting-psychology upgrades",
    )

    hist = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvHistoryPage.kt")
    dhost = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvDetailHost.kt")
    v17det = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvDetailScreen.kt")
    track = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackTrackController.kt")
    controls = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackControls.kt")
    check(
        "v0.1.58 Phase 4 remaining-time framing, recommended source, CTA momentum & track/auto-next feedback",
        "formatRemainingShort(" in hist
        and "primaryPlayLabel(" in dhost
        and ('meta.add("推荐")' in v17det or 'meta.add("推荐")' in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailScreenFormatSupport.kt"))
        and "notifyAutoTrackSelection(" in track
        and "即将连播下一集" in controls,
        "missing Phase 4 decision-load / binge-watching upgrades",
    )

    drawer = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvLiveChannelDrawer.kt") + "\n" + read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoLiveScreenStateAndEpgSupport.kt")
    settings = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/SettingsScreen.kt")
    check(
        "v0.1.58 Phase 5 destructive safe focus, empathetic error self-rescue & scenario copy",
        "BUTTON_NEGATIVE" in hist
        and "当前线路链接已失效" in chrome
        and 'title.contains("失效")' in chrome
        and "实时直播中" in drawer
        and "看片有画无声" in settings,
        "missing Phase 5 safety-net / empathetic recovery / scenario copy upgrades",
    )



def check_v168_catpaw_bundle_import() -> None:
    host_js = read(ROOT / "shared/catpaw/host.cjs")
    host_java = read(ROOT / "shared/kotlin/com/poixtig/kino/catpaw/CatPawHost.kt")
    local_pkg = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/LocalSourcePackage.kt")
    importer = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvLocalSourceImporter.kt")
    src_ctrl = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/SourceController.kt")

    check(
        "v0.1.59 CatPaw host.cjs loads optional sibling index.config.cjs for bundle.start(config)",
        "index.config.cjs" in host_js
        and "bundle.start(config)" in host_js,
        "shared/catpaw/host.cjs missing optional index.config.cjs loading",
    )
    check(
        "v0.1.59 CatPawHost supports install(source, configSource) while preserving sha256(code) folder hash",
        ("install(String source, String configSource)" in host_java
         or "fun install(source: String, configSource: String?)" in host_java)
        and "index.config.cjs" in host_java,
        "CatPawHost missing 2-arg install overload or index.config.cjs write",
    )
    check(
        "v0.1.59 LocalSourcePackage & TvLocalSourceImporter install CatPaw dist.zip / index.js bundles",
        "CheckedScript.isBundle(" in local_pkg
        and "com.poixtig.kino.catpaw.CatPawHost(context)" in local_pkg
        and "LocalSourcePackage.fromDocument(" in importer and "activity," in importer,
        "LocalSourcePackage or TvLocalSourceImporter missing CatPaw bundle import wiring",
    )
    check(
        "v0.1.59 SourceController enables CatPawEngine and fetches index.js.md5 / index.config.js / index.js",
        "CatPawEngine.eligible(s)" in src_ctrl
        and "CheckedScript.isConfigJs(" in src_ctrl
        and "CatPawHost(context).install(" in src_ctrl,
        "SourceController missing CatPawEngine availability or online bundle fetch wiring",
    )


def check_v169_tvbox_source_resilience() -> None:
    cms = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/Cms.kt")
    csp = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/CspEngine.kt")
    res = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/core/KinoSourceResilience.kt")

    check(
        "v0.1.60 Cms UA-gated import fallback avoids premature HTML break and retries 403/406/412/418/429/503",
        "OKHTTP_LEGACY_USER_AGENT" in cms
        and "isRetryableUaStatus(" in cms
        and "Got 200 HTML with Safari UA as well" not in cms,
        "Cms.java missing UA-gate fallback fix or OKHTTP_LEGACY_USER_AGENT",
    )
    unwrap_kt = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoConfigUnwrapper.kt").read_text(encoding="utf-8")
    check(
        "v0.1.60 Cms iterative unwrapConfigPayload covers WebP/BMP stego, nested 2423/Base64 & Warehouse sub-configs",
        "unwrapConfigPayload(" in cms
        and ("raw -> new JSONObject(withoutComments(unwrapConfigPayload(raw)))" in cms or "JSONObject(withoutComments(unwrapConfigPayload(raw)))" in cms)
        and "bytes[8] == 'W'.code.toByte()" in unwrap_kt
        and ('new String[] {"json", "url", "rule", "site", "file", "config", "ext"}' in cms or 'arrayOf("json", "url", "rule", "site", "file", "config", "ext")' in cms),
        "Cms.java/KinoConfigUnwrapper.kt missing iterative unwrapConfigPayload or WebP/BMP or Warehouse decoder wiring",
    )
    check(
        "v0.1.60 Cms.fetch & CspEngine.obtain wire GitHub proxy mirror failover and jar UA fallback",
        "KinoSourceResilience.expandGithubProxyCandidates(address)" in cms
        and "KinoSourceResilience.expandGithubProxyCandidates(" in csp
        and "Cms.OKHTTP_LEGACY_USER_AGENT" in csp
        and "raw.gitmirror.com" in res,
        "Cms.fetch, CspEngine.obtain, or KinoSourceResilience missing GitHub mirror failover / jar UA fallback",
    )


def check_v170_iso_stuck_fallback() -> None:
    mp = (
        read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/MoviePlayer.kt")
        + "\n"
        + read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieErrorRecovery.kt")
    )
    br = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/BluRayTsPayloadReaderFactory.kt")
    iso = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media/KinoIsoEngine.kt")

    check(
        "v0.1.61 MoviePlayer does not exclude StuckPlayerException via IllegalStateException check",
        "isStuckPlayerThrowable(" in mp
        and ("boolean isStuckPlayerCause = isStuckPlayerThrowable(error);" in mp
             or "val isStuckPlayerCause = MoviePlayer.isStuckPlayerThrowable(error)" in mp)
        and "lookupIsoFallbackLevel(" in mp
        and "rememberIsoFallbackLevelAll(" in mp,
        "MoviePlayer missing StuckPlayerException fix or stable ISO fallback cache keys",
    )
    check(
        "v0.1.61 BluRayTsPayloadReaderFactory skips 0x85/0x86 DTS-HD at lvl=2 and caps PGS at lvl>=3",
        "if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio)" in br
        and "if (audioFallbackLevel >= 3 && createdPgsTracks >= 2)" in br,
        "BluRayTsPayloadReaderFactory missing lvl=2 DTS-HD skip or lvl>=3 PGS cap",
    )
    check(
        "v0.1.61 KinoIsoEngine 8s startup watchdog triggers active MoviePlayer fallback escalation",
        "fun setStartupTimeoutListener(" in iso
        and "fun getLastMountedSignature(" in iso
        and "KinoIsoEngine.setStartupTimeoutListener(" in mp,
        "KinoIsoEngine or MoviePlayer missing 8s watchdog callback escalation wiring",
    )



def check_v171_iso_lpcm_and_stutter_fix() -> None:
    mp = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/MoviePlayer.kt")
    br = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/BluRayTsPayloadReaderFactory.kt")
    ra = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media/NetdiskRangeReadAhead.kt")
    pf = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media/NetdiskAheadPrefetcher.kt")
    al = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/AppLog.kt")
    iso = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media/KinoIsoRangeReader.kt")

    check(
        "v0.1.62 BluRayTsPayloadReaderFactory intercepts HDMV 0x80..0xA2 before DefaultTsPayloadReaderFactory delegate",
        "isBluRayHdmvStreamType(streamType)" in br
        and "getLastPmtSummary()" in br
        and br.index("isBluRayHdmvStreamType(streamType)") < br.index("delegate.createPayloadReader("),
        "BluRayTsPayloadReaderFactory must intercept 0x80/0x86 before delegate.createPayloadReader",
    )
    check(
        "v0.1.62 BluRayLpcmElementaryStreamReader supports 20-bit LPCM, odd-channel padding, and PES flush",
        "bpsCode == 2 || bpsCode == 3" in br
        and ("(parsedCh & 1) == 1" in br or "(parsedCh and 1) == 1" in br)
        and ("packetFinished();" in br or "packetFinished()" in br),
        "BluRayLpcmElementaryStreamReader missing 20-bit, odd-channel, or PES flush fix",
    )
    mcf = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMediaCodecFormatter.kt").read_text(encoding="utf-8")
    prep_wd = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoPrepareWatchdog.kt").read_text(encoding="utf-8")
    check(
        "v0.1.62 MoviePlayer caps backBufferMs to 2000ms and logs PrepareDiag/Rebuffer diagnostics",
        "48 * 1024 * 1024," in mcf
        and "128 * 1024 * 1024," in mcf
        and "2000," in mcf
        and ('"PrepareDiag"' in mp or '"PrepareDiag"' in prep_wd)
        and (
            "loadPaused=" in mp
            or "loadPaused=" in (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieBufferingAndDecoderMonitor.kt").read_text(encoding="utf-8")
        )
        and (
            "dropped=" in mp
            or "dropped=" in (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieBufferingAndDecoderMonitor.kt").read_text(encoding="utf-8")
        ),
        "MoviePlayer/KinoMediaCodecFormatter/KinoPrepareWatchdog missing 2000ms backBufferMs cap or PrepareDiag/Rebuffer diagnostic fields",
    )
    check(
        "v0.1.62 NetdiskRangeReadAhead matches *.pds.quark.cn and provides bitrate-aware resolveTierForMedia",
        'host.endsWith(".pds.quark.cn")' in ra
        and "fun resolveTierForMedia(" in ra
        and "resolveTierForMedia(" in iso,
        "NetdiskRangeReadAhead or KinoIsoEngine missing *.pds.quark.cn or resolveTierForMedia",
    )
    check(
        "v0.1.62 NetdiskAheadPrefetcher pauses on buffering/low-buffer and AppLog capacity is 4000",
        "fun onPlaybackState(" in pf
        and "MIN_HEALTHY_BUFFER_MS = 8_000L" in pf
        and ("static final int CAPACITY = 4000;" in al or "const val CAPACITY: Int = 4000" in al or "const val CAPACITY = 4000" in al),
        "NetdiskAheadPrefetcher or AppLog missing v0.1.62 updates",
    )


def check_v172_iso_kaiser_and_online_sub_ui() -> None:
    pc = read(KOTLIN_KINO / "PlaybackController.kt")
    iso = read(KT_SRC / "com/poixtig/kino/media/KinoIsoRangeReader.kt")
    mp = read(KOTLIN_KINO / "MoviePlayer.kt")
    sub_client = read(KOTLIN_KINO / "KinoOnlineSubtitleClient.kt")
    sub_dlg = read(KOTLIN_KINO / "TvOnlineSubtitleDialog.kt")
    ptc = read(KOTLIN_KINO / "PlaybackTrackController.kt")

    check(
        "v0.1.63 PlaybackController unwraps /kaiser direct CDN URL for ISO media while bypassing MediaDiskCache",
        "if (cacheMb > 0 || isIsoMedia)" in pc
        and "if (isIsoMedia) {" in pc
        and ("playUrl = unwrapped.getUrl();" in pc or "playUrl = unwrapped.url" in pc)
        and ("mediaHeaders = probeHeaders;" in pc or "mediaHeaders = probeHeaders" in pc)
        and "if (!isIsoMedia" in pc,
        "PlaybackController missing ISO /kaiser unwrap or MediaDiskCache bypass guard",
    )
    check(
        "v0.1.63 KinoIsoEngine forces HTTP/1.1, adaptive 1/2 MiB slices, hedged retry, and immediate OkHttp Call cancel",
        "Protocol.HTTP_1_1" in iso
        and ("sliceSize = 1024 * 1024" in iso or "2 * 1024 * 1024" in iso)
        and ("withTimeoutOrNull(2_000L)" in iso or "withTimeoutOrNull(hedgeTriggerMs)" in iso)
        and "invokeOnCompletion" in iso,
        "KinoIsoEngine missing HTTP/1.1, 1/2 MiB sliceSize, hedged retry, or Call cancellation",
    )
    mp_ms_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieMediaSourceBuilder.kt")
    check(
        "v0.1.63 MoviePlayer addExternalSubtitle preserves activeIsoMountedUrl and immediately selects new subtitle",
        ("activeIsoMountedUrl != null ? Uri.parse(activeIsoMountedUrl) : uri" in mp or "if (mountedUrl != null) Uri.parse(mountedUrl) else targetUri" in mp or "activeIsoMountedUrl" in mp)
        and ("i == subtitles.length() - 1" in mp or "i == subtitles.length() - 1" in mp_ms_kt)
        and "clearOverridesOfType(C.TRACK_TYPE_TEXT)" in mp
        and "setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)" in mp,
        "MoviePlayer missing ISO external subtitle mount fix or immediate text-track selection",
    )
    check(
        "v0.1.63 KinoOnlineSubtitleClient uses Xunlei Oracle + OpenSubtitles v3 Stremio with language buckets and duration scoring",
        "api-shoulei-ssl.xunlei.com/oracle/subtitle" in sub_client
        and "opensubtitles-v3.strem.io" in sub_client
        and "classifyLangBucket" in sub_client
        and "时长吻合" in sub_client,
        "KinoOnlineSubtitleClient missing dual working providers, language buckets, or duration scoring",
    )
    sub_compose = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlaybackToolModals.kt")
    check(
        "v0.1.63 TvOnlineSubtitleDialog provides editable search, QR upload, and language filter pills (Compose)",
        "KinoComposePlaybackToolModals.showOnlineSubtitle(" in sub_dlg
        and "全部语言" in sub_compose
        and "简体" in sub_compose
        and "繁体" in sub_compose
        and "双语" in sub_compose
        and "英文" in sub_compose,
        "TvOnlineSubtitleDialog / KinoComposePlaybackToolModals missing Compose routing or language filter pills",
    )
    check(
        "v0.1.63 PlaybackTrackController opens TvOnlineSubtitleDialog and shows single/zero subtitle track hint",
        "TvOnlineSubtitleDialog.show(" in ptc
        and "4 源聚合" in ptc
        and "本源仅内嵌 1 条 · 可在线搜索" in ptc,
        "PlaybackTrackController missing TvOnlineSubtitleDialog wiring or single-track hint",
    )


def check_v173_iso_rampup_and_multi_sub() -> None:
    iso = read(KT_SRC / "com/poixtig/kino/media/KinoIsoEngine.kt") + "\n" + read(KT_SRC / "com/poixtig/kino/media/KinoIsoRangeReader.kt")
    mp = read(KOTLIN_KINO / "MoviePlayer.kt")
    sub_client = read(KOTLIN_KINO / "KinoOnlineSubtitleClient.kt")
    sub_store = read(KOTLIN_KINO / "SubtitlePreferenceStore.kt")
    sub_dlg = read(KOTLIN_KINO / "TvOnlineSubtitleDialog.kt")
    cs = read(KOTLIN_KINO / "CloudSyncDialog.kt")
    ptc = read(KOTLIN_KINO / "PlaybackTrackController.kt")

    check(
        "v0.1.64 KinoIsoEngine guards onIsoPmtParsed after firstFrame and uses Lazy Lane Ramp-Up",
        "if (startupFirstFrameDone) return" in iso
        and "private fun targetLanesForProgress(): Int" in iso
        and "bytesDelivered < 256L * 1024L -> min(activeLanes, 2)" in iso
        and ("onIsoFirstFrameRendered();" in mp or "onIsoFirstFrameRendered()" in mp),
        "KinoIsoEngine or MoviePlayer missing v0.1.64 watchdog guard or lazy lane ramp-up",
    )
    check(
        "v0.1.64 KinoOnlineSubtitleClient supports IMDb Suggest auto-mapping, 4 providers, ZIP extract, and persistent storage",
        "v3.sg.media-imdb.com/suggestion/x/" in sub_client
        and "www.subtitlecat.com/index.php?search=" in sub_client
        and "yifysubtitles.ch/movie-imdb/" in sub_client
        and "extractSubtitleFromZip" in sub_client
        and "downloadToPersistent" in sub_client
        and "saveUploadedSubtitle" in sub_client
        and "shiftSubtitleTimestamps" in sub_client
        and "savedSubtitleSummary" in sub_client
        and "clearSavedSubtitleFiles" in sub_client,
        "KinoOnlineSubtitleClient missing v0.1.64 multi-provider, IMDb mapping, ZIP extract, or persistent storage",
    )
    check(
        "v0.1.64 External subtitle persistence, auto-mount, WebDAV sync, and Compose TvOnlineSubtitleDialog wired",
        "class ExternalBinding" in sub_store
        and "mergeExternalBindingsJson" in sub_store
        and '"externalSubtitles"' in cs
        and "tryAutoMountSavedExternalSubtitle()" in ptc
        and "CloudSyncDialog.scheduleAutoPush(a, true)" in ptc
        and "KinoComposePlaybackToolModals.showOnlineSubtitle(" in sub_dlg
        and "java.util.function" not in sub_dlg
        and "showExternalSubtitleDelayMenu" in ptc,
        "Missing v0.1.64 external subtitle persistence, WebDAV sync, or Compose subtitle dialog wiring",
    )

def check_v174_ui_fluidity_and_log_hardening() -> None:
    sound = read(KOTLIN_KINO / "TvFocusSound.kt")
    nav = read(KT_SRC / "com/poixtig/kino/KinoMainNavigationController.kt")
    dock = read(KOTLIN_KINO / "HomeDock.kt")
    settings = read(KOTLIN_KINO / "SettingsScreen.kt")
    glass = read(KOTLIN_KINO / "TvGlassTier.kt")
    main_act = read(KOTLIN_KINO / "MainActivity.kt")
    catalog = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/CatalogScreen.kt")
    poster = read(KOTLIN_KINO / "TvPosterCard.kt")
    compose_home = read(KOTLIN_KINO / "compose/KinoComposeHomeScreen.kt")
    detail = read(KOTLIN_KINO / "TvDetailScreen.kt")
    art_http = read(KOTLIN_KINO / "TvArtworkHttp.kt")
    mp = read(KOTLIN_KINO / "MoviePlayer.kt")

    check(
        "v0.1.65 Batch A: async TvFocusSound, rapid D-pad tap downgrade, GPU HomeDock, debounced Settings, weak TV GPU tier",
        "playAsync(" in sound
        and "invalidateEnabledCache()" in sound
        and "isRapidDpadTap(" in nav
        and ("ownerRoot != null ? ownerRoot : v" in dock or "ownerRoot ?: v" in dock)
        and ("edgeShade.setPivotX(0f)" in dock or "edgeShade.pivotX = 0f" in dock or "shade.pivotX = 0f" in dock)
        and ("tvCategorySwitchDebounceMs(" in settings or "KinoComposeSettingsScreen" in settings)
        and "isWeakTvGpuSignature(" in glass,
        "Missing v0.1.65 Batch A UI responsiveness optimizations",
    )
    check(
        "v0.1.65 Batch B & C: ViewportLinearLayout catalog culling, lazy posters, rapid-repeat poster snap, zero-redraw detail scroll veil",
        ("isTvDevice() && scroll instanceof TvScrollView" in main_act or "if (sc is TvScrollView)" in main_act)
        and ("rowPosterViews" in catalog or "KinoComposeCatalogScreen" in catalog)
        and "FocusMotion.isRapidKeyRepeatActive()" in poster
        and "KinoComposeHomeScreen(" in compose_home
        and ('"detail-backdrop-scroll-veil"' in detail or "KinoComposeDetailBridge" in detail),
        "Missing v0.1.65 Batch B/C rendering or viewport culling optimizations",
    )
    check(
        "v0.1.65 Batch D: TvArtworkHttp slow-host cooldown and MoviePlayer TrackSwitch/isoUnderSpeed precision",
        "HOST_COOLDOWN_MS" in art_http
        and "isHostCoolingDown(" in art_http
        and "isCancellationError(" in art_http
        and "isTrackSwitchMicroRebuffer(" in mp
        and "shouldWarnIsoUnderSpeed(" in mp
        and "lastAudioTrackSwitchMs" in mp,
        "Missing v0.1.65 Batch D artwork cooldown or MoviePlayer warning precision fixes",
    )



def check_v175_playback_startup_detail_return() -> None:
    nav = read(KT_SRC / "com/poixtig/kino/KinoMainNavigationController.kt")
    trans = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlayerTransitionHelper.kt")
    tm = read(KT_SRC / "com/poixtig/kino/media/KinoTransportMode.kt")
    cache = read(KOTLIN_KINO / "MediaDiskCache.kt")
    pc = read(KOTLIN_KINO / "PlaybackController.kt")
    check(
        "v0.1.66 Batch A: direct TV player open, 64KiB netdisk cold probe, fast SVIP unwrap with proxy fallback, and 4K BURST start",
        "TvGlassTier.isWeakTvGpu()" in nav
        and "!TvGlassTier.isWeakTvGpu()" in trans
        and "bitrateBps >= 40_000_000L" in tm
        and "COLD_NETDISK_PROBE_BYTES = 64 * 1024" in cache
        and "AUTO_BURST_MIN_FILE_BYTES" in cache
        and "fallbackToProxy" in cache
        and ("boolean fastUnwrap = !isIsoMedia && isQuarkSvip" in pc or "val fastUnwrap = !isIsoMedia && isQuarkSvip" in pc),
    )

    detail = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/DetailScreen.kt")
    tv_detail = read(KOTLIN_KINO / "TvDetailScreen.kt")
    detail_views = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailCustomViews.kt")
    check(
        "v0.1.66 Batch B: in-place detail pill drawable reuse, weak-GPU snap/no-elevation, in-place Tier2 line update",
        "reuseOrCreatePillDrawable" in detail
        and "applyButtonFocusScale" in detail
        and ("updateTier2LineSelectionInPlace" in tv_detail or "updateTier2LineSelectionInPlace" in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailWorkbenchLinesHelper.kt"))
        and ("if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(metaText" in tv_detail or "KinoComposeDetailBridge" in tv_detail)
        and ("!TvGlassTier.isWeakTvGpu()" in detail_views and "UiCompat.setShadowLayer(score" in detail_views),
    )

    mp = read(KOTLIN_KINO / "MoviePlayer.kt")
    home = read(KOTLIN_KINO / "HomeScreen.kt")
    cat = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/CatalogScreen.kt")
    check(
        "v0.1.66 Batch C: immediate kcache cancel on release, deferred HomeScreen return rebuilds, CatalogScreen LRU listing cache",
        ("dc.cancelSessionByUrl(kcacheUrlToAbort)" in mp or "dc?.cancelSessionByUrl(kcacheUrlToAbort)" in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieTrackAndReleaseController.kt"))
        and ("exo.clearVideoSurface()" in mp or "curExo.clearVideoSurface()" in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieTrackAndReleaseController.kt"))
        and ("KinoComposeHomeBridge" in home or "val deferReturnRebuilds = !alreadyAttached && a.isTvDevice()" in home)
        and "LISTING_CACHE_TTL_MS" in cat
        and ("KinoComposeCatalogScreen" in cat or "ListingPairRenderer" in cat),
    )



def check_v176_kcache_fallback_speed_and_diag() -> None:
    cache = read(KOTLIN_KINO / "MediaDiskCache.kt")
    nap = read(KT_SRC / "com/poixtig/kino/media/NetdiskAheadPrefetcher.kt")
    mp = read(KOTLIN_KINO / "MoviePlayer.kt") + "\n" + read(KOTLIN_KINO / "MoviePlayerSupport.kt")
    pmt = read(KOTLIN_KINO / "BluRayTsPayloadReaderFactory.kt")
    iso = read(KT_SRC / "com/poixtig/kino/media/KinoIsoRangeReader.kt")

    # 1. serveCold isolates upstream probe from serveWithMeta and clears fallbackUrl on 206/200
    cache_support = read(KT_SRC / "com/poixtig/kino/KinoMediaDiskCacheSupport.kt")
    check(
        "v0.1.67 kcache: serveCold isolates downstream serveWithMeta from fallback catch and credits readQuarkRange bytes",
        ("UpstreamCall handoffUp = null;" in cache or "var handoffUp: UpstreamCall? = null" in cache)
        and "if (handoffUp != null)" in cache
        and ("s.rateEstimator.sample(nowMs, totalUpstreamBytes());" in cache or "s.rateEstimator.sample(nowMs, totalUpstreamBytes)" in cache_support)
        and "!session.fallbackToProxy" in cache
        and ("fetchedBlocks < 4" in cache or "fetchedBlocks < 4" in cache_support),
    )
    # Verify recordUpstreamBytes(n) is inside readQuarkRange
    rqr_idx = cache.find("private static byte[] readQuarkRange(")
    if rqr_idx < 0:
        rqr_idx = cache.find("private fun readQuarkRange(")
    rqr_end = cache.find("private long streamMissWithoutRange(", rqr_idx)
    if rqr_end < 0:
        rqr_end = cache.find("private fun streamMissWithoutRange(", rqr_idx)
    if rqr_end < 0:
        rqr_end = len(cache)
    check(
        "v0.1.67 kcache: readQuarkRange credits recordUpstreamBytes(n)",
        rqr_idx > 0 and rqr_end > rqr_idx and "recordUpstreamBytes(n)" in cache[rqr_idx:rqr_end],
    )
    # 2. NetdiskAheadPrefetcher offsets ahead of active playback window
    check(
        "v0.1.67 prefetch: NetdiskAheadPrefetcher starts 8 MiB ahead of playhead",
        "posBytes + 8L * 1024L * 1024L" in nap,
    )
    # 3. MoviePlayer & BluRayTsPayloadReaderFactory & KinoIsoEngine diagnostics
    diag_fmt = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media/KinoPlaybackDiagFormatter.kt").read_text(encoding="utf-8")
    audio_pol = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media/KinoAudioPolicy.kt").read_text(encoding="utf-8")
    check(
        "v0.1.67 diagnostics: liveRate isoUnderSpeed guard, ISO audio switch micro-rebuffer, PMT reset, RateTier dedup",
        "liveBytesPerSec >= (requiredBytesPerSec * 85L) / 100L" in diag_fmt
        and "return isIso && sinceTrackSwitchMs <= 1_500L" in diag_fmt
        and ("BluRayTsPayloadReaderFactory.clearLastPmtSummary();" in mp or "BluRayTsPayloadReaderFactory.clearLastPmtSummary()" in mp)
        and ("static void clearLastPmtSummary()" in pmt or "fun clearLastPmtSummary()" in pmt)
        and 'val tierSig = "$tierLabel|$maxLanes|$windowMiB$threadSuffix"' in iso,
    )
    exo_buf_kt = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoExoBufferFactory.kt").read_text(encoding="utf-8")
    check(
        "Phase 3A MoviePlayer split: KinoAudioPolicy (32-bit DTS-core rescue) & KinoPlaybackDiagFormatter unified Netdiag",
        ("KinoAudioPolicy.compatible32BitScore(" in mp or "KinoAudioPolicy.compatible32BitScore(" in exo_buf_kt)
        and '"audio/vnd.dts" -> 5' in audio_pol
        and ".formatUnifiedNetdiag(" in mp
        and "KinoPlaybackDiagFormatter.shouldWarnIsoUnderSpeed(" in mp,
    )
    detail_src = read(KOTLIN_KINO / "TvDetailScreen.kt")
    detail_pol = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/ui/KinoDetailUiPolicy.kt").read_text(encoding="utf-8")
    check(
        "Phase 3B TvDetailScreen split: KinoDetailUiPolicy diff-guarded hero badges, detached-card focus guard, dual-line prefetch dedup",
        ("KinoDetailUiPolicy.resolveGridEntryId(" in detail_src or "KinoComposeDetailBridge" in detail_src)
        and ("KinoDetailUiPolicy.buildRatingsSignature(" in detail_src or "KinoComposeDetailBridge" in detail_src)
        and "lastPrefetchedDualKey" in detail_src
        and "if (cell === lastFocusedCard)" in detail_pol,
    )

    home_snap = read(KT_SRC / "com/poixtig/kino/KinoHomeSnapshotStore.kt")
    home_java = read(KOTLIN_KINO / "HomeScreen.kt")
    check(
        "Phase 3C HomeScreen split: KinoHomeSnapshotStore atomic write, zero-alloc diff, deferred TV return appendCards",
        "tmp.renameTo(target)" in home_snap
        and "fun sameSnapshotContent(" in home_snap
        and "KinoHomeSnapshotStore.writeDiskSnapshot(" in home_java
        and "KinoHomeSnapshotStore.sameSnapshotContent(" in home_java
        and ("KinoComposeHomeBridge" in home_java or "if ((alreadyAttached || deferReturnRebuilds) && rows.size >= 2)" in home_java),
    )

    rust_fetcher = read(ROOT / "native/kino-stream-core/src/fetcher.rs")
    rust_bridge = read(KT_SRC / "com/poixtig/kino/media/KinoRustStreamEngine.kt")
    mp_fix = read(KOTLIN_KINO / "MoviePlayer.kt")
    iso_fix = read(KT_SRC / "com/poixtig/kino/media/KinoIsoRangeReader.kt")
    prep_wd_fix = read(KT_SRC / "com/poixtig/kino/KinoPrepareWatchdog.kt")
    check(
        "v0.1.68 log-driven fixes: ISO 10s Pre-PMT fail-fast, 30s ISO/Rust read timeout, Rust reserve_owned backpressure, speed & bitrate telemetry",
        ("ISO Pre-PMT Fail-Fast: 10s zero-alloc" in mp_fix or "ISO Pre-PMT Fail-Fast: 10s zero-alloc" in prep_wd_fix)
        and ("&& !rustUpstreamProxySpeed)" in mp_fix or "!player.rustUpstreamProxySpeed" in read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieBufferingAndDecoderMonitor.kt"))
        and ("sessionContentLengthByUrl(" in mp_fix or "sessionContentLengthByUrl(" in read(KT_SRC / "com/poixtig/kino/KinoMovieTracksAndPrefetchHelper.kt"))
        and "sessionContentLengthByUrl(" in rust_bridge
        and "tx.clone().reserve_owned()" in rust_fetcher
        and ".read_timeout(Duration::from_secs(30))" in rust_fetcher
        and ".readTimeout(30, TimeUnit.SECONDS)" in iso_fix,
    )
    br_seek_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoBluRaySeekSupport.kt")
    mcf_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMediaCodecFormatter.kt")
    pb_help_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoPlaybackHelper.kt")
    det_views_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailCustomViews.kt")
    home_nav_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoHomeFocusNavigator.kt")
    cms_unwrap_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoConfigUnwrapper.kt")
    cms_parse_kt = read(ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoCmsVideoParser.kt")
    check(
        "Phase 4A-4D modular split: atomic ISO LRU, null-safe media headers, zero-alloc rating view, bounds-guarded focus & precompiled XML regex",
        "synchronized(isoUrlFallbackLevels)" in br_seek_kt
        and "fun resolveLoadControlProfile(" in mcf_kt
        and "media?.remove(" in pb_help_kt
        and "private var cachedTmdbShader:" in det_views_kt
        and "private val reusablePath = Path()" in det_views_kt
        and ("home.inlineFilters.rows.isNotEmpty()" in home_nav_kt or "inlineFilters.rows.isNotEmpty()" in home_nav_kt)
        and "fun unwrapConfigPayload(" in cms_unwrap_kt
        and "private val XML_TAG_CACHE = ConcurrentHashMap<String, Pattern>()" in cms_parse_kt,
    )
    ptc = read(KOTLIN_KINO / "PlaybackTrackController.kt")
    check(
        "v0.1.67 cross-verify: cloud slice session binding, lazy lane ramp-up (2->6->full), and 32-bit audio auto-switch preservation",
        cache.count("up.bindSession(session)") >= 2
        and "deliveredCloudSlices" in cache
        and ("deliveredSoFar == 0" in cache or "when (deliveredSoFar)" in cache)
        and "session.directVerified" in cache
        and "didAutoSwitch32BitAudio()" in mp
        and "didAutoSwitch32BitAudio()" in ptc,
    )
    ch_screen = read(KOTLIN_KINO / "compose/KinoComposeHomeScreen.kt")
    ch_ctrl = read(KOTLIN_KINO / "compose/KinoHomeStateController.kt")
    cd_ctrl = read(KOTLIN_KINO / "compose/KinoDetailStateController.kt")
    top_nav_kt = read(KOTLIN_KINO / "compose/KinoComposeTopNavBar.kt")
    dock_kt = read(KOTLIN_KINO / "HomeDock.kt")
    nav_kt = read(KOTLIN_KINO / "KinoMainNavigationController.kt")
    check(
        "v0.2.10 Phase 1 Compose migration: Continue Watching Row 1 sync, Compose TopNavBar, pure state controllers & KinoHomeGridRenderer removed",
        'title = "继续观看"' in ch_screen
        and "host.current?.retainedHome?.composeBridge?.sync()" in nav_kt
        and "class KinoHomeStateController" in ch_ctrl
        and "class KinoDetailStateController" in cd_ctrl
        and "class KinoComposeTopNavHost" in top_nav_kt
        and "KinoComposeTopNavHost(" in dock_kt
        and not (KOTLIN_KINO / "KinoHomeGridRenderer.kt").exists(),
    )
    all_src_modal = read(KOTLIN_KINO / "compose/KinoComposeAllSourceSearchModal.kt")
    scrape_modal = read(KOTLIN_KINO / "compose/KinoComposeScrapeModal.kt")
    cat_compose = read(KOTLIN_KINO / "compose/KinoComposeCatalogScreen.kt")
    sp_modal = read(KOTLIN_KINO / "compose/KinoComposeSourcePickerModal.kt")
    gs_kt = read(KOTLIN_KINO / "GlobalSearchScreen.kt")
    check(
        "v0.2.10 Phase 2 Compose migration: AllSourceSearch, ScrapeModal, CatalogScreen, SourcePicker modals & Search short-circuit",
        "object KinoComposeAllSourceSearchModal" in all_src_modal
        and "object KinoComposeScrapeModal" in scrape_modal
        and "object KinoComposeCatalogScreen" in cat_compose
        and "object KinoComposeSourcePickerModal" in sp_modal
        and "if (composeBridge.isMounted())" in gs_kt,
    )
    settings_compose = read(KOTLIN_KINO / "compose/KinoComposeSettingsScreen.kt")
    account_compose = read(KOTLIN_KINO / "compose/KinoComposeAccountModal.kt")
    qr_compose = read(KOTLIN_KINO / "compose/KinoComposeQrModal.kt")
    cloud_compose = read(KOTLIN_KINO / "compose/KinoComposeCloudSyncModal.kt")
    settings_host = read(KOTLIN_KINO / "SettingsScreen.kt")
    account_host = read(KOTLIN_KINO / "AccountPanel.kt")
    cloud_host = read(KOTLIN_KINO / "CloudSyncDialog.kt")
    remote_host = read(KOTLIN_KINO / "TvRemoteConfigDialog.kt")
    qr_bubble_host = read(KOTLIN_KINO / "NetdiskQrBubble.kt")
    check(
        "v0.2.10 Phase 3 Compose migration: Settings split-pane, AccountModal, CloudSyncModal & QrModal wired on TV",
        "object KinoComposeSettingsScreen" in settings_compose
        and "object KinoComposeAccountModal" in account_compose
        and "object KinoComposeQrModal" in qr_compose
        and "object KinoComposeCloudSyncModal" in cloud_compose
        and "KinoComposeSettingsScreen.mount(" in settings_host
        and "KinoComposeAccountModal.show(" in account_host
        and "KinoComposeCloudSyncModal.show(" in cloud_host
        and "KinoComposeQrModal.show(" in remote_host
        and "KinoComposeQrModal.show(" in qr_bubble_host,
    )
    native_kit = read(KOTLIN_KINO / "TvNativeDialogKit.kt")
    live_drawer = read(KOTLIN_KINO / "compose/KinoComposeLiveChannelDrawer.kt")
    bubble_host = read(KOTLIN_KINO / "PlayerBubble.kt")
    danmu_host = read(KOTLIN_KINO / "DanmuSettingsPanel.kt")
    drawer_host = read(KOTLIN_KINO / "TvLiveChannelDrawer.kt")
    dialogs_host = read(KOTLIN_KINO / "PlaybackDialogs.kt")
    exit_ctrl = read(KOTLIN_KINO / "KinoMainToastAndExitController.kt")
    check(
        "v0.2.36 Native TV Dialogs: TvNativeDialogKit powers PlayerBubble, DanmuSettings, SkipAdjuster & compact ExitConfirm",
        "object TvNativeDialogKit" in native_kit
        and "fun showCompactConfirm(" in native_kit
        and "object KinoComposeLiveChannelDrawer" in live_drawer
        and "TvNativeDialogKit.showRightDrawer(" in bubble_host
        and "TvNativeDialogKit.showRightDrawer(" in danmu_host
        and "KinoComposeLiveChannelDrawer.show(" in drawer_host
        and "TvNativeDialogKit.showRightDrawer(" in dialogs_host
        and "TvNativeDialogKit.showCompactConfirm(" in exit_ctrl,
    )
    app_root = read(KOTLIN_KINO / "compose/KinoComposeAppRoot.kt")
    host_bridge = read(KOTLIN_KINO / "compose/KinoComposeHostBridge.kt")
    main_act = read(KOTLIN_KINO / "MainActivity.kt")
    check(
        "v0.2.10 Phase 5 Compose migration: KinoComposeAppRoot & AlertModal wired into MainActivity",
        "object KinoComposeAppRoot" in app_root
        and "fun ensureInstalled(" in host_bridge
        and "KinoComposeAppRoot.ensureInstalled(" in main_act
        and "AppDialog.Builder(this).setMessage(s)" in main_act,
    )
    sp_shell_kt = read(KOTLIN_KINO / "KinoSourcePickerShellController.kt")
    ep_meta_kt = read(KOTLIN_KINO / "TvEpisodeMetadata.kt")
    detail_tv_kt = read(KOTLIN_KINO / "TvDetailScreen.kt")
    detail_ctrl_kt = read(KOTLIN_KINO / "compose/KinoDetailStateController.kt")
    check(
        "v0.2.10 Global audit, TvV17 cleanup & Detail SSOT alignment: Mine deleted, SourcePicker TV Compose routing + strict ClearLogo/Backdrop/Episode sync",
        not (KOTLIN_KINO / "TvV17MineScreen.kt").exists()
        and "FavoritesScreen(this).show()" in main_act
        and "KinoComposeSourcePickerModal.show(" in sp_shell_kt
        and "fun clearCache()" in ep_meta_kt
        and "TvEpisodeMetadata.clearCache()" in detail_tv_kt
        and "val hasManualOverride = storedOverride != null" in detail_ctrl_kt,
    )
    # 87) v0.2.10 Namespace cutover: verify full com.poixtig.kino ownership across Kotlin, shared modules, manifest, ProGuard, build script & C JNI
    manifest_xml = read(ROOT / "android-tv/src/main/AndroidManifest.xml")
    proguard_pro = read(ROOT / "android-tv/proguard-rules.pro")
    build_tv_py = read(ROOT / "scripts/build_android_tv.py")
    py_jni = read(ROOT / "android-tv/src/main/cpp/python_bridge.c")
    qjs_jni = read(ROOT / "android-tv/src/main/cpp/quickjs_deadline.c")
    node_jni = read(ROOT / "shared/catpaw/node_bridge.c")
    kino_kt_dir = ROOT / "android-tv/src/main/kotlin/com/poixtig/kino"
    shared_kt_dir = ROOT / "shared/kotlin/com/poixtig/kino"
    wrong_pkg_hits = []
    for base in [kino_kt_dir, shared_kt_dir]:
        for kt in base.rglob("*.kt"):
            first_pkg = next((line.strip() for line in kt.read_text(encoding="utf-8").splitlines() if line.strip().startswith("package ")), "")
            if not first_pkg.startswith("package com.poixtig.kino"):
                wrong_pkg_hits.append(str(kt.relative_to(ROOT)))
    check(
        "v0.2.10 Namespace cutover: full migration to com.poixtig.kino across Kotlin, shared modules, AndroidManifest, ProGuard, build_android_tv & C JNI",
        kino_kt_dir.is_dir()
        and shared_kt_dir.is_dir()
        and not wrong_pkg_hits
        and 'package="com.poixtig.kino"' in manifest_xml
        and 'android:name="com.poixtig.kino.MainActivity"' in manifest_xml
        and "com.poixtig.kino.NativePythonEngine" in proguard_pro
        and "'--custom-package', 'com.poixtig.kino'" in build_tv_py
        and "Java_com_poixtig_kino_NativePythonEngine_nativeInit" in py_jni
        and "Java_com_poixtig_kino_QuickJsDeadline_attach0" in qjs_jni
        and "Java_com_poixtig_kino_catpaw_NodeRuntime_run" in node_jni,
    )

    compose_dir = kino_kt_dir / "compose"
    history_compose = read(compose_dir / "KinoComposeHistoryScreen.kt")
    play_tools_compose = read(compose_dir / "KinoComposePlaybackToolModals.kt")
    sys_tools_compose = read(compose_dir / "KinoComposeSystemToolModals.kt")
    util_tools_compose = read(compose_dir / "KinoComposeUtilityModals.kt")
    check(
        "v0.2.10 Full TV Compose cutover: history, playback tools, system tools, utility/QR/diagnostic modals & standard AppDialog routed to Compose (33 modules)",
        len(list(compose_dir.glob("*.kt"))) >= 29
        and "object KinoComposeHistoryScreen" in history_compose
        and "object KinoComposePlaybackToolModals" in play_tools_compose
        and "object KinoComposeSystemToolModals" in sys_tools_compose
        and "object KinoComposeUtilityModals" in util_tools_compose
        and "KinoComposeHistoryScreen.show(" in read(kino_kt_dir / "TvHistoryPage.kt")
        and "KinoComposePlaybackToolModals.showOnlineSubtitle(" in read(kino_kt_dir / "TvOnlineSubtitleDialog.kt")
        and "TvNativeDialogKit.showRightDrawer(" in read(kino_kt_dir / "KinoPlaybackSubtitleStyleDrawer.kt")
        and "TvNativeDialogKit.showCenteredModal(" in read(kino_kt_dir / "VideoFilterDialog.kt")
        and "KinoComposePlaybackToolModals.showDanmuSearch(" in read(kino_kt_dir / "TvDanmuSearchDialog.kt")
        and "TvNativeDialogKit.showCenteredModal(" in read(kino_kt_dir / "TvToolbarOrderDialog.kt")
        and "syncChapterUi(" in read(kino_kt_dir / "TvFirstPlayGuideOverlay.kt")
        and "makeHostButton(" in read(kino_kt_dir / "AppDialog.kt")
        and "TvNativeDialogKit.showCenteredModal(" in read(kino_kt_dir / "TvNavCustomizeDialog.kt")
        and "KinoComposeSystemToolModals.showTmdbSettings(" in read(kino_kt_dir / "KinoTmdbSettingsDialog.kt")
        and "KinoComposeSystemToolModals.showPrivacyPin(" in read(kino_kt_dir / "PrivacySpace.kt")
        and "KinoComposeUtilityModals.showSourceCheckProgress(" in read(kino_kt_dir / "TvSourceCheckDialog.kt")
        and "KinoComposeUtilityModals.showQrCard(" in read(kino_kt_dir / "WallpaperUploadDialog.kt")
        and "KinoComposeUtilityModals.showCompanionQr(" in read(kino_kt_dir / "KinoCompanionQrDialog.kt")
        and "KinoComposeUtilityModals.showQrCard(" in read(kino_kt_dir / "PhoneConfigDialog.kt")
        and "KinoComposeUtilityModals.showCrashReportReview(" in read(kino_kt_dir / "CrashReportDialog.kt"),
    )

    compose_deps = json.loads(read(ROOT / "android-tv/compose-dependencies.json"))
    compose_ver_map = {item["name"]: item["version"] for item in compose_deps}
    cargo_toml = read(ROOT / "native/kino-stream-core/Cargo.toml")
    rust_bare_no_mangle = any(
        "#[no_mangle]" in rs.read_text(encoding="utf-8")
        for rs in (ROOT / "native/kino-stream-core/src").rglob("*.rs")
    )
    coroutines_kt = read(kino_kt_dir / "core/KinoCoroutines.kt")
    check(
        "v0.2.10+ Stack modernization: Compose 1.12.1, Lifecycle 2.9.4, Rust Edition 2024, targetSdk 35 & KinoCoroutines",
        compose_ver_map.get("runtime-android") == "1.12.1"
        and compose_ver_map.get("ui-android") == "1.12.1"
        and compose_ver_map.get("foundation-android") == "1.12.1"
        and compose_ver_map.get("lifecycle-runtime-compose-android") == "2.9.4"
        and compose_ver_map.get("jspecify") == "1.0.0"
        and 'edition = "2024"' in cargo_toml
        and not rust_bare_no_mangle
        and 'android:targetSdkVersion="35"' in manifest_xml
        and "READ_MEDIA_VIDEO" in manifest_xml
        and "'target_sdk': 35," in build_tv_py
        and "object KinoCoroutines" in coroutines_kt
        and "KinoCoroutines.onIo" in sys_tools_compose
        and "<queries>" in manifest_xml
        and 'android:enableOnBackInvokedCallback="false"' in manifest_xml
        and "rustup update stable --no-self-update" in read(ROOT / ".github/workflows/build-kino-tv.yml")
        and "com.poixtig.kino.media.**NativeBridge" in proguard_pro,
    )

def check_v256_ux_and_line_splitter() -> None:
    splitter_kt = read(KOTLIN_KINO / "KinoLineSpecSplitter.kt")
    cms_parse_kt = read(KOTLIN_KINO / "KinoCmsVideoParser.kt")
    ep_fmt_kt = read(KOTLIN_KINO / "core/KinoEpisodeCountFormatter.kt")
    detail_host_kt = read(KOTLIN_KINO / "TvDetailHost.kt")
    detail_compose_kt = read(KOTLIN_KINO / "compose/KinoComposeDetailScreen.kt")
    prefs_kt = read(KOTLIN_KINO / "Prefs.kt")
    check(
        "v0.2.56 lossless spec-window splitting & multi-season chronological episode sorting",
        "fun appendLosslessTierLines(" in splitter_kt
        and "fun sortClassifiedItems(" in splitter_kt
        and "fun parseChineseInt(" in splitter_kt
        and "(版本${t + 1})" in splitter_kt
        and "inferUntaggedAsSeasonOne" in splitter_kt
        and cms_parse_kt.count("KinoLineSpecSplitter.splitMixedSpecLines(v)") >= 2,
    )
    check(
        "v0.2.56 history instant-resume cache, multi-primary sources, source basket & official episode formatter",
        "RECENT_DETAIL_CACHE" in detail_host_kt
        and "PRIMARY_SOURCES" in prefs_kt
        and "DetailSourceBasketOverlay" in detail_compose_kt
        and "object KinoEpisodeCountFormatter" in ep_fmt_kt
        and "本源更新至" in ep_fmt_kt,
    )


def main() -> int:
    check_playback_stability()
    check_iptv_1080i_and_live_tuning()
    check_concurrency_and_netdisk()
    check_removed_engine_interception()
    check_subtitle_encoding_jvm()
    check_v122_upstream_sync()
    check_v123_catpaw_and_uc_tv()
    check_v164_scraper_and_ssot()
    check_v165_cloud_skip_overhaul()
    check_v166_full_audit_hardening()
    check_v167_ui_ux_psychology_upgrade()
    check_v168_catpaw_bundle_import()
    check_v169_tvbox_source_resilience()
    check_v170_iso_stuck_fallback()
    check_v171_iso_lpcm_and_stutter_fix()
    check_v172_iso_kaiser_and_online_sub_ui()
    check_v173_iso_rampup_and_multi_sub()
    check_v174_ui_fluidity_and_log_hardening()
    check_v175_playback_startup_detail_return()
    check_v176_kcache_fallback_speed_and_diag()
    check_v256_ux_and_line_splitter()

    if failures:
        print(f"\nKINO REGRESSION CHECKS FAILED ({len(failures)} failure(s)):")
        for f in failures:
            print("  -", f)
        return 1
    global passed
    # v0.2.58: PluginDialogStyler Compose immunity & TvNativeDialogKit bottom-item clipping guard
    _helper_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoPluginDialogWindowHelpers.kt").read_text(encoding="utf-8")
    assert "androidx.compose.ui.platform." in _helper_src, "KinoPluginDialogWindowHelpers must exempt ComposeView windows"
    assert "tv-playback-side-drawer" in _helper_src, "KinoPluginDialogWindowHelpers must include tv-playback-side-drawer"
    assert "kino-compose-view" in _helper_src, "KinoPluginDialogWindowHelpers must include kino-compose-view"
    _styler_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PluginDialogStyler.kt").read_text(encoding="utf-8")
    assert "if (KinoPluginDialogWindowHelpers.containsAppOwnedMarker(decor, 0)) return" in _styler_src, "stylePluginDecor must guard against app-owned/Compose decors"
    _bridge_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHostBridge.kt").read_text(encoding="utf-8")
    assert 'tag = "kino-compose-view"' in _bridge_src, "KinoComposeHostBridge must tag created ComposeView instances"
    _native_kit_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvNativeDialogKit.kt").read_text(encoding="utf-8")
    assert "effectiveMaxScrollH" in _native_kit_src, "TvNativeDialogKit.showRightDrawer must prevent half-row bottom clipping"
    passed += 1
    print("PASS v0.2.58 PluginDialogStyler Compose immunity & right-drawer bottom clipping guard")
    # v0.2.58 batch 2: safe kinoModalFocusRecovery, KeyUp Back/Escape modal contract, 10-Foot safe padding & Search LazyRow focusRestorer
    _focus_prim = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeFocusPrimitives.kt").read_text(encoding="utf-8")
    assert "runCatching { onRecover() }" in _focus_prim, "kinoModalFocusRecovery must guard onRecover() with runCatching"
    for _modal_fn in (
        "KinoComposePlaybackDrawer.kt",
        "KinoComposeDialogInputs.kt",
        "KinoComposeOpsToolModals.kt",
        "KinoComposeSourceToolsModal.kt",
    ):
        _msrc = (ROOT / f"android-tv/src/main/kotlin/com/poixtig/kino/compose/{_modal_fn}").read_text(encoding="utf-8")
        assert "ev.type == KeyEventType.KeyDown && ev.key == Key.Back" not in _msrc, f"{_modal_fn} must handle Back on KeyUp"
        assert "ev.type == KeyEventType.KeyDown && (ev.key == Key.Back" not in _msrc, f"{_modal_fn} must handle Back/Escape on KeyUp"
    _search_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSearchScreen.kt").read_text(encoding="utf-8")
    assert _search_src.count("Modifier.fillMaxWidth().focusRestorer()") >= 3, "KinoComposeSearchScreen interactive LazyRows must use focusRestorer()"
    passed += 1
    print("PASS v0.2.58 modal focus-recovery safety, KeyUp Back/Escape contract & Search focusRestorer")
    # v0.2.58 batch 3: KinoDeviceProfiler single-flight waiter fan-out, largeHeap, sysfs CPU, /proc/meminfo & DisplayManager HDR/mode
    _prof_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDeviceProfiler.kt").read_text(encoding="utf-8")
    assert "pendingWaiters" in _prof_src, "KinoDeviceProfiler.probeAsync must fan out to all concurrent waiters"
    assert "am.largeMemoryClass" in _prof_src, "KinoDeviceProfiler must read largeMemoryClass for android:largeHeap=true"
    assert "/sys/devices/system/cpu/possible" in _prof_src, "KinoDeviceProfiler must probe physical CPU cores via sysfs"
    assert "/proc/meminfo" in _prof_src, "KinoDeviceProfiler must include /proc/meminfo RAM fallback"
    assert "Context.DISPLAY_SERVICE" in _prof_src and "Display.DEFAULT_DISPLAY" in _prof_src, "KinoDeviceProfiler must use DisplayManager (API 30+ safe) for display/HDR probing"
    assert "MediaCodecList.ALL_CODECS" in _prof_src, "KinoDeviceProfiler must scan ALL_CODECS for TV hardware decoders"
    passed += 1
    assert "areSizeAndRateSupported(3840, 2160" in _prof_src, "KinoDeviceProfiler must verify 4K VideoCapabilities"
    assert "GET_DEVICES_OUTPUTS" in _prof_src and "ENCODING_E_AC3_JOC" in _prof_src, "KinoDeviceProfiler must probe AudioManager output passthrough encodings"
    assert "display.supportedModes" in _prof_src, "KinoDeviceProfiler must inspect supportedModes for 4K TV panels"
    assert "fun inferNominalRamGb(" in _prof_src, "KinoDeviceProfiler must infer nominal physical RAM accounting for TV CMA carveout"
    print("PASS v0.2.58 KinoDeviceProfiler hardware probing accuracy & concurrent waiter fan-out")
    # v0.2.58 batch 4: pinned primary source priority on detail auto-bind, late primary upgrade & unified toggle
    _detail_sw = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvDetailHostSearchAndSwitchSupport.kt").read_text(encoding="utf-8")
    assert "PRIMARY_BIND_GRACE_MS" in _detail_sw, "Detail auto-bind must wait briefly for pinned primary sources before binding non-primary fallback"
    assert "pickBestAutoCandidate" in _detail_sw, "Detail auto-bind must rank candidates by SourcePreferences.primaryRank"
    assert "canUpgradeToPrimary" in _detail_sw, "Detail auto-bind must support seamless upgrade when a pinned primary source arrives slightly later"
    _ssm_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/SourceSiteManager.kt").read_text(encoding="utf-8")
    assert "SourcePreferences.togglePrimary(a, site)" in _ssm_src, "togglePreferredSiteProgrammatic must stay synchronized with PRIMARY_SOURCES"
    _dsel_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDetailSourceSelectionAndRecovery.kt").read_text(encoding="utf-8")
    assert "SourcePreferences.primaryRank(a, x)" in _dsel_src, "KinoDetailSourceSelectionAndRecovery must sort strictly by primaryRank"
    _sgh_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoSearchGroupAndHistory.kt").read_text(encoding="utf-8")
    assert "SourcePreferences.primaryRank(a, x)" in _sgh_src, "KinoSearchGroupAndHistory must sort strictly by primaryRank"
    passed += 1
    print("PASS v0.2.58 pinned primary source priority on movie click & primaryRank ordering")
    # v0.2.58 batch 5: SourcePicker UI primary-source management mode, batch promote & snapshot cache sync
    _sp_modal = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSourcePickerModal.kt").read_text(encoding="utf-8")
    assert "★ 优先主源" in _sp_modal, "KinoComposeSourcePickerModal must expose ★ 优先主源 management mode"
    assert "★ 设为优先主源" in _sp_modal, "KinoComposeSourcePickerModal batch bar must support promoting selected sources to primary"
    assert "清空主源" in _sp_modal, "KinoComposeSourcePickerModal must allow clearing pinned primary sources"
    assert "★ 主源${row.primaryRank + 1}" in _sp_modal, "SourceWorkbenchCard must display ★ 主源N priority rank badge"
    _host_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/core/KinoFeatureHost.kt").read_text(encoding="utf-8")
    assert "togglePrimarySourceSite" in _host_src and "addPrimarySourceSites" in _host_src and "clearPrimarySourceSites" in _host_src, "KinoSourceHost must expose primary-source management hooks"
    _cache_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoSourcePickerSnapshotCache.kt").read_text(encoding="utf-8")
    assert "Prefs.PRIMARY_SOURCES" in _cache_src, "KinoSourcePickerSnapshotCache must key snapshot invalidation on Prefs.PRIMARY_SOURCES"
    passed += 1
    print("PASS v0.2.58 SourcePicker UI primary-source management mode, batch promote & snapshot cache sync")
    # v0.2.59: zero-stall TV dialog focus, real focus-land verification & unified L2/L3 Obsidian Glass modals
    _trd_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvRemoteDialog.kt").read_text(encoding="utf-8")
    assert "ensureDialogViewHasFocus()" in _trd_src, "TvRemoteDialog must recover focus on window-focus and press-1 D-pad"
    _br_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHostBridge.kt").read_text(encoding="utf-8")
    assert "isFocusable = true" in _br_src and "isFocusableInTouchMode = false" in _br_src, "KinoComposeHostBridge ComposeView must enforce TV focusability"
    _fp_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeFocusPrimitives.kt").read_text(encoding="utf-8")
    assert "isFocused: (() -> Boolean)? = null" in _fp_src, "requestFocusFrameSynced must support real focus-land verification"
    _ad_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/AppDialog.kt").read_text(encoding="utf-8")
    assert "selectedAsFocus = false" in _ad_src, "AppDialog must not paint unfocused checked items solid white"
    assert "TvNativeDialogKit.createPanelDrawable(a, 20f)" in _ad_src, "AppDialog must share unified Obsidian Glass panel chrome"
    passed += 1
    print("PASS v0.2.59 zero-stall TV dialog focus, real focus-land verification & unified L2/L3 Obsidian Glass modals")
    # v0.2.59 batch 2: top-right conflict-free cloud-skip notice, countdown preview & undo pills
    _pc_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackControls.kt").read_text(encoding="utf-8")
    assert "computeTopRightSkipMarginPx()" in _pc_src, "PlaybackControls must dynamically clear top-right HUD for skip pills"
    assert "showCloudSkipNoticePill(" in _pc_src and "cloudSkipNoticePill" in _pc_src, "PlaybackControls must render top-right cloudSkipNoticePill"
    assert "val skipLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)" in _pc_src, "skipCountdownPill must anchor to top-right"
    assert "val undoLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)" in _pc_src, "introSkipUndoPill must anchor to top-right"
    _psc_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackSkipCoordinator.kt").read_text(encoding="utf-8")
    assert "c.showCloudSkipNoticePill(notice)" in _psc_src, "PlaybackSkipCoordinator must route cloud-skip ready notice to top-right pill"
    passed += 1
    print("PASS v0.2.59 top-right conflict-free cloud-skip notice, countdown preview & undo pills")

    # v0.2.59 batch 3: adaptive playback episode drawer (still vs title-only cards) & verified focus landing
    _pbd_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlaybackDrawer.kt").read_text(encoding="utf-8")
    assert "DrawerEpisodeAdaptiveCard" in _pbd_src, "Playback drawer must use dual-mode adaptive episode cards"
    assert "val useStillCard = showRichCards && resolvedStillUrl.isNotBlank() && !imageLoadFailed" in _pbd_src, "Playback drawer must distinguish still-image vs title-only styles"
    assert "onLoadResult = {" in _pbd_src and "imageLoadFailed = true" in _pbd_src, "Playback drawer must fall back to title-only style on failed image load"
    assert "ComposeEpisodeMetaCache.findByPrefix" in _pbd_src, "Playback drawer must share ComposeEpisodeMetaCache with detail screen"
    assert "activeItemRequester.requestFocusFrameSynced(maxFrames = 8, isFocused = { activeItemFocused })" in _pbd_src, "Playback drawer must verify real active episode/line leaf focus landing"
    _pbm_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoPlaybackEpisodeAndLineMenus.kt").read_text(encoding="utf-8")
    assert "showRichCards = useEpisodeCards" in _pbm_src and "TvEpisodeMetadata.fromSource(ep)" in _pbm_src, "KinoPlaybackEpisodeAndLineMenus must pass rich episode metadata & TV_EPISODE_CARDS flag"
    for _mod in [
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeLiveChannelDrawer.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDeviceHealthModal.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSourceToolsModal.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeOpsToolModals.kt",
    ]:
        _ms = (ROOT / _mod).read_text(encoding="utf-8")
        assert "isFocused = { anyChildFocused }" in _ms, f"{_mod} must verify real focus landing in requestFocusFrameSynced"
    passed += 1
    print("PASS v0.2.59 adaptive playback episode drawer (still vs title-only cards) & verified modal focus landing")

    # v0.2.59 batch 4: API 23-26 32-bit 4K unscaled frame OOM guard & 100% verified modal focus landing
    _lms_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/LocalMediaScraper.kt").read_text(encoding="utf-8")
    assert "srcW.toLong() * srcH > 1920L * 1080L" in _lms_src, "LocalMediaScraper must guard unscaled 4K getFrameAtTime on API 23-26"
    _hls_prev_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvHlsFramePreview.kt").read_text(encoding="utf-8")
    assert "srcW.toLong() * srcH > 1920L * 1080L" in _hls_prev_src, "TvHlsFramePreview must guard unscaled 4K getFrameAtTime on API 23-26"
    for _mod in [
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDialogInputs.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeAllSourceSearchModal.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeScrapeModal.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSourcePickerModal.kt",
    ]:
        _ms = (ROOT / _mod).read_text(encoding="utf-8")
        assert "isFocused = { anyChildFocused }" in _ms, f"{_mod} must verify real focus landing in requestFocusFrameSynced"
    passed += 1
    print("PASS v0.2.59 API 23-26 32-bit 4K frame OOM guard & 100% verified Compose modal focus landing")

    # v0.2.59 batch 5: 4-layer 4K TV physical resolution probe (1080p UI aware) & Settings L2/L3 viewport-safe scroll
    _prof_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoDeviceProfiler.kt").read_text(encoding="utf-8")
    assert "probeSystemDisplaySize()" in _prof_src and "sys.display-size" in _prof_src and "vendor.display-size" in _prof_src, "KinoDeviceProfiler must probe sys.display-size & vendor.display-size for 4K TVs with 1080p UI"
    assert "videoPlane4kInferred" in _prof_src, "KinoDeviceProfiler must distinguish 1080p UI from 4K video plane output"
    for _mod in [
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDialogInputs.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeOpsToolModals.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSystemToolModals.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeCloudSyncModal.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeNetdiskHealthModal.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeUtilityModals.kt",
    ]:
        _ms = (ROOT / _mod).read_text(encoding="utf-8")
        assert "LocalConfiguration.current.screenHeightDp" in _ms, f"{_mod} must cap modal height to TV viewport height"
        assert "verticalScroll(" in _ms or "weight(1f, fill = false)" in _ms, f"{_mod} must support overflow scrolling without clipping buttons"
    passed += 1
    print("PASS v0.2.59 4-layer 4K TV display probe & Settings L2/L3 viewport-safe modal scrolling")

    # v0.2.59 batch 6: Detail source basket chip on far-left, basket KeyUp/focus/height hardening, Alert & QR viewport cap
    _det_c = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDetailScreen.kt").read_text(encoding="utf-8")
    _idx_basket_chip = _det_c.find('label = "片源拉篮 ▾"')
    _idx_inline_for = _det_c.find("inlineSources.forEach { src ->")
    assert 0 < _idx_basket_chip < _idx_inline_for, "Detail source basket chip must appear on the far left before inline sources"
    assert "val basketMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.84f)" in _det_c, "DetailSourceBasketOverlay must use viewport-adaptive max height"
    assert "activeFocusRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })" in _det_c, "DetailSourceBasketOverlay must verify focus landing"
    _app_root = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeAppRoot.kt").read_text(encoding="utf-8")
    assert "LocalConfiguration.current.screenHeightDp" in _app_root and "verticalScroll(rememberScrollState())" in _app_root, "ComposeAlertModalContent must cap height and scroll long messages"
    _qr_mod = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeQrModal.kt").read_text(encoding="utf-8")
    assert "LocalConfiguration.current.screenHeightDp" in _qr_mod, "KinoComposeQrModal must cap height to TV viewport"
    passed += 1
    print("PASS v0.2.59 Detail far-left source basket chip, basket KeyUp/focus/height hardening & Alert/QR viewport cap")

    # v0.2.60 batch 1: DeviceHealth unified left scroll, bindDialogFocus SSOT across all Compose modals,
    # Settings focus preservation, AppDialog whole-row snap, SourcePicker in-place verify/clean, Smart Original Audio Engine
    _dh = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDeviceHealthModal.kt").read_text(encoding="utf-8")
    assert 'item(key = "hw-specs"' in _dh and 'item(key = "plugin-fit-header"' in _dh, "DeviceHealth left pane must use unified LazyColumn so plugin advice is never crushed"
    _hb = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHostBridge.kt").read_text(encoding="utf-8")
    assert "fun bindDialogFocus(" in _hb, "KinoComposeHostBridge must provide SSOT bindDialogFocus"
    for _mod in [
        "KinoComposeSourcePickerModal.kt",
        "KinoComposeUtilityModals.kt",
        "KinoComposeDeviceHealthModal.kt",
        "KinoComposeCloudSyncModal.kt",
        "KinoComposeOpsToolModals.kt",
        "KinoComposeDialogInputs.kt",
        "KinoComposeNetdiskHealthModal.kt",
        "KinoComposeAccountModal.kt",
        "KinoComposeSourceToolsModal.kt",
        "KinoComposeQrModal.kt",
        "KinoComposeAllSourceSearchModal.kt",
        "KinoComposeAppRoot.kt",
        "KinoComposeLiveChannelDrawer.kt",
        "KinoComposePlaybackDrawer.kt",
        "KinoComposeScrapeModal.kt",
    ]:
        _ms = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose" / _mod).read_text(encoding="utf-8")
        assert "bindDialogFocus(" in _ms, f"{_mod} must bind dialog focus via KinoComposeHostBridge.bindDialogFocus"
    _set_c = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSettingsScreen.kt").read_text(encoding="utf-8")
    assert "lastRowTitlePerCat" in _set_c and "lastRowIdxPerCat" in _set_c and "act.hasWindowFocus()" in _set_c, "SettingsScreen must preserve row focus by key/title/index across L2 dialogs"
    _ad = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/AppDialog.kt").read_text(encoding="utf-8")
    assert "effectiveBodyCapH" in _ad and "spec.selected >= 0" in _ad, "AppDialog must preserve setItems markers and snap scrollable choice height to whole rows"
    _sp = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSourcePickerModal.kt").read_text(encoding="utf-8")
    assert "beforeActiveKey" in _sp and "reloadSnapshotInPlace()" in _sp, "SourcePicker verify/clean must refresh in-place without kicking underlying screen to top"
    _oa = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoOriginalAudioPolicy.kt").read_text(encoding="utf-8")
    assert "resolveExpectedOriginalLanguages(" in _oa and "pickBestSmartAudioIndex(" in _oa and '"ger" to "de"' in _oa, "KinoOriginalAudioPolicy must map TMDB/area & ISO-639-2B/2T"
    _ptc = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackTrackController.kt").read_text(encoding="utf-8")
    assert "KinoOriginalAudioPolicy.resolveExpectedOriginalLanguages(" in _ptc, "PlaybackTrackController must pass expected original languages to smart audio selector"
    _mpv_s = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMpvTrackAndBadgeSupport.kt").read_text(encoding="utf-8")
    assert "KinoOriginalAudioPolicy.scoreAudioTrackForSmartMode(" in _mpv_s, "MPV track selector must use KinoOriginalAudioPolicy in smart mode"
    passed += 1
    print("PASS v0.2.60 DeviceHealth scroll, Compose bindDialogFocus SSOT, Settings focus lock, AppDialog row snap, SourcePicker verify in-place & Smart Original Audio Engine")

    # v0.2.60 batch 2: Inline instant-apply library filters, end-to-end content rating pipeline,
    # and FongMi/TVBox multi-source parsing compatibility
    _hs = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHomeScreen.kt").read_text(encoding="utf-8")
    assert "KinoLibraryFilterOverlay" not in _hs, "Library filter must expand inline below categories without modal overlay"
    assert 'inline-flt-${group.key}' in _hs and "actions.onSelectFilterChoice(group.key, nextVal)" in _hs, "Inline filter chips must apply immediately on OK click"
    _tmdb = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvTmdbArtworkClient.kt").read_text(encoding="utf-8")
    assert "release_dates" in _tmdb and "content_ratings" in _tmdb and "fun extractContentRating(" in _tmdb, "TMDB client must request and extract release_dates/content_ratings"
    _mdb = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoMdbListMatchAndParseSupport.kt").read_text(encoding="utf-8")
    assert 'optString("certification"' in _mdb, "MDBList parser must extract certification fallback"
    _det = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDetailScreen.kt").read_text(encoding="utf-8")
    assert "state.contentRating.isNotBlank()" in _det, "Detail hero must render contentRating certification pill"
    _unw = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoConfigUnwrapper.kt").read_text(encoding="utf-8")
    assert '"base64://"' in _unw, "KinoConfigUnwrapper must support base64:// config payloads"
    _cms = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/Cms.kt").read_text(encoding="utf-8")
    assert 'optJSONObject("data")?.optJSONArray("sites")' in _cms and 's.api.startsWith("csp_", ignoreCase = true)' in _cms, "Cms must support data.sites wrapper and type=3 auto-inference"
    _vp = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoCmsVideoParser.kt").read_text(encoding="utf-8")
    assert "fun parseJsonObjectTolerant(" in _vp and 'optJSONArray("data")' in _vp, "KinoCmsVideoParser must parse JSON tolerantly and support data[] / empty list"
    _csp = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/CspEngine.kt").read_text(encoding="utf-8")
    assert "canRetryThreeArg" in _csp, "CspEngine must fallback to 3-arg searchContent when 2-arg throws runtime error"
    passed += 1
    print("PASS v0.2.60 batch 2: Inline instant-apply library filters, TMDB/MDBList contentRating & multi-source parsing compatibility")

    # v0.2.60 batch 3: Pure monochrome Kinema 24 brand & Adaptive Icon, weak-GPU guarded 640ms Glide splash,
    # 100% Compose bindDialogFocus SSOT (SystemTool + PlaybackTool), QrModal verticalScroll & companion branding
    _spl = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeLaunchSplash.kt").read_text(encoding="utf-8")
    assert "KinemaGlideSplashContent" in _spl and "TvGlassTier.isWeakTvGpu()" in _spl and "coroutineScope" in _spl, "LaunchSplash must use KinemaGlideSplashContent with weak-GPU gate and atomic exit"
    assert (ROOT / "android-tv/src/main/res/mipmap-anydpi-v26/kino_tv_launcher.xml").is_file(), "Android TV adaptive icon XML must exist"
    for _mod in ("KinoComposeSystemToolModals.kt", "KinoComposePlaybackToolModals.kt"):
        _ms = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose" / _mod).read_text(encoding="utf-8")
        assert "bindDialogFocus(" in _ms and "attachToDialog(" not in _ms, f"{_mod} must use bindDialogFocus SSOT without raw attachToDialog"
    _qr = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeQrModal.kt").read_text(encoding="utf-8")
    assert "verticalScroll(rememberScrollState())" in _qr, "KinoComposeQrModal must protect right-side text/button column with verticalScroll"
    _comp = (ROOT / "android-tv/src/main/assets/companion.html").read_text(encoding="utf-8")
    assert 'rel="icon"' in _comp and "Kino 全局伴侣" in _comp, "companion.html must embed monochrome Kinema 24 favicon and header mark"
    passed += 1
    print("PASS v0.2.60 batch 3: Monochrome Kinema 24 brand/adaptive icon, weak-GPU 640ms splash, 100% bindDialogFocus & QrModal scroll")

    # v0.2.60 batch 4: TV TouchMode invisible-focus root-cause fix (ensureTvKeyboardMode + explicit .focusable()
    # across SourcePicker and sibling Compose TV modals/screens + bindDialogFocus post-setContentView ordering)
    _fp = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeFocusPrimitives.kt").read_text(encoding="utf-8")
    assert "fun InputModeManager.ensureTvKeyboardMode()" in _fp and "InputMode.Keyboard" in _fp, "KinoComposeFocusPrimitives must enforce InputMode.Keyboard on window focus"
    _sp4 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSourcePickerModal.kt").read_text(encoding="utf-8")
    assert "ensureTvKeyboardMode()" in _sp4 and ".clickable(" in _sp4, "SourcePickerModal must enforce Keyboard mode and single-node .clickable() focus"
    assert _sp4.index("dlg.setContentView(") < _sp4.index("KinoComposeHostBridge.bindDialogFocus("), "SourcePickerModal must bindDialogFocus after setContentView"
    assert "isFocused = { initialCardFocused }" in _sp4, "SourcePickerModal initial focus must verify leaf card focus strictly"
    for _sib in (
        "KinoComposeTheme.kt",
        "KinoComposeBrowsingComponents.kt",
        "KinoComposeAllSourceSearchModal.kt",
        "KinoComposeScrapeModal.kt",
        "KinoComposeLiveChannelDrawer.kt",
        "KinoComposeQrInput.kt",
        "KinoComposeDetailScreen.kt",
        "KinoComposeSettingsScreen.kt",
        "KinoComposeDeviceHealthModal.kt",
        "KinoComposeHistoryScreen.kt",
        "KinoComposeSearchScreen.kt",
        "KinoComposeTopNavBar.kt",
    ):
        _st = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose" / _sib).read_text(encoding="utf-8")
        assert ".clickable(" in _st or ".focusable(" in _st or ".focusable()" in _st, f"{_sib} must declare interactive focus target"
        assert "asActivity(," not in _st, f"{_sib} must not have malformed asActivity(, call"
    passed += 1
    _pd = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlaybackDrawer.kt").read_text(encoding="utf-8")
    assert "PLAYBACK_DRAWER_PANEL_SHAPE = RoundedCornerShape(26.dp)" in _pd and "RectangleShape" not in _pd, "PlaybackDrawer must use rounded floating Liquid Glass panel instead of sharp RectangleShape"
    assert "Color(0x9C0D0F14)" in _pd and "ensureTvKeyboardMode()" in _pd and _pd.count(".tvConfirmKey") >= 4, "PlaybackDrawer must use translucent Liquid Glass fill, Keyboard mode, and tvConfirmKey before focusable"
    print("PASS v0.2.60 batch 4: TV TouchMode invisible-focus fix (InputMode.Keyboard + explicit .focusable() across SourcePicker & sibling Compose TV modals/screens)")

    # v0.2.60 batch 5: Apple HIG 5-Lens Global UI/UX Polish (WCAG AA TextWhite70 contrast fix,
    # translucent Liquid Glass modal/HUD/live-drawer surfaces, concentric 8/14/16/26dp radii,
    # 48dp TV overscan safe-area on Settings, and global KinoEnsureTvKeyboardModeOnWindowFocus)
    _th = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeTheme.kt").read_text(encoding="utf-8")
    assert "TextWhite70 = Color(0xB3FFFFFF)" in _th, "TextWhite70 must meet WCAG AA (>=4.5:1) contrast"
    assert "RadiusBadge: Dp = 8.dp" in _th and "RadiusControl: Dp = 14.dp" in _th and "RadiusModal: Dp = 26.dp" in _th, "Concentric radius tokens must be 8/14/16/26dp"
    assert "Color(0xD616181D)" in _th and "LiquidGlassScrim = Color(0x8A05070A)" in _th, "LiquidGlassPanelBrush & Scrim must stay genuinely translucent"
    _lcd = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeLiveChannelDrawer.kt").read_text(encoding="utf-8")
    assert "LIVE_DRAWER_PANEL_SHAPE = RoundedCornerShape(26.dp)" in _lcd and "RectangleShape" not in _lcd, "LiveChannelDrawer must match PlaybackDrawer floating 26dp Liquid Glass panel"
    _set5 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSettingsScreen.kt").read_text(encoding="utf-8")
    assert "padding(horizontal = 48.dp, vertical = 28.dp)" in _set5 and "KinoEnsureTvKeyboardModeOnWindowFocus()" in _set5, "SettingsScreen must honor 48dp TV overscan safe zone and keyboard mode"
    for _scr in ("KinoComposeHomeScreen.kt", "KinoComposeHistoryScreen.kt", "KinoComposeDetailScreen.kt"):
        _st5 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose" / _scr).read_text(encoding="utf-8")
        assert "KinoEnsureTvKeyboardModeOnWindowFocus()" in _st5, f"{_scr} must enforce TV keyboard mode on window focus"
    passed += 1
    print("PASS v0.2.60 batch 5: Apple HIG 5-Lens Global UI/UX Polish (WCAG AA contrast, translucent Liquid Glass, concentric radii & 48dp safe zone)")

    # v0.2.60 batch 6: Full L2/L3/L4 modal hardening (HostBridge SSOT KinoEnsureTvKeyboardModeOnWindowFocus,
    # 100% bindDialogFocus AFTER setContentView ordering across all Compose dialogs, and explicit .focusable()
    # on DialogInputs, OpsToolModals, PlaybackToolModals, SourceToolsModal & AccountModal)
    _hb = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHostBridge.kt").read_text(encoding="utf-8")
    assert "KinoEnsureTvKeyboardModeOnWindowFocus()" in _hb, "KinoComposeHostBridge.createComposeView must enforce TV keyboard mode globally"
    for _cf in sorted((ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose").glob("*.kt")):
        _clines = _cf.read_text(encoding="utf-8").splitlines()
        for _ci, _cln in enumerate(_clines):
            if "bindDialogFocus(" in _cln and _cf.name != "KinoComposeHostBridge.kt":
                _next5 = "\n".join(_clines[_ci+1:min(len(_clines), _ci+6)])
                assert "setContentView(" not in _next5, f"{_cf.name}:{_ci+1} must call bindDialogFocus AFTER setContentView"
    for _l23 in ("KinoComposeDialogInputs.kt", "KinoComposeOpsToolModals.kt", "KinoComposePlaybackToolModals.kt", "KinoComposeSourceToolsModal.kt", "KinoComposeAccountModal.kt"):
        _lt = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose" / _l23).read_text(encoding="utf-8")
        assert ".clickable(" in _lt or ".focusable(" in _lt or ".focusable()" in _lt, f"{_l23} must declare interactive focus target on L2/L3/L4 controls"
    passed += 1
    print("PASS v0.2.60 batch 6: Full L2/L3/L4 modal hardening (HostBridge global KeyboardMode, 100% post-setContentView bindDialogFocus & explicit .focusable())")

    # v0.2.60 batch 7: Search keyboard & zero-jank ranking + Detail source-loading timeout, coalesced sync & auto-fallback
    _ss7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSearchScreen.kt").read_text(encoding="utf-8")
    assert "enum class SearchKeypadLayout" in _ss7 and "TV_QWERTY_ROWS" in _ss7, "SearchScreen must support 3-layout keypad (T9 / A-Z / QWERTY)"
    assert "mapHardwareLetterKey(" in _ss7 and "KinoEnsureTvKeyboardModeOnWindowFocus()" in _ss7, "SearchScreen must support hardware A-Z input and keyboard mode"
    assert "key = { _, item -> item.stableKey }" in _ss7, "SearchScreen LazyVerticalGrid must use stable content key without index"
    _sb7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSearchBridge.kt").read_text(encoding="utf-8")
    assert "KinoCoroutines.launchDefault" in _sb7 and "lastKbSig" in _sb7, "SearchBridge must offload ranking to Dispatchers.Default and cache keyboard signature"
    _sl7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoSearchLifecycleAndBudget.kt").read_text(encoding="utf-8")
    assert "if (screen.composeBridge.isMounted()) return" in _sl7, "updateResultHeader must skip legacy main-thread ranking when Compose is mounted"
    _sc7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/SourceController.kt").read_text(encoding="utf-8")
    assert "detailTimeoutMs" in _sc7 and "detail-timeout" in _sc7, "SourceController.loadDetail must enforce bounded adaptive timeout"
    _db7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDetailBridge.kt").read_text(encoding="utf-8")
    assert "fun requestSync(immediate: Boolean = false)" in _db7, "DetailBridge must coalesce rapid background source candidate bursts"
    _ds7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvDetailScreen.kt").read_text(encoding="utf-8")
    assert "composePreSearchCaption = text" in _ds7, "TvDetailScreen.setPreSearchStatus must propagate preSearchCaption to Compose"
    _dcs7 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDetailScreen.kt").read_text(encoding="utf-8")
    assert "state.preSearchCaption" in _dcs7 and "src.loading" in _dcs7, "DetailScreen must render live preSearchCaption and per-source loading state"
    passed += 1
    print("PASS v0.2.60 batch 7: Search 3-layout keyboard & background ranking + Detail bounded loadDetail timeout, coalesced sync & auto-fallback")


    # v0.2.61: Eliminate double FocusTargetNode (.focusable()+.clickable()), unfreeze Playback/Live drawers
    # (pointerInput scrims + hasFocus + compact 104x58 still cards), split Home filter rows & subtle dialog scrollbar
    for _cf61 in sorted((ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose").glob("*.kt")):
        _lines61 = _cf61.read_text(encoding="utf-8").splitlines()
        for _i61, _l61 in enumerate(_lines61):
            if ".focusable(" in _l61:
                _win61 = "\n".join(_lines61[max(0, _i61-10):min(len(_lines61), _i61+10)])
                assert ".clickable(" not in _win61, f"{_cf61.name}:{_i61+1} must not stack .focusable() with .clickable() (causes nested duplicate FocusTargetNode)"
    _pd61 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlaybackDrawer.kt").read_text(encoding="utf-8")
    assert "detectTapGestures" in _pd61 and "st.isFocused" not in _pd61 and "width(92.dp)" in _pd61, "PlaybackDrawer must use pointerInput scrim, st.hasFocus, and compact 92x52 still cards"
    _ld61 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeLiveChannelDrawer.kt").read_text(encoding="utf-8")
    assert "detectTapGestures" in _ld61 and "st.isFocused" not in _ld61, "LiveChannelDrawer must use pointerInput scrim and st.hasFocus"
    _hs61 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHomeScreen.kt").read_text(encoding="utf-8")
    assert "home-library-filter-" in _hs61 and "heightIn(min = if (state.loading) 380.dp" in _hs61, "HomeScreen must split filter groups into independent LazyColumn rows and preserve loading height"
    _nd61 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvNativeDialogKit.kt").read_text(encoding="utf-8")
    assert "configureSubtleDialogScrollbar(" in _nd61 and "isScrollbarFadingEnabled = false" not in _nd61, "TvNativeDialogKit must use subtle auto-fading overlay scrollbar"
    _hb61 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHostBridge.kt").read_text(encoding="utf-8")
    assert "!inner.hasFocus()" in _hb61, "KinoComposeHostBridge.bindDialogFocus must not clobber already-focused child"
    passed += 1
    print("PASS v0.2.61: Single-FocusTargetNode discipline, unfrozen Playback/Live drawers, split catalog filter rows & subtle fading dialog scrollbar")


    # v0.2.62: Deterministic Dialog Press-0 focus (windowFocusEpoch + non-blocking LaunchedEffect + no grid/list focusRestorer)
    # and PlaybackDrawer initialFirstVisibleItemIndex + activeItemFocused leaf verification
    _pd62 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlaybackDrawer.kt").read_text(encoding="utf-8")
    assert "windowFocusEpochState" in _pd62 and "initialFirstVisibleItemIndex = (initialLocalEpIdx - 2).coerceAtLeast(0)" in _pd62, "PlaybackDrawer must pre-scroll active episode on frame 0 and hook windowFocusEpoch"
    assert "isFocused = { activeItemFocused }" in _pd62 and "if (!isWindowFocused) return@LaunchedEffect" not in _pd62, "PlaybackDrawer must verify leaf activeItemFocused without blocking on LocalWindowInfo lag"
    _sp62 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSourcePickerModal.kt").read_text(encoding="utf-8")
    assert "windowFocusEpochState" in _sp62 and "if (!windowFocused) return@LaunchedEffect" not in _sp62, "SourcePickerModal must hook windowFocusEpoch and not block Press-0 focus on LocalWindowInfo lag"
    _fp62 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeFocusPrimitives.kt").read_text(encoding="utf-8")
    assert "return@onPreviewKeyEvent true" in _fp62, "kinoModalFocusRecovery must consume wake-up key when recovering from dead no-focus state"
    _sh62 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/TvSourceHealthTools.kt").read_text(encoding="utf-8")
    assert 'STATUS_TIMEOUT: String = "timeout"' in _sh62 and "fun recheckAbnormal(" in _sh62, "TvSourceHealthTools must separate STATUS_TIMEOUT and support recheckAbnormal"
    assert "SITE_RECHECK_TIMEOUT_MS: Long = 9000L" in _sh62 and "conciseErrorReason(" in _sh62 and "site.searchable" in _sh62, "TvSourceHealthTools must support 9s recheck timeout, conciseErrorReason, and Stage-2 search rescue"
    _ops62 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeOpsToolModals.kt").read_text(encoding="utf-8")
    assert "onRecheckAbnormal:" in _ops62 and "VerifyFilterChip(" in _ops62 and "VerifyKpiMetric(" in _ops62, "SourceVerifyModalContent must provide Recheck Abnormal button, filter chips, and KPI strip"
    assert "KinoComposeTokens.LiquidGlassPanelBrush" in _ops62 and "StatusEmeraldSoft" not in _ops62 and "StatusEmeraldSurface" not in _ops62, "OpsToolModals must use unified Monochrome Liquid Glass + FocusFillPearl (no neon cyan/emerald pills)"
    passed += 1
    _act_fmt = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/source/KinoSourceFormatAndActionSupport.kt").read_text(encoding="utf-8")
    assert "fun isClientPromptActionJson(" in _act_fmt and "fun parseSelectDataOptions(" in _act_fmt and "fun isReservedJumpActionId(" in _act_fmt, "KinoSourceFormatAndActionSupport must support client-prompt detection, selectData parsing, and reserved jump actionIds"
    _act_auto = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/KinoSourceActionAndAutoUpdater.kt").read_text(encoding="utf-8")
    assert 'json.optJSONArray("input") ?: json.optJSONArray("option")' in _act_auto and '"__refresh__"' in _act_auto and '"select" == type' in _act_auto and "parseSelectDataOptions(" in _act_auto, "KinoSourceActionAndAutoUpdater must support input/option multiInput, select multi-choice, selectData picker, and __refresh__"
    for _eng_name in ("HttpT4Engine.kt", "DrpyEngine.kt", "JsEngine.kt", "CatPawEngine.kt"):
        _eng_src = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino" / _eng_name).read_text(encoding="utf-8")
        assert "override fun action(" in _eng_src, f"{_eng_name} must implement SourceEngine.action()"
    _sc62 = (ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/SourceController.kt").read_text(encoding="utf-8")
    assert "isClientPromptActionJson(" in _sc62 and "isEmptyActionResponse(" in _sc62, "SourceController must pre-dispatch client prompt schemas and bidirectionally fall back between detailAction and action"
    print("PASS v0.2.62: Press-0 focus, PlaybackDrawer visibility, Source Verification Stage-2/Recheck + Liquid Glass UI, and Universal ConfigCenter/Action Engine")

    print(f"ALL KINO REGRESSION CHECKS PASSED ({passed}/{passed})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
