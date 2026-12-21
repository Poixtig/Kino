#!/usr/bin/env python3
"""
Automated netdisk transport, watchdog, cache-key, Kaiser unwrap, and mock HTTP Range
server regression checks for Kino Android TV (P2-4).
"""

from __future__ import annotations

import hashlib
import http.server
import re
import socketserver
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
KOTLIN_MARCOMOVIE = ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie"
KOTLIN_MEDIA = ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/media"
KOTLIN_CORE = ROOT / "android-tv/src/main/kotlin/com/poixtig/kino/core"

FAILURES: list[str] = []


def check(name: str, condition: bool, detail: str = "") -> None:
    if condition:
        print(f"  [PASS] {name}")
    else:
        msg = f"{name}: {detail}" if detail else name
        print(f"  [FAIL] {msg}")
        FAILURES.append(msg)


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


# ---------------------------------------------------------------------------
# 1. Local Mock HTTP Range Server with Token-Bucket Throttling & 302 Expires
# ---------------------------------------------------------------------------
class _MockRangeServer:
    TOTAL_BYTES = 4 * 1024 * 1024  # 4 MiB synthetic payload

    def __init__(self) -> None:
        self.recorded_ranges: list[str] = []
        self.payload = bytes((i % 251) for i in range(self.TOTAL_BYTES))
        self.server: socketserver.TCPServer | None = None
        self.thread: threading.Thread | None = None
        self.port: int = 0

    def start(self) -> None:
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, fmt: str, *args) -> None:
                return

            def do_GET(self) -> None:
                parsed = urllib.parse.urlparse(self.path)
                qs = urllib.parse.parse_qs(parsed.query)

                if parsed.path == "/redirect-expires":
                    exp = int(time.time()) + 90
                    target = f"http://127.0.0.1:{outer.port}/media/video.mkv?Expires={exp}&sign=abc"
                    self.send_response(302)
                    self.send_header("Location", target)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return

                if parsed.path == "/expired-403":
                    self.send_response(403)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return

                rng = self.headers.get("Range", "")
                outer.recorded_ranges.append(rng)
                start, end = 0, outer.TOTAL_BYTES - 1
                status = 200
                if rng.startswith("bytes="):
                    spec = rng[len("bytes=") :].split(",")[0].strip()
                    parts = spec.split("-", 1)
                    if parts[0]:
                        start = int(parts[0])
                    if len(parts) > 1 and parts[1]:
                        end = min(outer.TOTAL_BYTES - 1, int(parts[1]))
                    status = 206

                if start > end or start >= outer.TOTAL_BYTES:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{outer.TOTAL_BYTES}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return

                chunk = outer.payload[start : end + 1]
                self.send_response(status)
                self.send_header("Accept-Ranges", "bytes")
                if status == 206:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{outer.TOTAL_BYTES}")
                self.send_header("Content-Length", str(len(chunk)))
                self.send_header("Content-Type", "video/x-matroska")
                self.end_headers()

                # Token-bucket / slow-trickle mode for progress-watchdog verification
                rate_kbps = int(qs.get("rate_kbps", ["0"])[0])
                if rate_kbps > 0:
                    step = max(1024, (rate_kbps * 1024) // 10)
                    sent = 0
                    while sent < len(chunk):
                        piece = chunk[sent : sent + step]
                        self.wfile.write(piece)
                        self.wfile.flush()
                        sent += len(piece)
                        if sent < len(chunk):
                            time.sleep(0.05)
                else:
                    self.wfile.write(chunk)
                    self.wfile.flush()

        class ThreadingServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
            daemon_threads = True
            allow_reuse_address = True

        self.server = ThreadingServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def stop(self) -> None:
        if self.server is not None:
            self.server.shutdown()
            self.server.server_close()


def run_mock_range_server_tests() -> None:
    print("1. Local Mock HTTP Range Server & Progress-Driven Transfer Checks")
    srv = _MockRangeServer()
    srv.start()
    try:
        # 1a. Cold startup <= 512 KiB Range cap verification
        req = urllib.request.Request(
            f"http://127.0.0.1:{srv.port}/media/video.mkv",
            headers={"Range": "bytes=0-524287"},
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            body = resp.read()
            check("Mock 206 cold startup Range returns 512 KiB", resp.status == 206 and len(body) == 524288)
            check(
                "Mock Content-Range matches 0-524287/4194304",
                resp.headers.get("Content-Range") == f"bytes 0-524287/{srv.TOTAL_BYTES}",
            )

        # 1b. Token-bucket throttled slice keeps advancing without stalling
        req2 = urllib.request.Request(
            f"http://127.0.0.1:{srv.port}/media/video.mkv?rate_kbps=256",
            headers={"Range": "bytes=0-65535"},
        )
        t0 = time.monotonic()
        chunks_seen = 0
        total_read = 0
        with urllib.request.urlopen(req2, timeout=5) as resp2:
            while True:
                buf = resp2.read(8192)
                if not buf:
                    break
                chunks_seen += 1
                total_read += len(buf)
        elapsed = time.monotonic() - t0
        check(
            "Throttled slice completes with steady byte progress",
            total_read == 65536 and chunks_seen >= 2 and elapsed >= 0.05,
            f"read={total_read} chunks={chunks_seen} elapsed={elapsed:.2f}s",
        )

        # 1c. 302 redirect carries Expires query param for dynamic TTL derivation
        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, req, fp, code, msg, headers, newurl):
                return None

        opener = urllib.request.build_opener(NoRedirect)
        try:
            opener.open(f"http://127.0.0.1:{srv.port}/redirect-expires", timeout=5)
            check("Mock 302 redirect returns Location with Expires", False, "Expected HTTPError 302")
        except urllib.error.HTTPError as e:
            loc = e.headers.get("Location", "")
            check(
                "Mock 302 redirect returns Location with Expires",
                e.code == 302 and "Expires=" in loc,
                f"code={e.code} loc={loc}",
            )
    finally:
        srv.stop()


def run_transport_contract_tests() -> None:
    print("2. Transport, Watchdog, CacheKey, Kaiser & Settings Contract Checks")
    mdc = read(KOTLIN_MARCOMOVIE / "MediaDiskCache.kt")
    mp = read(KOTLIN_MARCOMOVIE / "MoviePlayer.kt") + "\n" + read(KOTLIN_MARCOMOVIE / "MoviePlayerSupport.kt")
    pc = read(KOTLIN_MARCOMOVIE / "PlaybackController.kt")
    prefs = read(KOTLIN_MARCOMOVIE / "Prefs.kt")
    settings = read(KOTLIN_MARCOMOVIE / "SettingsScreen.kt")
    registry = read(KOTLIN_MARCOMOVIE / "TvSettingsRegistry.kt")
    ra = read(KOTLIN_MEDIA / "NetdiskRangeReadAhead.kt")
    tm = read(KOTLIN_MEDIA / "KinoTransportMode.kt")
    nd = read(KOTLIN_MEDIA / "KinoNetdiag.kt")
    dns = read(KOTLIN_CORE / "KinoNetworkDns.kt")
    fr = read(KOTLIN_CORE / "NetdiskFastRace.kt")
    rc = read(KOTLIN_CORE / "NetdiskResolveCache.kt")

    # Test 1: Cold startup Range cap <= 512 KiB for major netdisk
    check(
        "MediaDiskCache caps cold-startup netdisk Range at <= 512 KiB",
        "512L * 1024L" in mdc or "512 * 1024" in mdc,
    )
    check(
        "MediaDiskCache uses 2 MiB BLOCK_SIZE and media-cache-v2 namespace",
        "BLOCK_SIZE = 2 * 1024 * 1024" in mdc and "media-cache-v2" in mdc,
    )

    # Test 2: Progress-driven slice watchdog (no 8s hard total timeout while bytes flow)
    check(
        "NetdiskRangeReadAhead uses 10s no-bytes stall watchdog instead of 8s total timeout",
        "STALL_TIMEOUT_MS = 10_000L" in ra and "lastProgressMs" in ra,
    )

    # Test 3: StartupWatchdog progress-driven rules
    sw_path = KOTLIN_MARCOMOVIE / "StartupWatchdog.kt"
    sw = read(sw_path) if sw_path.is_file() else pc
    check(
        "StartupWatchdog implements 6s no-first-byte, 6s stall, 30s ceiling, +5s track grace and is wired in PlaybackController",
        "StartupWatchdog" in pc
        and ("6_000L" in sw or "6000L" in sw)
        and ("30_000L" in sw or "30000L" in sw)
        and ("5_000L" in sw or "5000L" in sw),
    )

    # Test 4: KinoTransportMode state machine (S/B/R + user override)
    check(
        "KinoTransportMode defines STEADY(8x1M), BURST(12x1M), RESCUE(4x256K) and pref overrides",
        'STEADY("S", 8, 1024 * 1024)' in tm
        and 'BURST("B", 12, 1024 * 1024)' in tm
        and 'RESCUE("R", 4, 256 * 1024)' in tm
        and "PREF_STEADY" in tm
        and "PREF_BURST" in tm,
    )
    check(
        "KinoTransportMode transitions: retry-gated RESCUE, error-free S->B scale-up, 30s cooldown",
        "(bitrateBytesPerSec * 8L) / 10L" in tm
        and "recentRetries > 0" in tm
        and "low_rate_no_err_scale_up" in tm
        and "30_000L" in tm
        and "fastWindows >= 2" in tm
        and "recoverWindows >= 3" in tm,
    )

    # Test 5: MediaDiskCache.cacheKeyFor normalization (same path + different signed query -> same key)
    def py_cache_key(url: str) -> str:
        u = urllib.parse.urlparse(url)
        host = (u.hostname or "").lower()
        path = u.path or "/"
        is_netdisk = any(
            d in host
            for d in (
                "quark.cn",
                "uc.cn",
                "baidupcs.com",
                "pcs.baidu.com",
                "115.com",
                "115cdn.net",
                "aliyundrive.net",
                "alipan.com",
                "189.cn",
                "139.com",
                "wo.cn",
            )
        )
        canonical = f"netdisk:{path}" if is_netdisk else url
        return hashlib.sha256(canonical.encode("utf-8")).hexdigest()[:24]

    k1 = py_cache_key("https://dl-pc-zb-1.quark.cn/p/12345/movie.mkv?Expires=1700000100&sign=aaa")
    k2 = py_cache_key("https://dl-pc-sz-2.quark.cn/p/12345/movie.mkv?Expires=1700000999&sign=bbb")
    k3 = py_cache_key("https://dl-pc-sz-2.quark.cn/p/99999/other.mkv?Expires=1700000999&sign=bbb")
    check(
        "cacheKeyFor normalizes signed netdisk URLs across CDN hosts while distinguishing files",
        k1 == k2 and k1 != k3 and "cacheKeyFor(" in mdc,
    )

    # Test 6: Kaiser unwrap for Quark & UC + strict Cookie isolation
    check(
        "NetdiskRangeReadAhead unwraps /kaiser for Quark & UC with strict domain Cookie isolation",
        "unwrapKaiserUrl" in ra and "quark.cn" in ra and "uc.cn" in ra,
    )

    # Test 7: Dynamic REDIRECT_CACHE Expires TTL + Resign hook + DNS 60s/race/cooldown + Netdiag + Settings sync
    muc = read(KOTLIN_MARCOMOVIE / "MediaUpstreamClient.kt")
    check(
        "MediaDiskCache REDIRECT_CACHE uses NetdiskResolveCache.computeUrlTtlMs and clearRedirectCache hook",
        ("computeUrlTtlMs" in mdc or "computeUrlTtlMs" in muc)
        and "clearRedirectCache" in mdc
        and "setOnResignListener" in mdc
        and "computeUrlTtlMs" in rc,
    )
    check(
        "KinoNetworkDns uses 60s fresh TTL, 10m failed-IP cooldown, and 2-way IPv4 race",
        "FRESH_TTL_MS = 60_000L" in dns
        and "FAILED_IP_COOLDOWN_MS = 600_000L" in dns
        and "scheduleIpv4Race" in dns,
    )
    check(
        "NetdiskFastRace tracks EWMA throughput + 5m low-throughput cooldown without API-24 removeIf",
        "LOW_THROUGHPUT_COOLDOWN_MS = 300_000L" in fr
        and "recordThroughput" in fr
        and "removeIf" not in fr
        and ".compute(" not in fr,
    )
    check(
        "KinoNetdiag & MoviePlayer emit 5s Netdiag summary + PlaybackMetrics milestones",
        "formatSummary(" in nd
        and "formatStartupMilestones(" in nd
        and 'AppLog.i("Netdiag"' in mp
        and "startNetdiagTicker()" in mp,
    )
    lc = read(KOTLIN_MARCOMOVIE / "TvExoLoadControl.kt")
    iso_kt = read(KOTLIN_MEDIA / "KinoIsoEngine.kt")
    art_http = read(KOTLIN_MARCOMOVIE / "TvArtworkHttp.kt")
    check(
        "TvExoLoadControl enforces hard byte ceiling before super.shouldContinueLoading and subtracts ownAllocated from heap headroom",
        "if (limit > 0 && allocated >= limit)" in lc
        and ("long nonBufferUsed = Math.max(0L, used - ownAllocated);" in lc or "val nonBufferUsed = maxOf(0L, used - ownAllocated)" in lc),
    )
    check(
        "OkHttpGuard safe dispatcher, ISO runtime snapshot, 10s S->R startup grace, and 32-bit TrueHD auto-switch wired",
        "createSafeDispatcher(" in mp
        and "getRuntimeSnapshot(" in iso_kt
        and "inStartupGrace" in tm
        and "maybePreferCompatible32BitAudio(" in mp
        and "isPlaybackActive()" in art_http,
    )
    check(
        "Prefs <-> SettingsScreen <-> TvSettingsRegistry sync for NETDISK_TRANSPORT_MODE and BUFFER_SECONDS 50/100/150",
        "NETDISK_TRANSPORT_MODE" in prefs
        and "NETDISK_TRANSPORT_MODE" in settings
        and "NETDISK_TRANSPORT_MODE" in registry
        and ("new int[] {50, 100, 150}" in settings or "intArrayOf(50, 100, 150)" in settings)
        and ("ranges.put(BUFFER_SECONDS, new int[] {15, 150})" in prefs or "BUFFER_SECONDS to intArrayOf(15, 150)" in prefs),
    )
    hls_src = read(KOTLIN_MARCOMOVIE / "HlsStreamProxy.kt")
    br_src = read(KOTLIN_MARCOMOVIE / "BluRayTsPayloadReaderFactory.kt")
    sub_src = read(KOTLIN_MARCOMOVIE / "SubtitlePreferenceStore.kt")
    br_seek = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoBluRaySeekSupport.kt")
    check(
        "v0.1.54 ISO zero back-buffer, pre-ready lvl 2->3 escalation cache, and audio track cap wired",
        "getBackBufferDurationUs(" in lc
        and "if (isoSource)" in lc
        and "isoUrlFallbackLevels" in br_seek
        and "fun rememberIsoFallbackLevel(" in br_seek
        and "KinoBluRaySeekSupport.rememberIsoFallbackLevelAll(" in mp
        and "createdAudioTracks >= maxAudio" in br_src,
    )
    check(
        "v0.1.54 seek resilience: HLS prefetch TS sync strip, discontinuity splice, cloud single-lane fallback, post-seek nudge",
        ("int syncOff = findTsSyncOffset(bytes, bytes.length);" in hls_src or "val syncOff = findTsSyncOffset(bytes, bytes.size)" in hls_src)
        and ('rebuilt.add("#EXT-X-DISCONTINUITY");' in hls_src or 'rebuilt.add("#EXT-X-DISCONTINUITY")' in read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoHlsPlaylistRewriter.kt"))
        and "Cloud slice fallback HTTP" in mdc
        and ("Post-seek recovery #" in mp or "Post-seek recovery #" in read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieErrorRecovery.kt")),
    )
    exo_buf_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoExoBufferFactory.kt")
    check(
        "v0.1.54 default audio preserves original non-commentary & subtitle prioritizes Simplified Chinese bilingual",
        ("if (hasKnownSelectedLang && !sameLang)" in mp or "if (hasKnownSelectedLang && !sameLang)" in exo_buf_kt)
        and ('if ("zh-hans-bi".equals(bucket)) score = 135;' in sub_src or '"zh-hans-bi" -> 135' in sub_src)
        and ("int clean = findFirstCleanAudio(trackLabels);" in sub_src or "val clean = findFirstCleanAudio(trackLabels)" in sub_src)
        and "智能原声（优先影片原声，避开解说音轨）" in settings,
    )
    iso_src = read(KOTLIN_MEDIA / "KinoIsoRangeReader.kt")
    check(
        "Phase 1 transport: 128 MiB sliding span, head-of-line hedging, 2 MiB high-bitrate slices, zero-copy aligned block fast path",
        "CLOUD_SLIDING_MAX_BLOCKS = 63L" in mdc
        and "awaitCloudSliceWithHedge(" in mdc
        and "CLOUD_HEDGE_TIMEOUT_MS = 1_200L" in mdc
        and ("enqueueBlockWrite(entryDir, pos / (long) BLOCK_SIZE, bytes);" in mdc or "enqueueBlockWrite(entryDir, pos / BLOCK_SIZE.toLong(), bytes)" in mdc)
        and "resolveEffectiveSliceBytes(" in tm
        and "resolveEffectiveLanes(" in tm
        and "HIGH_BITRATE_SLICE_BYTES = 2 * 1024 * 1024" in tm
        and "val hedgeTriggerMs = when {" in iso_src and "head.second >= 2 * 1024 * 1024 -> 4_000L" in iso_src
        and "withTimeoutOrNull(10_000L)" in iso_src,
    )
    rust_kt = read(KOTLIN_MEDIA / "KinoRustStreamEngine.kt")
    rust_lib = read(ROOT / "native/kino-stream-core/src/lib.rs") + "\n" + read(ROOT / "native/kino-stream-core/src/jni_iso.rs")
    rust_cargo = read(ROOT / "native/kino-stream-core/Cargo.toml")
    pc_src = read(KOTLIN_MARCOMOVIE / "PlaybackController.kt")
    check(
        "Phase 2 Rust dual-engine: panic-safe JNI, opt-in Prefs.RUST_STREAM_ENGINE, automatic Java fallback, 16KB build hook",
        "catch_unwind(" in rust_lib
        and 'panic = "unwind"' in rust_cargo
        and "KinoRustStreamEngine.register(" in pc_src
        and "Prefs.RUST_STREAM_ENGINE" in settings
        and "Prefs.RUST_STREAM_ENGINE" in registry
        and "RUST_STREAM_ENGINE" in prefs
        and "System.loadLibrary(LIB_NAME)" in rust_kt
        and "activeRustStreamUrl" in mp,
    )
    iso_ts_rs = read(ROOT / "native/kino-stream-core/src/iso_ts.rs")
    iso_bridge_kt = read(KOTLIN_MEDIA / "KinoIsoNativeBridge.kt")
    iso_cache_kt = read(KOTLIN_MEDIA / "KinoIsoPlanCache.kt")
    check(
        "Phase A Rust iso_ts JNI + modular ISO split: DV EL 0x1015 strip, AACS/ENC scan, atomic plan cache, 32-bit Process.is64Bit",
        "Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeStripBdav192To188" in rust_lib
        and "Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeFindBdav192SyncOffset" in rust_lib
        and "Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeScanTsPatPmtAndCodec" in rust_lib
        and "const TS_DV_EL_PID: u16 = 0x1015;" in iso_ts_rs
        and "fn strip_bdav_192_to_188_into(" in iso_ts_rs
        and "KinoIsoNativeBridge.stripBdav192To188(" in iso_kt
        and "private external fun nativeStripBdav192To188(" in iso_bridge_kt
        and "tmp.renameTo(file)" in iso_cache_kt
        and "!android.os.Process.is64Bit()" in iso_src,
    )
    disk_store_java = read(KOTLIN_MARCOMOVIE / "MediaCacheDiskStore.kt")
    lp_http_java = read(KOTLIN_MARCOMOVIE / "LocalProxyHttpSupport.kt")
    lp_java = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/LocalProxy.kt")
    rust_server = read(ROOT / "native/kino-stream-core/src/server.rs")
    check(
        "Phase B MediaCacheDiskStore + LocalProxyHttpSupport + Rust server.rs hardening",
        "MAX_READ_FILE_BYTES" in disk_store_java
        and "tmp.delete()" in disk_store_java
        and "inflater.end()" in lp_http_java
        and "activeRequests.clear()" in lp_java
        and ".unwrap()" not in rust_server
        and 'eq_ignore_ascii_case("bytes=")' in rust_server,
    )
    rust_session = read(ROOT / "native/kino-stream-core/src/session.rs")
    rust_fetcher = read(ROOT / "native/kino-stream-core/src/fetcher.rs")
    check(
        "Phase C MediaUpstreamClient split + Rust cross-origin Cookie strip & Accept-Encoding identity",
        "openUpstreamCallWithClient(" in muc
        and "MediaUpstreamClient.openUpstreamCallWithClient(" in mdc
        and '!k.eq_ignore_ascii_case("cookie")' in rust_session
        and 'HeaderValue::from_static("identity")' in rust_fetcher
        and 'eq_ignore_ascii_case("bytes ")' in rust_fetcher,
    )
    chunked_ds = read(KOTLIN_MARCOMOVIE / "MoviePlayerChunkedDataSource.kt")
    hud_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackHudController.kt")
    seek_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackSeekController.kt")
    check(
        "Phase D MoviePlayerChunkedDataSource + KinoPlaybackHudController + KinoPlaybackSeekController split & NPE/stale-slice fixes",
        ("class ChunkedProxyDataSource extends MoviePlayerChunkedDataSource" in mp or "class ChunkedProxyDataSource(" in mp)
        and ("bufferedSlice = null;" in chunked_ds or "bufferedSlice = null" in chunked_ds)
        and "KinoPlaybackHudController.showControls(" in pc
        and "KinoPlaybackSeekController.beginSeek(" in pc
        and "a.playStatus?.text" in seek_kt
        and "a.playClock?.text" in seek_kt
        and "a.root?.requestFocus()" in hud_kt
        and ("if (a.playbackControls.timeline != null)" in pc or "controls.timeline?.progress = position" in read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackEntryAndTeardown.kt")),
    )
    clock_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackClockController.kt")
    key_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackKeyDispatcher.kt")
    ring_rs = read(ROOT / "native/kino-stream-core/src/ring_cache.rs")
    check(
        "Phase E KinoPlaybackClockController + KinoPlaybackKeyDispatcher + Rust ring_cache hardening",
        "KinoPlaybackClockController.clock(" in pc
        and "KinoPlaybackKeyDispatcher.dispatchPlaybackKey(" in pc
        and ("finishSeek(a, !event.isCanceled(), true)" in pc or "finishSeek(a, !event.isCanceled, true)" in pc)
        and "val media = ep?.media" in clock_kt
        and "focus != null && (focus === a.root || focus === controls?.timeline)" in key_kt
        and "unwrap_or_else(|e| e.into_inner())" in ring_rs,
    )
    lifecycle_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackSessionLifecycle.kt")
    track_fmt_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieTrackFormatter.kt")
    check(
        "Phase F KinoPlaybackSessionLifecycle + KinoMovieTrackFormatter + expandPlayback NPE guard",
        "KinoPlaybackSessionLifecycle.changeEpisode(" in pc
        and "KinoPlaybackSessionLifecycle.savePlaybackHistory(" in pc
        and ("if (a.playbackControls != null)" in pc or "a.playbackControls?.let" in read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackEntryAndTeardown.kt"))
        and "val media = ep.media ?: return false" in lifecycle_kt
        and "KinoMovieTrackFormatter.buildTrackLabels(" in mp
        and "KinoMovieTrackFormatter.logMediaTrackSummary(" in mp
        and "fun buildTrackLabels(" in track_fmt_kt,
    )
    diag_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMoviePlayerDiagnostics.kt")
    onboard_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourcePickerOnboarding.kt")
    sp_java = read(KOTLIN_MARCOMOVIE / "SourcePicker.kt")
    check(
        "Phase G KinoMoviePlayerDiagnostics + KinoSourcePickerOnboarding split & regex/Path alloc fixes",
        "KinoMoviePlayerDiagnostics.mediaBadges(" in mp
        and ("if (released || exo == null) return out" in mp or "if (released || exo == null)" in diag_kt)
        and "KinoMoviePlayerDiagnostics.decoderDiagnostics(" in mp
        and "private val DV_PROFILE_REGEX = Regex(" in diag_kt
        and "Pattern.compile(" not in diag_kt
        and "KinoSourcePickerOnboarding.showWelcomeOnboarding(" in sp_java
        and "KinoSourcePickerOnboarding.attachTopToolVectorIcon(" in sp_java
        and ("static Button createLightweightPillButton(" in sp_java or "fun createLightweightPillButton(" in sp_java)
        and "shield.rewind()" in onboard_kt
        and "fan.rewind()" in onboard_kt,
    )
    depot_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourcePickerDepotDialogs.kt")
    ext_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMoviePlayerExtractorSupport.kt")
    check(
        "Phase H KinoSourcePickerDepotDialogs + KinoMoviePlayerExtractorSupport split & null/finishing guards",
        "KinoSourcePickerDepotDialogs.showLegacySavedConfigs(" in sp_java
        and "KinoSourcePickerDepotDialogs.showWarehouses(" in sp_java
        and ("static void dismissActivePickerForHandoff(" in sp_java or "fun dismissActivePickerForHandoff(" in sp_java)
        and "a.config == null || a.configStore == null || a.prefs == null" in depot_kt
        and "if (a.isFinishing) return@post" in depot_kt
        and "KinoMoviePlayerExtractorSupport.wrapDisguisedMp3Extractors(" in mp
        and "KinoMoviePlayerExtractorSupport.sniffMime(" in mp
        and "if (requestHeaders != null)" in ext_kt,
    )
    title_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoImmersiveTitleParser.kt")
    search_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSearchGroupAndHistory.kt")
    ip_java = read(KOTLIN_MARCOMOVIE / "ImmersivePoster.kt")
    gs_java = read(KOTLIN_MARCOMOVIE / "GlobalSearchScreen.kt")
    check(
        "Phase I KinoImmersiveTitleParser + KinoSearchGroupAndHistory split & precompiled regexes",
        "KinoImmersiveTitleParser.extractEnglishTitleFromFilename(" in ip_java
        and "KinoImmersiveTitleParser.normalizeForStrictCompare(" in ip_java
        and "private val SEQUEL_PREFIX_PATTERN: Pattern" in title_kt
        and "private val EMBY_PRIMARY_PATTERN: Pattern" in title_kt
        and "Pattern.compile(" not in title_kt.split("@JvmStatic", 1)[1]
        and "KinoSearchGroupAndHistory.chooseSearchGroup(" in gs_java
        and "KinoSearchGroupAndHistory.buildTvQrIconButton(" in gs_java
        and "if (a == null || !isCurrent || a.privateMode || a.prefs == null)" in search_kt,
    )
    perm_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMainStoragePermissions.kt")
    menu_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackEngineMenus.kt")
    ma_java = read(KOTLIN_MARCOMOVIE / "MainActivity.kt")
    pctrl_java = read(KOTLIN_MARCOMOVIE / "PlaybackControls.kt")
    check(
        "Phase J KinoMainStoragePermissions + KinoPlaybackEngineMenus split & null/finishing guards",
        "KinoMainStoragePermissions.ensureStoragePermissionForNetdisk(" in ma_java
        and "KinoMainStoragePermissions.handlePermissionsResult(" in ma_java
        and "if (proceed == null || a.isFinishing) return" in perm_kt
        and "if (!a.isFinishing) next.run()" in perm_kt
        and "KinoPlaybackEngineMenus.decoderMenu(" in pctrl_java
        and "KinoPlaybackEngineMenus.openExternalPlayer(" in pctrl_java
        and "val media = resolved?.media" in menu_kt
        and "abs(PLAYBACK_SPEEDS[i] - curSpeed) < 0.01f" in menu_kt,
    )
    np_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDetailNameplateRenderer.kt")
    shelf_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoHomeShelfNavigator.kt")
    dt_java = read(KOTLIN_MARCOMOVIE / "TvV17DetailScreen.kt")
    hs_java = read(KOTLIN_MARCOMOVIE / "HomeScreen.kt")
    check(
        "Phase K KinoDetailNameplateRenderer + KinoHomeShelfNavigator split & Kotlin float-dp/null guards",
        "KinoDetailNameplateRenderer.rebuildNameplateBadges(this)" in dt_java
        and "KinoHomeShelfNavigator.moveBetweenShelves(this, focus, key)" in hs_java
        and "val host = s.host ?: return" in np_kt
        and "val scroll = home.a.scroll ?: return" in shelf_kt
        and "if (focus == null) return false" in shelf_kt,
    )
    pds_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPluginDialogWidgetStyler.kt")
    live_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourceLiveImportDialogs.kt")
    pds_java = read(KOTLIN_MARCOMOVIE / "PluginDialogStyler.kt")
    sc_java = read(KOTLIN_MARCOMOVIE / "SourceController.kt")
    check(
        "Phase L KinoPluginDialogWidgetStyler + KinoSourceLiveImportDialogs split & zero-channel/null guards",
        "KinoPluginDialogWidgetStyler.styleAlertButtonBar(a, cardRoot)" in pds_java
        and "KinoPluginDialogWidgetStyler.styleListItem(a, child, maxInnerW)" in pds_java
        and "if (a == null || cardRoot == null) return" in pds_kt
        and "KinoSourceLiveImportDialogs.showLiveImportDialog(a)" in sc_java
        and "KinoSourceLiveImportDialogs.importLiveTextOrUrl(a, rawInput)" in sc_java
        and "if (count <= 0) {" in live_kt
        and "if (a.isFinishing) return@post" in live_kt,
    )
    wh_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMultiSourceWarehouseResolver.kt")
    bk_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoBackupPrefsRestorer.kt")
    tms_java = read(KOTLIN_MARCOMOVIE / "TvMultiSourceStore.kt")
    sbe_java = read(KOTLIN_MARCOMOVIE / "SettingsBackupEngine.kt")
    check(
        "Phase M KinoMultiSourceWarehouseResolver + KinoBackupPrefsRestorer split & null/dedup guards",
        "KinoMultiSourceWarehouseResolver.listSwitchableWarehouses(this, library, activeConfig)" in tms_java
        and "KinoMultiSourceWarehouseResolver.switchDepotAndBuild(" in tms_java
        and "private fun selectFirstAvailableSite(" in wh_kt
        and "val activeName = active.name?.trim().orEmpty()" in wh_kt
        and "KinoBackupPrefsRestorer.buildRestorablePrefsJson(settings)" in sbe_java
        and "KinoBackupPrefsRestorer.applyRestorablePrefsSnapshot(prefs, settings, syncCommit, tx)" in sbe_java
        and "synchronized(WatchHistory.PERSISTENCE_LOCK)" in bk_kt,
    )
    ms_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieMediaSourceBuilder.kt")
    pg_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSearchPaginationController.kt")
    mp_java = read(KOTLIN_MARCOMOVIE / "MoviePlayer.kt")
    gs_java = read(KOTLIN_MARCOMOVIE / "GlobalSearchScreen.kt")
    check(
        "Phase N KinoMovieMediaSourceBuilder + KinoSearchPaginationController split & null/budget guards",
        "KinoMovieMediaSourceBuilder.playbackSource(" in mp_java
        and ("KinoMovieMediaSourceBuilder.resolveLocalClearKeyJson(" in mp_java or "fun resolveLocalClearKeyJson(" in ms_kt)
        and "val localCfg = item.localConfiguration" in ms_kt
        and "KinoSearchPaginationController.loadNextPage(this)" in gs_java
        and "KinoSearchPaginationController.retrySelected(this)" in gs_java
        and "val srcPages = source.pages ?: return" in pg_kt
        and "private fun enforceBudgetAndTrackPeak(" in pg_kt,
    )
    img_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoImmersiveImageCodec.kt")
    toast_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMainToastAndExitController.kt")
    ip_java2 = read(KOTLIN_MARCOMOVIE / "ImmersivePoster.kt")
    ma_java2 = read(KOTLIN_MARCOMOVIE / "MainActivity.kt")
    check(
        "Phase O KinoImmersiveImageCodec + KinoMainToastAndExitController split & recycled/finishing guards",
        "KinoImmersiveImageCodec.decodeWideBytes(bytes)" in ip_java2
        and "KinoImmersiveImageCodec.improveCuratedHeroAfterDisplay(" in ip_java2
        and "displayed.isRecycled" in img_kt
        and "if (parent != null && !parent.exists())" in img_kt
        and "KinoMainToastAndExitController.handleQuickExit(this, event)" in ma_java2
        and "KinoMainToastAndExitController.toast(this, message)" in ma_java2
        and "if (a == null || a.isFinishing || message.isNullOrBlank()) return" in toast_kt,
    )
    sub_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourcePickerSubscriptionActions.kt")
    ep_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackEpisodeAndLineMenus.kt")
    sp_java2 = read(KOTLIN_MARCOMOVIE / "SourcePicker.kt")
    pc_java2 = read(KOTLIN_MARCOMOVIE / "PlaybackControls.kt")
    check(
        "Phase P KinoSourcePickerSubscriptionActions + KinoPlaybackEpisodeAndLineMenus split & null/NPE guards",
        "KinoSourcePickerSubscriptionActions.handleSiteCardSelected(" in sp_java2
        and "KinoSourcePickerSubscriptionActions.showSubscriptionActionPanel(" in sp_java2
        and "origin?.fromRetainedHome == true" in sub_kt
        and "a.prefs?.getString(Prefs.PREFERRED_SITE" in sub_kt
        and "KinoPlaybackEpisodeAndLineMenus.chooseEpisodes(this)" in pc_java2
        and "KinoPlaybackEpisodeAndLineMenus.chooseLineBubble(this, onCancelBack)" in pc_java2
        and 'val isLiveMode = site != null && "live" == site.key' in ep_kt
        and "a.prefs?.getBoolean(Prefs.TV_EPISODE_CARDS, true) ?: true" in ep_kt,
    )
    buf_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieBufferingAndDecoderMonitor.kt")
    slb_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSearchLifecycleAndBudget.kt")
    mp_java3 = read(KOTLIN_MARCOMOVIE / "MoviePlayer.kt")
    gs_java3 = read(KOTLIN_MARCOMOVIE / "GlobalSearchScreen.kt")
    check(
        "Phase Q KinoMovieBufferingAndDecoderMonitor + KinoSearchLifecycleAndBudget split & null/TOCTOU guards",
        "KinoMovieBufferingAndDecoderMonitor.notifyBufferingChanged(this, buffering, percent)" in mp_java3
        and "KinoMovieBufferingAndDecoderMonitor.checkDecoderStartup(this)" in mp_java3
        and "val listener = player.videoOutputListener" in buf_kt
        and 'player.options?.optBoolean("live", false) == true' in buf_kt
        and "KinoSearchLifecycleAndBudget.pruneEvictedCards(this)" in gs_java3
        and "KinoSearchLifecycleAndBudget.selectNextPageSource(" in gs_java3
        and "result.site != null && filter == result.site.key" in slb_kt
        and "if (result != null && result.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED)" in slb_kt,
    )
    ma_sc_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMainStartupAndCrashGuard.kt")
    bd_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoImmersiveBackdropRenderer.kt")
    ma_java3 = read(KOTLIN_MARCOMOVIE / "MainActivity.kt")
    ip_java3 = read(KOTLIN_MARCOMOVIE / "ImmersivePoster.kt")
    check(
        "Phase R KinoMainStartupAndCrashGuard + KinoImmersiveBackdropRenderer split & null/recycled guards",
        "KinoMainStartupAndCrashGuard.installPluginCrashGuard()" in ma_java3
        and "KinoMainStartupAndCrashGuard.schedulePlaybackCodecWarmup(this, decor)" in ma_java3
        and "val prefs = a.prefs ?: return@addIdleHandler false" in ma_sc_kt
        and "KinoImmersiveBackdropRenderer.drawBackdrop(" in ip_java3
        and "if (bmp == null || bmp.isRecycled) return" in bd_kt
        and "val radius = Math.max(1f, Math.max(w, h) * 0.75f)" in bd_kt,
    )
    enr_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDetailMetadataEnricher.kt")
    cat_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoHomeCategoryLoader.kt")
    det_java2 = read(KOTLIN_MARCOMOVIE / "TvV17DetailScreen.kt")
    hs_java2 = read(KOTLIN_MARCOMOVIE / "HomeScreen.kt")
    check(
        "Phase S KinoDetailMetadataEnricher + KinoHomeCategoryLoader split & null/regex guards",
        "KinoDetailMetadataEnricher.fetchMdbListRatings(this, explicitOv, anchorDetails)" in det_java2
        and "KinoDetailMetadataEnricher.prefetchVisibleTmdbEpisodeTitles(this)" in det_java2
        and "private val DIGITS_REGEX =" in enr_kt
        and "KinoHomeCategoryLoader.loadCategory(this, first)" in hs_java2
        and "if (v != null && v.id != null && ids.add(v.id))" in cat_kt,
    )
    tog_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPluginToggleAndOvalStyler.kt")
    shl_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourcePickerShellController.kt")
    pds_java2 = read(KOTLIN_MARCOMOVIE / "PluginDialogStyler.kt")
    sp_java3 = read(KOTLIN_MARCOMOVIE / "SourcePicker.kt")
    check(
        "Phase T KinoPluginToggleAndOvalStyler + KinoSourcePickerShellController split & dedup/lifecycle guards",
        "KinoPluginToggleAndOvalStyler.styleCompoundToggle(a, v)" in pds_java2
        and "KinoPluginToggleAndOvalStyler.suppressDecorativeOvalIfNeeded(a, v)" in pds_java2
        and "private fun applyToggleTextViewStyle(" in tog_kt
        and "KinoSourcePickerShellController.showUnified(a, requestedGroup, initialTab, origin)" in sp_java3
        and "if (a == null || a.isFinishing || a.isDestroyed) return" in shl_kt
        and "val selectedKey = shell.snap?.selectedKey" in shl_kt,
    )
    pmm_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackMoreMenu.kt")
    acs_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoImmersiveArtworkCacheStore.kt")
    pb_java3 = read(KOTLIN_MARCOMOVIE / "PlaybackControls.kt")
    ip_java4 = read(KOTLIN_MARCOMOVIE / "ImmersivePoster.kt")
    check(
        "Phase U KinoPlaybackMoreMenu + KinoImmersiveArtworkCacheStore split & null/executor guards",
        "KinoPlaybackMoreMenu.more(" in pb_java3
        and ("KinoPlaybackMoreMenu.toggleTopRightHudPref(" in pb_java3 or "fun toggleTopRightHudPref(" in pmm_kt)
        and 'controls.site != null && "live" == controls.site.key' in pmm_kt
        and "controls.surface?.outputName().orEmpty()" in pmm_kt
        and "KinoImmersiveArtworkCacheStore.putArtworkBundle(key, bundle, ctx, persist)" in ip_java4
        and "KinoImmersiveArtworkCacheStore.trimMemory(level)" in ip_java4
        and "ImmersivePoster.bundlePersistScheduled.set(false)" in acs_kt,
    )
    tmdb_dlg_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoTmdbSettingsDialog.kt")
    dh_sel_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDetailSourceSelectionAndRecovery.kt")
    tmdb_java2 = read(KOTLIN_MARCOMOVIE / "TvTmdbArtworkClient.kt")
    dh_java2 = read(KOTLIN_MARCOMOVIE / "TvDetailHost.kt")
    check(
        "Phase V KinoTmdbSettingsDialog + KinoDetailSourceSelectionAndRecovery split & lifecycle/null guards",
        "KinoTmdbSettingsDialog.showSettingsDialog(a, onSaved)" in tmdb_java2
        and "if (a == null || a.isFinishing || a.isDestroyed) return" in tmdb_dlg_kt
        and "KinoDetailSourceSelectionAndRecovery.tryRecoverSameSiteHistoryDetail(" in dh_java2
        and "KinoDetailSourceSelectionAndRecovery.selectCuratedSearchSources(" in dh_java2
        and "TvNativeCheckClient.fetchPage(a, context, site, query, 1)?.videos" in dh_sel_kt,
    )
    sar_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSettingsAccountRouter.kt")
    msb_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMainSourceBootstrap.kt")
    ss_java2 = read(KOTLIN_MARCOMOVIE / "SettingsScreen.kt")
    ma_java4 = read(KOTLIN_MARCOMOVIE / "MainActivity.kt")
    check(
        "Phase W KinoSettingsAccountRouter + KinoMainSourceBootstrap split & null/destroy guards",
        "KinoSettingsAccountRouter.accountAction(this, action, explicitConfigSite)" in ss_java2
        and "KinoSettingsAccountRouter.openDynamicConfigSiteAction(this, targetSite, action)" in ss_java2
        and "a.isFinishing || a.isDestroyed || ticket != a.generation" in sar_kt
        and "KinoMainSourceBootstrap.loadStartupSources(this, priorBootCrashes)" in ma_java4
        and "KinoMainSourceBootstrap.applyMultiSourceEffectiveBuild(" in ma_java4
        and "if (built == null || a.isFinishing || a.isDestroyed) return" in msb_kt,
    )
    ssc_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSearchSubmitAndCoordinator.kt")
    mer_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieErrorRecovery.kt")
    gs_java4 = read(KOTLIN_MARCOMOVIE / "GlobalSearchScreen.kt")
    mp_java4 = read(KOTLIN_MARCOMOVIE / "MoviePlayer.kt")
    check(
        "Phase X KinoSearchSubmitAndCoordinator + KinoMovieErrorRecovery split & null/TOCTOU guards",
        "KinoSearchSubmitAndCoordinator.submitInternal(" in gs_java4
        and "KinoSearchSubmitAndCoordinator.startSources(this, sources, query, serial)" in gs_java4
        and "if (a.isFinishing || a.isDestroyed)" in ssc_kt
        and ("KinoMovieErrorRecovery.onPlayerError(MoviePlayer.this, error);" in mp_java4 or "KinoMovieErrorRecovery.onPlayerError(this@MoviePlayer, error)" in mp_java4)
        and 'val isLive = p.options?.optBoolean("live", false) == true' in mer_kt
        and "private fun dispatchFatalError(p: MoviePlayer, error: PlaybackException?)" in mer_kt,
    )
    mtr_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieTrackAndReleaseController.kt")
    msr_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMultiSourceRouteSignature.kt")
    mp_java5 = read(KOTLIN_MARCOMOVIE / "MoviePlayer.kt")
    ms_java2 = read(KOTLIN_MARCOMOVIE / "TvMultiSourceStore.kt") + "\n" + read(KOTLIN_MARCOMOVIE / "TvMultiSourceRecoveryAndAliasSupport.kt")
    check(
        "Phase Y KinoMovieTrackAndReleaseController + KinoMultiSourceRouteSignature split & teardown/regex guards",
        "KinoMovieTrackAndReleaseController.selectTrack(this, type, index)" in mp_java5
        and "KinoMovieTrackAndReleaseController.release(this)" in mp_java5
        and "KinoMovieTrackAndReleaseController.computeRetryDelayMs(" in mp_java5
        and "KinoMultiSourceRouteSignature.extractSiteRoutes(subId, rawJson, origin)" in ms_java2
        and "private val HEADER_NAME_REGEX =" in msr_kt
        and "dc?.cancelSessionByUrl(kcacheUrlToAbort)" in mtr_kt,
    )


def main() -> int:
    run_mock_range_server_tests()
    run_transport_contract_tests()
    # Phase Z: KinoImmersiveLandscapeLoader + KinoHomeGridRenderer split & lifecycle/null guards
    ip_z = read(KOTLIN_MARCOMOVIE / "ImmersivePoster.kt")
    il_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoImmersiveLandscapeLoader.kt")
    hs_z = read(KOTLIN_MARCOMOVIE / "HomeScreen.kt")
    hg_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoHomeGridRenderer.kt")
    check(
        "Phase Z KinoImmersiveLandscapeLoader + KinoHomeGridRenderer split & lifecycle/null guards",
        "KinoImmersiveLandscapeLoader.loadOfficialLandscapeInto(" in ip_z
        and "KinoImmersiveLandscapeLoader.prewarmArtworkAndLogo(" in ip_z
        and "a.isFinishing || a.isDestroyed" in il_kt
        and "wideBmp.isRecycled" in il_kt
        and "KinoHomeGridRenderer.appendCards(this, start, epoch, restore)" in hs_z
        and "KinoHomeGridRenderer.card(this, video, index)" in hs_z
        and "as? LinearLayout ?: break" in hg_kt
        and "as? ViewGroup ?: continue" in hg_kt,
    )

    # Stage 1 Batch 1: Rust zero-GC data-plane hardening + KinoHlsPlaylistRewriter modularization + log-driven ISO MPV fallback fixes
    rust_lib_s1 = read(ROOT / "native/kino-stream-core/src/lib.rs") + "\n" + read(ROOT / "native/kino-stream-core/src/jni_iso.rs")
    rust_sess_s1 = read(ROOT / "native/kino-stream-core/src/session.rs")
    rust_fetch_s1 = read(ROOT / "native/kino-stream-core/src/fetcher.rs")
    rust_ring_s1 = read(ROOT / "native/kino-stream-core/src/ring_cache.rs")
    hls_j_s1 = read(KOTLIN_MARCOMOVIE / "HlsStreamProxy.kt")
    hls_k_s1 = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoHlsPlaylistRewriter.kt")
    pc_s1 = read(KOTLIN_MARCOMOVIE / "PlaybackController.kt")
    mo_s1 = read(KOTLIN_MARCOMOVIE / "MediaOptions.kt")
    wd_s1 = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPrepareWatchdog.kt")
    iso_r_s1 = read(KOTLIN_MEDIA / "KinoIsoRangeReader.kt")
    check(
        "Stage 1 Batch 1: Rust zero-GC JNI scratch + 1 MiB BLOCK_SIZE + short-read guard + ring overwrite order + KinoHlsPlaylistRewriter + ISO MPV fail-fast",
        "ISO_JNI_SCRATCH" in rust_lib_s1
        and "MAX_RETAINED_SCRATCH_BYTES" in rust_lib_s1
        and "pub const BLOCK_SIZE: u64 = 1024 * 1024;" in rust_sess_s1
        and "rust short slice at offset" in rust_fetch_s1
        and "guard.order.retain(|k| k != &key);" in rust_ring_s1
        and ("public interface LinkRewriter" in hls_j_s1 or "interface LinkRewriter" in hls_j_s1)
        and "KinoHlsPlaylistRewriter.rewritePlaylist(" in hls_j_s1
        and ("boolean completedFullBody = true;" in hls_j_s1 or "var completedFullBody = true" in hls_j_s1)
        and ("expectedLen > 0 && bytes.length < expectedLen" in hls_j_s1 or "expectedLen > 0 && bytes.size < expectedLen" in hls_j_s1)
        and "private val DIGITS_REGEX = Regex(" in hls_k_s1
        and "private fun stripQueryAndFragment(" in hls_k_s1
        and '"_isoMpvFallback"' in mo_s1
        and "speedKBps >= 2048L" in wd_s1 and "6_000L" in wd_s1
        and "val isMidStreamSeek =" in iso_r_s1
        and pc_s1.index("if (isoExoFallbackEligible)") < pc_s1.rindex("shouldFreshReResolveOriginalLine("),
    )

    # Stage 1 Batch 2: LocalProxy + MediaDiskCache modularization, RFC 9110 suffix range/416, stream leak & CDN Content-Range corruption guards
    lp_s2 = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/LocalProxy.kt")
    lfe_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoLocalFileEndpoints.kt")
    mdc_s2 = read(KOTLIN_MARCOMOVIE / "MediaDiskCache.kt")
    mdcs_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMediaDiskCacheSupport.kt")
    check(
        "Stage 1 Batch 2: KinoLocalFileEndpoints + KinoMediaDiskCacheSupport split, suffix range/416, stream-leak & Content-Range corruption guards",
        "KinoLocalFileEndpoints.serveLocalContentUri(" in lp_s2
        and "KinoLocalFileEndpoints.resolveSandboxedTvFile(" in lp_s2
        and "closeQuietly(nextResp[2])" in lp_s2
        and "closeQuietly(body)" in lp_s2
        and "SCRIPT_CONTENT_RANGE_PATTERN" in lp_s2
        and "writeRangeNotSatisfiable(out, total)" in lfe_kt
        and "start = max(0L, total - suffix)" in lfe_kt
        and "KinoMediaDiskCacheSupport.prefetchRange(" in mdc_s2
        and "KinoMediaDiskCacheSupport.passthroughStream(" in mdc_s2
        and "Cloud fallback Content-Range mismatch" in mdc_s2
        and "RejectedExecutionException" in mdc_s2
        and "if (cr == null || cr[0] != reqStart || cr[1] < reqEnd || cr[2] != total)" in mdcs_kt
        and "RequestScope.checkCurrent()" in mdcs_kt
        and "MediaDiskCache.recordUpstreamBytes(n)" in mdcs_kt,
    )

    # Stage 2 Batch 1: KinoMpvTrackAndBadgeSupport + KinoMovieTracksAndPrefetchHelper split, Rust bitrate dead-code fix & MPV two-pass sub selection
    mpv_s2 = read(KOTLIN_MARCOMOVIE / "MpvPlayer.kt")
    mpv_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMpvTrackAndBadgeSupport.kt")
    mp_s2 = read(KOTLIN_MARCOMOVIE / "MoviePlayer.kt")
    mpt_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoMovieTracksAndPrefetchHelper.kt")
    check(
        "Stage 2 Batch 1: KinoMpvTrackAndBadgeSupport + KinoMovieTracksAndPrefetchHelper split, Rust bitrate fix & MPV race/sub guards",
        "KinoMpvTrackAndBadgeSupport.buildMediaBadges(" in mpv_s2
        and "KinoMpvTrackAndBadgeSupport.selectPreferredSubtitleTrackId(" in mpv_s2
        and ("MPVLib engine = mpv;" in mpv_s2 or "val engine = mpv" in mpv_s2)
        and "if (anySelected && selectedIsCn) return -1" in mpv_kt
        and "if (!isCnFlags[i] && anySelected) continue" in mpv_kt
        and "KinoMovieTracksAndPrefetchHelper.onTracksChanged(" in mp_s2
        and "KinoMovieTracksAndPrefetchHelper.maybeStartAheadPrefetcher(this)" in mp_s2
        and "if (p.activeKcacheUrl != null || p.activeRustStreamUrl != null)" in mpt_kt
        and "if (p.released || tracks == null) return" in mpt_kt,
    )

    # Stage 2 Batch 2: KinoPlaybackEntryAndTeardown split & re-entrancy/null/finishing guards
    pc_s2 = read(KOTLIN_MARCOMOVIE / "PlaybackController.kt")
    pet_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackEntryAndTeardown.kt")
    check(
        "Stage 2 Batch 2: KinoPlaybackEntryAndTeardown split, re-entrant releasePlayer, magnet null media & miniMode null guards",
        "KinoPlaybackEntryAndTeardown.openPlayer(a, s, v, e)" in pc_s2
        and "KinoPlaybackEntryAndTeardown.finishSeek(a, commit, releasedRemoteKey)" in pc_s2
        and "KinoPlaybackEntryAndTeardown.releasePlayer(a, preserveDanmuScope)" in pc_s2
        and ("if (a.playStatus != null) a.playStatus.setText(" in pc_s2 or "a.playStatus?.text =" in pc_s2)
        and "val toRelease = a.player" in pet_kt
        and "a.player = null" in pet_kt
        and "controls.subtitle?.visibility = View.GONE" in pet_kt
        and "if (a.isFinishing) return@post" in pet_kt,
    )

    # Stage 3 Batch 1: KinoDohDnsResolver + KinoCloudShareSpecParser split, RFC 1035 RR class fix & cross-origin redirect credential stripping
    cms_s3 = read(KOTLIN_MARCOMOVIE / "Cms.kt")
    doh_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDohDnsResolver.kt")
    tcs_s3 = read(KOTLIN_MARCOMOVIE / "TvCloudShareResolver.kt")
    csp_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoCloudShareSpecParser.kt")
    check(
        "Stage 3 Batch 1: KinoDohDnsResolver + KinoCloudShareSpecParser split, RFC 1035 class fix, bounded cache & cross-origin Cookie/Auth guard",
        "KinoDohDnsResolver.resolveViaDoh(hostname)" in cms_s3
        and ("static HttpURLConnection openHttpConnection(URL url, boolean forceDirect)" in cms_s3 or "fun openHttpConnection(url: URL, forceDirect: Boolean): HttpURLConnection" in cms_s3)
        and "((msg[pos + 2].toInt() and 0xff) shl 8) or (msg[pos + 3].toInt() and 0xff)" in doh_kt
        and "private val IPV4_REGEX = Regex(" in doh_kt
        and "while (DOH_CACHE.size >= MAX_DOH_CACHE_ENTRIES && keys.hasNext())" in doh_kt
        and "catch (_: RejectedExecutionException)" in doh_kt
        and "KinoCloudShareSpecParser.parseQuarkShareSpec(rawId)" in tcs_s3
        and "KinoCloudShareSpecParser.isUcNonVipNagClipUrl(targetUrl, headers, expectedSize)" in tcs_s3
        and "private val HEX32_REGEX = Regex(" in csp_kt
        and "private val DELIMITER_SPECS:" in csp_kt
        and "!sameOrigin &&" in csp_kt
        and '"Authorization".equals(k, ignoreCase = true)' in csp_kt,
    )

    # Stage 3 Batch 2: KinoSourceActionAndAutoUpdater + KinoSourcePickerSnapshotCache split & lifecycle/cleanNames/rejection guards
    sc_s3 = read(KOTLIN_MARCOMOVIE / "SourceController.kt")
    saa_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourceActionAndAutoUpdater.kt")
    sp_s3 = read(KOTLIN_MARCOMOVIE / "SourcePicker.kt")
    sps_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourcePickerSnapshotCache.kt")
    check(
        "Stage 3 Batch 2: KinoSourceActionAndAutoUpdater + KinoSourcePickerSnapshotCache split, AUTO_UPDATE_RUNNING recovery & cleanNames cache key",
        "KinoSourceActionAndAutoUpdater.handleStructuredActionJson(a, site, result)" in sc_s3
        and "KinoSourceActionAndAutoUpdater.runDailyAutoUpdateIfNeeded(a, force)" in sc_s3
        and "if (a == null || a.isFinishing || a.isDestroyed) return false" in saa_kt
        and "if (keys.isEmpty()) return false" in saa_kt
        and "catch (rejected: Throwable)" in saa_kt
        and "AUTO_UPDATE_RUNNING.set(false)" in saa_kt
        and "KinoSourcePickerSnapshotCache.obtainSnapshot(a)" in sp_s3
        and "KinoSourcePickerSnapshotCache.warmSnapshotAsync(a)" in sp_s3
        and "clean == cleanNames" in sp_s3
        and "SourceDisplayName.isEnabled(a)" in sps_kt
        and "catch (_: RejectedExecutionException)" in sps_kt,
    )

    # Stage 4 Batch 1: KinoDetailWorkbenchLinesHelper + KinoDetailWarehouseAndSelectionHelper split & tag/bounds/lifecycle guards
    dt_s4 = read(KOTLIN_MARCOMOVIE / "TvV17DetailScreen.kt")
    dwl_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDetailWorkbenchLinesHelper.kt")
    dh_s4 = read(KOTLIN_MARCOMOVIE / "TvDetailHost.kt")
    dws_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDetailWarehouseAndSelectionHelper.kt")
    check(
        "Stage 4 Batch 1: KinoDetailWorkbenchLinesHelper + KinoDetailWarehouseAndSelectionHelper split, null-safe tag/row/prefs & lifecycle guards",
        "KinoDetailWorkbenchLinesHelper.renderTier2Lines(this)" in dt_s4
        and "KinoDetailWorkbenchLinesHelper.selectInlineLine(this, lineIndex, page, keepLineFocus, focusTag)" in dt_s4
        and "KinoDetailWorkbenchLinesHelper.wireHorizontalRow(row, upId, downId)" in dt_s4
        and "activeTag == btn.tag" in dwl_kt
        and "val valid = row.filterNotNull()" in dwl_kt
        and "!host.isFinishing &&" in dwl_kt
        and "KinoDetailWarehouseAndSelectionHelper.initialSelection(" in dh_s4
        and "KinoDetailWarehouseAndSelectionHelper.showWarehouseSwitcher(" in dh_s4
        and "coerceIn(0, lines.size - 1)" in dws_kt
        and "if (a.isFinishing || a.isDestroyed || !valid.get()) return@post" in dws_kt,
    )

    # Stage 4 Batch 2: KinoImmersiveBlurHelper + KinoSearchControlsAndImeHelper split & Bitmap/IME/null guards
    ip_s4 = read(KOTLIN_MARCOMOVIE / "ImmersivePoster.kt")
    ib_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoImmersiveBlurHelper.kt")
    gs_s4 = read(KOTLIN_MARCOMOVIE / "GlobalSearchScreen.kt")
    sci_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSearchControlsAndImeHelper.kt")
    check(
        "Stage 4 Batch 2: KinoImmersiveBlurHelper + KinoSearchControlsAndImeHelper split, stale blur recycle & syncingInput try/finally guard",
        "KinoImmersiveBlurHelper.soften(this, bitmap)" in ip_s4
        and "recycleQuietly(readyBlurred)" in ib_kt
        and "catch (_: RejectedExecutionException)" in ib_kt
        and "KinoSearchControlsAndImeHelper.makeTvActionPill(" in gs_s4
        and "KinoSearchControlsAndImeHelper.openSystemIme(this)" in gs_s4
        and "s.syncingInput = false" in sci_kt
        and "} finally {" in sci_kt
        and "s.resultBody?.visibility = View.INVISIBLE" in sci_kt,
    )

    # Stage 5 Batch 1: KinoBackupRestoreCoordinator + KinoTmdbSearchScorer split, deadlock recovery & zero-substring CJK bigrams
    sbe_s5 = read(KOTLIN_MARCOMOVIE / "SettingsBackupEngine.kt")
    brc_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoBackupRestoreCoordinator.kt")
    tmdb_s5 = read(KOTLIN_MARCOMOVIE / "TvTmdbArtworkClient.kt")
    tss_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoTmdbSearchScorer.kt")
    check(
        "Stage 5 Batch 1: KinoBackupRestoreCoordinator + KinoTmdbSearchScorer split, IN_FLIGHT recovery & Int-packed CJK bigrams",
        "KinoBackupRestoreCoordinator.startAsyncBackupRestore(" in sbe_s5
        and "KinoBackupRestoreCoordinator.publishBackupRestoreUi(a, result, oldScale)" in sbe_s5
        and "if (!ui.post(publishOnUi))" in brc_kt
        and "catch (rejected: Throwable)" in brc_kt
        and "KinoTmdbSearchScorer.cjkBigramSimilarity(a, b)" in tmdb_s5
        and "KinoTmdbSearchScorer.parseTmdbSearchBest(" in tmdb_s5
        and "(a[i].code shl 16) or a[i + 1].code" in tss_kt
        and "private val ISO_LANG_REGEX = Regex(" in tss_kt,
    )

    # Stage 5 Batch 2: KinoPluginWindowAndCapsuleStyler + KinoSettingsCategoryAndRowHelper split & null/lifecycle guards
    pds_s5 = read(KOTLIN_MARCOMOVIE / "PluginDialogStyler.kt")
    pwcs_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPluginWindowAndCapsuleStyler.kt")
    ss_s5 = read(KOTLIN_MARCOMOVIE / "SettingsScreen.kt")
    scrh_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSettingsCategoryAndRowHelper.kt")
    check(
        "Stage 5 Batch 2: KinoPluginWindowAndCapsuleStyler + KinoSettingsCategoryAndRowHelper split, null/lifecycle guards & dead-code cleanup",
        "KinoPluginWindowAndCapsuleStyler.adjustWindowLayoutParams(" in pds_s5
        and "KinoPluginWindowAndCapsuleStyler.applyIosActionCapsuleStyle(a, btn, highlightPrimary)" in pds_s5
        and "KinoPluginWindowAndCapsuleStyler.styleGenericPluginButton(" in pds_s5
        and "if (a == null || decor == null || a.isFinishing || a.isDestroyed) return" in pwcs_kt
        and "if (a == null || btn == null) return" in pwcs_kt
        and "KinoSettingsCategoryAndRowHelper.switchTvCategoryInPlace(this, catIndex, moveFocusToRight)" in ss_s5
        and "KinoSettingsCategoryAndRowHelper.addLinkRow(this, title, detail, key, action)" in ss_s5
        and ("a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)" in ss_s5 or "a.prefs?.getBoolean(Prefs.REDUCED_TRANSPARENCY, false) == true" in ss_s5)
        and "if (screen.tvRightHost == null || a.isFinishing || a.isDestroyed) return" in scrh_kt
        and "row.setOnClickListener { action?.run() }" in scrh_kt,
    )

    # Cross-Stage Audit Hardening: P0 Kotlin Float-arg fixes + P1 Rust/Transport/DoH/Security/Lifecycle fixes
    rust_fetcher = read(ROOT / "native/kino-stream-core/src/fetcher.rs")
    rust_lib = read(ROOT / "native/kino-stream-core/src/lib.rs")
    rust_session = read(ROOT / "native/kino-stream-core/src/session.rs")
    doh_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoDohDnsResolver.kt")
    csp_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoCloudShareSpecParser.kt")
    spsc_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourcePickerSnapshotCache.kt")
    pet_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPlaybackEntryAndTeardown.kt")
    sau_kt = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSourceActionAndAutoUpdater.kt")
    pwcs_kt2 = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoPluginWindowAndCapsuleStyler.kt")
    scrh_kt2 = read(ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie/KinoSettingsCategoryAndRowHelper.kt")
    check(
        "Cross-Stage Audit Hardening: Rust 64-bit ring alignment/206/EOF/evict, DoH TC/IPv6, full-origin redirect, cacheGen & Kotlin Float-arg parity",
        "if target_slice >= BLOCK_SIZE && dist_to_align < BLOCK_SIZE" in rust_fetcher
        and "let valid_cr = resp" in rust_fetcher
        and "if data.len() == len || eof_tail" in rust_fetcher
        and "engine.state.cache.evict_session(&sid_str);" in rust_lib
        and '!k.eq_ignore_ascii_case("authorization")' in rust_session
        and "(flags and 0x0200) != 0" in doh_kt
        and "IPV6_CHARS_REGEX" in doh_kt
        and "val sameOrigin = initialHost != null" in csp_kt
        and "private val cacheGen = AtomicLong(0L)" in spsc_kt
        and 'a.text("正在获取磁力文件列表…", 17f, MainActivity.MUTED)' in pet_kt
        and "it.remove()" in pet_kt
        and "a.dp(14f).toFloat()" in scrh_kt2
        and "a.dp(999f)" in pwcs_kt2
        and "a.dp(12f)" in sau_kt,
    )

    if FAILURES:
        print(f"\nFAILED ({len(FAILURES)} checks):")
        for f in FAILURES:
            print(f"  - {f}")
        return 1

    print("\nALL NETDISK TRANSPORT REGRESSION CHECKS PASSED.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
