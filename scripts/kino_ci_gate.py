#!/usr/bin/env python3
"""
Poixtig/Kino Automated CI Quality, Security & UI Consistency Gate.
Runs fast fail-early checks before full Android TV APK compilation.
"""

import glob
import json
import os
import re
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_MAIN = os.path.join(ROOT, "android-tv", "src", "main")

failures = []


def fail(section: str, detail: str) -> None:
    failures.append(f"[{section}] {detail}")


def resolve_source_path(rel: str) -> str:
    return os.path.join(ROOT, rel)


def iter_sources():
    for root in (os.path.join(SRC_MAIN, "kotlin"), os.path.join(ROOT, "shared", "kotlin")):
        if not os.path.isdir(root):
            continue
        for path in sorted(glob.glob(os.path.join(root, "**", "*.kt"), recursive=True)):
            yield path


def check_banned_labels_and_emojis() -> None:
    emoji_re = re.compile(r"[\U0001F300-\U0001FAFF\u2600-\u27BF]")
    allowed_symbols = set("★☆✓✔✕✖▸▾▲▼◀▶•·—…✦✧●○■□◆◇↑↓←→♥♡☰⛶")

    for path in iter_sources():
        rel = os.path.relpath(path, ROOT)
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            for idx, line in enumerate(f, 1):
                stripped = line.strip()
                if stripped.startswith("//") or stripped.startswith("*"):
                    continue
                if "当前源" in line or "当前片源" in line:
                    fail("BANNED_LABEL", f"{rel}:{idx}: {stripped[:100]}")
                bad_emojis = [m for m in emoji_re.findall(line) if m not in allowed_symbols]
                if bad_emojis:
                    fail("PICTORIAL_EMOJI", f"{rel}:{idx}: {bad_emojis} -> {stripped[:100]}")


def check_monochrome_palette() -> None:
    strict_ui_files = [
        "android-tv/src/main/kotlin/com/poixtig/kino/SourcePicker.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/SourceSiteManager.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/TvEpisodeFocusCard.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/TvDetailAllSourceSearchDialog.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/KinoPlaybackToolbarController.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/TvNavCustomizeDialog.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/TvCacheManager.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/CrashReportDialog.kt",
    ]
    hex_re = re.compile(r"0[xX]([0-9a-fA-F]{8})")

    for rel in strict_ui_files:
        full = resolve_source_path(rel)
        if not os.path.exists(full):
            fail("MONOCHROME", f"Missing expected file: {rel}")
            continue
        with open(full, "r", encoding="utf-8", errors="ignore") as f:
            for idx, line in enumerate(f, 1):
                stripped = line.strip()
                if stripped.startswith("//") or stripped.startswith("*"):
                    continue
                for m in hex_re.finditer(line):
                    hx = m.group(1)
                    r, g, b = int(hx[2:4], 16), int(hx[4:6], 16), int(hx[6:8], 16)
                    if max(r, g, b) - min(r, g, b) >= 45:
                        fail("MONOCHROME", f"{rel}:{idx}: saturated color 0x{hx} -> {stripped[:100]}")


def check_api23_and_android14() -> None:
    manifest_path = os.path.join(SRC_MAIN, "AndroidManifest.xml")
    with open(manifest_path, "r", encoding="utf-8") as f:
        manifest = f.read()
    if 'android:allowBackup="false"' not in manifest:
        fail("ANDROID14_MANIFEST", 'AndroidManifest.xml must lock android:allowBackup="false"')

    for path in iter_sources():
        rel = os.path.relpath(path, ROOT)
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            lines = f.readlines()
        for idx, line in enumerate(lines, 1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("*"):
                continue
            if "registerReceiver(" in line:
                ctx = "".join(lines[max(0, idx - 2) : min(len(lines), idx + 3)])
                if "RECEIVER_" not in ctx and "ContextCompat.registerReceiver" not in ctx:
                    fail("ANDROID14_RECEIVER", f"{rel}:{idx}: registerReceiver missing RECEIVER_* flag")
            if "PendingIntent.get" in line:
                ctx = "".join(lines[max(0, idx - 1) : min(len(lines), idx + 3)])
                if "FLAG_IMMUTABLE" not in ctx and "FLAG_MUTABLE" not in ctx:
                    fail("ANDROID14_PENDING_INTENT", f"{rel}:{idx}: PendingIntent missing mutability flag")
            if "ConcurrentHashMap.newKeySet" in line:
                fail("API23_COLLECTION", f"{rel}:{idx}: ConcurrentHashMap.newKeySet() requires API 24+; use Collections.newSetFromMap(ConcurrentHashMap())")


def check_embedded_web_js_and_security() -> None:
    kcs_path = os.path.join(SRC_MAIN, "kotlin/com/poixtig/kino/KinoCompanionServer.kt")
    comp_html_path = os.path.join(SRC_MAIN, "assets/companion.html")
    rcs_path = resolve_source_path("android-tv/src/main/kotlin/com/poixtig/kino/TvRemoteConfigServer.kt")
    rcs_kt_path = os.path.join(SRC_MAIN, "kotlin/com/poixtig/kino/KinoRemoteConfigConsoleHtmlSupport.kt")
    rcd_path = resolve_source_path("android-tv/src/main/kotlin/com/poixtig/kino/TvRemoteConfigDialog.kt")

    kcs = open(kcs_path, "r", encoding="utf-8").read()
    comp_html = open(comp_html_path, "r", encoding="utf-8").read() if os.path.isfile(comp_html_path) else kcs
    rcs = open(rcs_kt_path, "r", encoding="utf-8").read() if os.path.isfile(rcs_kt_path) else open(rcs_path, "r", encoding="utf-8").read()
    rcd = open(rcd_path, "r", encoding="utf-8").read()

    # Security & lifecycle invariants
    required_kcs = [
        ("LAN peer whitelist", "ConfigTransferServer.isAllowedLanPeer(socket.inetAddress)"),
        ("privateMode lock", "private_mode_locked"),
        ("isDestroyed guard", "a.isDestroyed"),
        ("1MB body limit", "1024 * 1024"),
        ("HttpOnly pair cookie", "HttpOnly; SameSite=Strict"),
    ]
    for label, needle in required_kcs:
        if needle not in kcs:
            fail("SECURITY_KCS", f"Missing {label} ({needle}) in KinoCompanionServer.kt")
    if "Access-Control-Allow-Origin: *" in kcs:
        fail("SECURITY_KCS", "Wildcard Access-Control-Allow-Origin: * must not appear in KinoCompanionServer.kt")
    if "let manualAdminOpen=false;" not in comp_html:
        fail("SECURITY_KCS", "Missing manualAdminOpen poll guard (let manualAdminOpen=false;) in assets/companion.html")

    if "a.isFinishing() || a.isDestroyed()" not in rcd and "a.isFinishing || a.isDestroyed" not in rcd:
        fail("LIFECYCLE_RCD", "TvRemoteConfigDialog.kt runOnUiSync missing isFinishing/isDestroyed guard")

    for label, needle in [
        ("HTML esc() helper", "function esc(s)"),
        ("touch drag handler", "dh.ontouchstart"),
        ("selSites pruning", "const validKeys=new Set(sites.map(x=>x.key));"),
    ]:
        if needle not in rcs:
            fail("CONSOLE_RCS", f"Missing {label} in KinoRemoteConfigConsoleHtmlSupport.kt")

    # Node.js syntax check for inline JS in both web consoles
    idx = comp_html.rfind("<script>")
    idx2 = comp_html.rfind("</script>")
    if idx < 0 or idx2 <= idx:
        fail("JS_SYNTAX", "Could not locate <script> block in assets/companion.html")
    else:
        js_kcs = comp_html[idx + 8 : idx2]
        run_node_check("assets/companion.html", js_kcs)

    m = re.search(r"private (?:static String |fun )buildConsoleJs\(\)(?:: String)? \{(.*?)^\s*\}", rcs, re.S | re.M)
    if not m:
        fail("JS_SYNTAX", "Could not locate buildConsoleJs() in TvRemoteConfigServer / KinoRemoteConfigConsoleHtmlSupport")
    else:
        chunks = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
        js_rcs = "const BASE='/admin';\n" + "".join(
            c.replace("\\$", "$").replace("\\n", "\n").replace('\\"', '"').replace("\\\\", "\\") for c in chunks
        )
        run_node_check("KinoRemoteConfigConsoleHtmlSupport.kt", js_rcs)


def run_node_check(label: str, js_code: str) -> None:
    with tempfile.NamedTemporaryFile("w", suffix=".js", encoding="utf-8", delete=False) as tf:
        tf.write(js_code)
        tmp_path = tf.name
    try:
        res = subprocess.run(["node", "--check", tmp_path], capture_output=True, text=True)
        if res.returncode != 0:
            fail("JS_SYNTAX", f"{label} failed node --check:\n{res.stderr.strip()}")
    finally:
        try:
            os.remove(tmp_path)
        except OSError:
            pass


def check_kotlin_spdx_headers() -> None:
    kt_roots = [os.path.join(SRC_MAIN, "kotlin"), os.path.join(ROOT, "shared", "kotlin")]
    kt_paths = []
    for kt_root in kt_roots:
        if os.path.isdir(kt_root):
            kt_paths.extend(glob.glob(os.path.join(kt_root, "**", "*.kt"), recursive=True))
    for path in sorted(kt_paths):
        rel = os.path.relpath(path, ROOT)
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            head = f.read(500)
        if "SPDX-License-Identifier: GPL-3.0-only" not in head:
            fail("SPDX_LICENSE", f"{rel}: missing SPDX-License-Identifier: GPL-3.0-only header")


def check_version_manifest() -> None:
    ver_path = os.path.join(ROOT, "android-tv", "edition-versions.json")
    manifest_path = os.path.join(SRC_MAIN, "AndroidManifest.xml")
    try:
        data = json.load(open(ver_path, "r", encoding="utf-8"))
        tv = data.get("android-tv") or data.get("tv") or (next(iter(data.values())) if isinstance(data, dict) and data and isinstance(next(iter(data.values())), dict) else data)
        vname = str(tv.get("versionName", ""))
        vcode = int(tv.get("versionCode", 0))
        m = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)(?:-(?:alpha|beta|rc)\.\d+)?", vname)
        if not m or int(m.group(3)) > 99 or vcode <= 0:
            fail("VERSIONING", f"Invalid versionName={vname} / versionCode={vcode} in edition-versions.json")
        manifest = open(manifest_path, "r", encoding="utf-8").read()
        mc = re.search(r'android:versionCode="(\d+)"', manifest)
        mn = re.search(r'android:versionName="([^"]+)"', manifest)
        if not mc or not mn:
            fail("VERSIONING", "AndroidManifest.xml missing android:versionCode or android:versionName")
        elif int(mc.group(1)) != vcode or mn.group(1) != vname:
            fail(
                "VERSIONING",
                f"AndroidManifest.xml ({mn.group(1)}/{mc.group(1)}) != edition-versions.json ({vname}/{vcode})",
            )
        rn_path = os.path.join(ROOT, "RELEASE_NOTES.md")
        if os.path.isfile(rn_path):
            rn_lines = open(rn_path, "r", encoding="utf-8").read().splitlines()
            rn_head = rn_lines[0].strip() if rn_lines else ""
            if f"v{vname}" not in rn_head or f"Build {vcode}" not in rn_head:
                fail(
                    "VERSIONING",
                    f"RELEASE_NOTES.md header {rn_head!r} != v{vname} (Build {vcode})",
                )
        else:
            fail("VERSIONING", "Missing RELEASE_NOTES.md")
    except Exception as exc:
        fail("VERSIONING", f"Failed to parse version metadata: {exc}")



def check_settings_no_duplicate_rows() -> None:
    p = resolve_source_path("android-tv/src/main/kotlin/com/poixtig/kino/SettingsScreen.kt")
    with open(p, "r", encoding="utf-8") as f:
        text = f.read()
    current_method = "<top>"
    seen_toggles = {}
    for idx, line in enumerate(text.splitlines(), 1):
        mm = re.match(r'^    (?:private |public |protected |internal |static )*(?:void|fun)\s+([A-Za-z0-9_]+)\s*\(', line)
        if mm:
            current_method = mm.group(1)
            seen_toggles = {}
            continue
        m = re.search(r'\btoggle\(\s*"([^"]+)"\s*,\s*(?:"[^"]*"\s*,\s*)?(Prefs\.[A-Z0-9_]+)', line)
        if m:
            key = (m.group(1), m.group(2))
            if key in seen_toggles:
                fail(
                    "SETTINGS_DUPLICATE",
                    f"SettingsScreen.kt:{current_method}() duplicate toggle {key[0]!r} ({key[1]}) "
                    f"at lines {seen_toggles[key]} and {idx}",
                )
            seen_toggles[key] = idx


def check_tv_ux_and_stability_invariants() -> None:
    required = [
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/TvTitleNormalizer.kt",
            "cleanDisplayTitle(",
            "10-foot dirty title cleaner",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/TvSearchMatcher.kt",
            "aggregateMasterHits(",
            "Multi-source search Master Card aggregation",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/GlobalSearchScreen.kt",
            "TV_INITIAL_SHOWN_LIMIT: Int = 24",
            "32-bit TV 24-card initial search pagination cap",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackFailure.kt",
            "vodStartupFallbackTimeoutMs(",
            "Silent 1-time VOD startup timeout fallback",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/DecoderRenderersFactory.kt",
            "experimentalSetLegacyDecodingEnabled(true)",
            "Legacy PGS decoding enabled in TextRenderer for Blu-ray ISO",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackControls.kt",
            "openEpisodesMenu(",
            "DPAD Up directly opens episodes drawer during playback (zero Menu-key dependency)",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/MainActivity.kt",
            "prefs.getBoolean(Prefs.COMPANION_AUTO_START, false)",
            "LAN companion server defaults to off on cold start (on-demand only)",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/PlayerChrome.kt",
            "扫码导日志",
            "1-click QR diagnostic log export on player error card",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/FocusMotion.kt",
            "isRapidKeyRepeatActive()",
            "Rapid DPAD key-repeat animation downgrade for weak TV GPUs",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/KinoMovieTrackAndReleaseController.kt",
            "main.removeCallbacksAndMessages(null)",
            "MoviePlayer main-looper cleanup on release",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/MoviePlayer.kt",
            "experimentalParseSubtitlesDuringExtraction(false)",
            "Disable extraction-time PGS bitmap transcoding for Blu-ray ISO (androidx/media#2667)",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/KinoBluRaySeekSupport.kt",
            "class BluRayEpSeekMap",
            "CLPI EP_map O(1) SeekMap bridge for Blu-ray ISO",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/BluRayTsPayloadReaderFactory.kt",
            "BluRayLpcmElementaryStreamReader",
            "HDMV 0x80 LPCM elementary stream reader",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/BluRayTsPayloadReaderFactory.kt",
            "primaryAvcCreated",
            "Blu-ray 0x1B AVC secondary PiP/MVC stream deduplication",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/BluRayTsPayloadReaderFactory.kt",
            "sniffPgsSegmentHeader(",
            "Zero-bitmap PGS binary header feature sniffer",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/media/KinoIsoRangeReader.kt",
            "LazyProxyDirectInputStream",
            "Deferred multi-thread PROXY_DIRECT ramp for ISO probe efficiency",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/media/KinoIsoEngine.kt",
            "fun parseClpiEpMap(",
            "Blu-ray CLPI CPI/EP_map coarse keyframe table parser",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlayerHud.kt",
            ".widthIn(max = 608.dp)",
            "Widened 608dp TV loading speed banner preventing MB/s clipping",
        ),
        (
            "android-tv/src/main/kotlin/com/poixtig/kino/PlaybackTrackController.kt",
            "SOFTWARE_AUDIO",
            "Auto software-audio compatibility fallback for unsupported ISO audio tracks",
        ),
    ]
    for rel, needle, desc in required:
        full = resolve_source_path(rel)
        if not os.path.isfile(full):
            fail("TV_UX_INVARIANT", f"Missing file for {desc}: {rel}")
            continue
        content = open(full, "r", encoding="utf-8", errors="ignore").read()
        if needle not in content:
            fail("TV_UX_INVARIANT", f"{rel}: missing {desc} ({needle})")


def strip_line_comment(line: str) -> str:
    in_str = False
    escaped = False
    i = 0
    n = len(line)
    while i < n:
        ch = line[i]
        if in_str:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_str = False
        else:
            if ch == '"':
                in_str = True
            elif ch == "/" and i + 1 < n and line[i + 1] == "/":
                return line[:i]
        i += 1
    return line


def check_kotlin_no_inline_regex() -> None:
    """Prevent re-introducing per-call Regex(...) allocations inside Kotlin functions."""
    kt_roots = [
        os.path.join(ROOT, "android-tv/src/main/kotlin"),
        os.path.join(ROOT, "shared/kotlin"),
    ]
    pat = re.compile(r"\bRegex\(")
    for kt_root in kt_roots:
        if not os.path.isdir(kt_root):
            continue
        for dirpath, _, filenames in os.walk(kt_root):
            for fn in sorted(filenames):
                if not fn.endswith(".kt"):
                    continue
                full = os.path.join(dirpath, fn)
                rel = os.path.relpath(full, ROOT)
                lines = open(full, "r", encoding="utf-8", errors="ignore").read().splitlines()
                in_fun = False
                fun_depth = 0
                for idx, line in enumerate(lines, 1):
                    code = strip_line_comment(line)
                    stripped = code.strip()
                    if not in_fun and re.match(r"^(?:(?:private|internal|public|override|inline|suspend)\s+)*fun\b", stripped):
                        if "{" in code:
                            in_fun = True
                            fun_depth = code.count("{") - code.count("}")
                            if fun_depth <= 0:
                                in_fun = False
                        elif "=" in code and pat.search(code):
                            fail("KOTLIN_INLINE_REGEX", f"{rel}:{idx}: inline Regex(...) in function body")
                        continue
                    if in_fun:
                        if pat.search(code):
                            fail("KOTLIN_INLINE_REGEX", f"{rel}:{idx}: inline Regex(...) in function body")
                        fun_depth += code.count("{") - code.count("}")
                        if fun_depth <= 0:
                            in_fun = False



def check_architecture_layer_boundaries() -> None:
    """Enforce modular layering boundaries and anti-regression ratchets across core/compose/media."""
    kino_root = os.path.join(ROOT, "android-tv/src/main/kotlin/com/poixtig/kino")
    if not os.path.isdir(kino_root):
        return

    # 1. compose/ must never couple to MainActivity (use KinoAppHost / KinoNavRouter / KinoFeatureHost)
    compose_dir = os.path.join(kino_root, "compose")
    if os.path.isdir(compose_dir):
        for fn in sorted(os.listdir(compose_dir)):
            if not fn.endswith(".kt"):
                continue
            full = os.path.join(compose_dir, fn)
            txt = open(full, "r", encoding="utf-8", errors="ignore").read()
            if re.search(r"\bMainActivity\b", txt):
                fail("ARCH_COMPOSE_MAINACTIVITY", f"compose/{fn} references MainActivity (use KinoAppHost/KinoNavRouter/KinoFeatureHost)")

    # 2. media/ must remain completely decoupled from Compose, MainActivity, and View widgets/dialogs
    media_dir = os.path.join(kino_root, "media")
    media_ui_pat = re.compile(
        r"^import\s+(androidx\.compose\.\S+|com\.poixtig\.kino\.compose\.\S+|com\.poixtig\.kino\.MainActivity\b|android\.widget\.\S+|android\.app\.Dialog\b)",
        re.M,
    )
    if os.path.isdir(media_dir):
        for fn in sorted(os.listdir(media_dir)):
            if not fn.endswith(".kt"):
                continue
            full = os.path.join(media_dir, fn)
            txt = open(full, "r", encoding="utf-8", errors="ignore").read()
            m = media_ui_pat.search(txt)
            if m:
                fail("ARCH_MEDIA_UI_LEAK", f"media/{fn} imports UI layer symbol: {m.group(1)}")

    # 3. core/ purity ratchet: never import Compose/MainActivity; only explicit bridge files may import root/media
    core_dir = os.path.join(kino_root, "core")
    core_bridge_allowlist = {
        "KinoFeatureHost.kt",
        "KinoHttpClient.kt",
        "KinoJsonCodec.kt",
        "KinoMemoryGuardian.kt",
        "KinoSettingsRepository.kt",
    }
    core_ui_pat = re.compile(
        r"^import\s+(androidx\.compose\.\S+|com\.poixtig\.kino\.compose\.\S+|com\.poixtig\.kino\.MainActivity\b)",
        re.M,
    )
    if os.path.isdir(core_dir):
        for fn in sorted(os.listdir(core_dir)):
            if not fn.endswith(".kt"):
                continue
            full = os.path.join(core_dir, fn)
            txt = open(full, "r", encoding="utf-8", errors="ignore").read()
            m = core_ui_pat.search(txt)
            if m:
                fail("ARCH_CORE_UI_LEAK", f"core/{fn} imports forbidden UI symbol: {m.group(1)}")
            if fn not in core_bridge_allowlist:
                for imp in re.findall(r"^import\s+(com\.poixtig\.kino\.\S+)", txt, re.M):
                    if not imp.startswith("com.poixtig.kino.core."):
                        fail("ARCH_CORE_REVERSE_DEP", f"core/{fn} imports non-core symbol: {imp}")

    # 4. HttpURLConnection ratchet: prevent re-introducing unpooled HttpURLConnection outside low-level boundaries
    http_url_conn_allowlist = {
        "CatPawEngine.kt",
        "DrpyEngine.kt",
        "GuardEngine.kt",
        "ProxyAddress.kt",
        "RequestScope.kt",
    }
    # 5. Prefs.FILE direct SharedPreferences ratchet: force runtime settings access through KinoSettingsRepository
    prefs_file_allowlist = {
        "MainActivity.kt",
        "SecureStorage.kt",
        "core/KinoSettingsRepository.kt",
    }
    # 6. Raw Executor/ThreadPool ratchet: force new background pools through KinoExecutors / KinoCoroutines
    raw_executor_allowlist = {
        "core/KinoExecutors.kt",
    }

    prefs_pat = re.compile(r"getSharedPreferences\s*\(\s*Prefs\.FILE")
    exec_pat = re.compile(r"\b(Executors\.new\w+|ThreadPoolExecutor\s*\(|ScheduledThreadPoolExecutor\s*\()")

    for dp, _, fns in os.walk(kino_root):
        for fn in sorted(fns):
            if not fn.endswith(".kt"):
                continue
            full = os.path.join(dp, fn)
            rel = os.path.relpath(full, kino_root)
            txt = open(full, "r", encoding="utf-8", errors="ignore").read()
            if "HttpURLConnection" in txt and rel not in http_url_conn_allowlist:
                fail("ARCH_HTTP_URL_CONN_RATCHET", f"{rel} introduces HttpURLConnection (use KinoHttpClient)")
            if prefs_pat.search(txt) and rel not in prefs_file_allowlist:
                fail("ARCH_PREFS_FILE_RATCHET", f"{rel} accesses Prefs.FILE directly (use KinoSettingsRepository)")
            if exec_pat.search(txt) and rel not in raw_executor_allowlist:
                fail("ARCH_RAW_EXECUTOR_RATCHET", f"{rel} creates raw thread pool (use KinoExecutors/KinoCoroutines)")


def check_native_16kb_page_alignment_contract() -> None:
    """Verify all first-party native build scripts enforce 16KB ELF page alignment and build_android_tv audits arm64-v8a .so."""
    required_scripts = (
        "scripts/build_android_tv.py",
        "scripts/build_rust_stream_core.py",
        "scripts/build_catpaw_android.py",
        "scripts/build_python_android.py",
        "scripts/build_quickjs_deadline.py",
        "scripts/native/build.py",
    )
    for rel in required_scripts:
        full = os.path.join(ROOT, rel)
        if not os.path.isfile(full):
            continue
        content = open(full, "r", encoding="utf-8", errors="ignore").read()
        if "max-page-size=16384" not in content:
            fail("NATIVE_16KB_FLAG_MISSING", f"{rel} missing -Wl,-z,max-page-size=16384 linker flag")
    build_tv = open(os.path.join(ROOT, "scripts/build_android_tv.py"), "r", encoding="utf-8", errors="ignore").read()
    if "compatible_16kb" not in build_tv or "inspect_elf" not in build_tv:
        fail("NATIVE_16KB_AUDIT_MISSING", "scripts/build_android_tv.py must audit arm64-v8a .so 16KB alignment via inspect_elf")



def check_single_track_compose_ui() -> None:
    """Enforce single-track Jetpack Compose UI on migrated screens and prevent legacy View regressions."""
    retired_files = (
        "android-tv/src/main/kotlin/com/poixtig/kino/TvHistoryGridSupport.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/SourcePickerAdapters.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/KinoSettingsCategoryAndRowHelper.kt",
    )
    for rel in retired_files:
        if os.path.exists(os.path.join(ROOT, rel)):
            fail("SINGLE_TRACK_UI", f"Retired legacy View file must not reappear: {rel}")

    compose_bridges = (
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHomeBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDetailBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSearchBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeLiveScreen.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeCollectionScreens.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlayerHud.kt",
    )
    for rel in compose_bridges:
        full = os.path.join(ROOT, rel)
        if not os.path.isfile(full):
            continue
        txt = open(full, "r", encoding="utf-8", errors="ignore").read()
        if "if (!a.isTvDevice()) return" in txt or "if (!activity.isTvMode()) return" in txt:
            fail("SINGLE_TRACK_UI", f"{rel} still contains dual-track isTvDevice/isTvMode guard")
        if "falling back to legacy view" in txt:
            fail("SINGLE_TRACK_UI", f"{rel} still contains legacy View fallback")



def check_sqlite_data_layer() -> None:
    """Verify modular SQLite WAL data layer and repository presence."""
    required = (
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoDatabase.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoWatchHistoryRepository.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoFavoritesRepository.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoVideoSkipRepository.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoSearchHistoryRepository.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoSeriesScrapeRepository.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoTrackPreferenceRepository.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/data/KinoLibraryModule.kt",
    )
    for rel in required:
        full = os.path.join(ROOT, rel)
        if not os.path.isfile(full):
            fail("SQLITE_DATA_LAYER", f"Missing required SQLite data-layer module: {rel}")
    db_src = open(os.path.join(ROOT, required[0]), "r", encoding="utf-8", errors="ignore").read()
    if "enableWriteAheadLogging()" not in db_src or "PRAGMA synchronous = NORMAL" not in db_src:
        fail("SQLITE_DATA_LAYER", "KinoDatabase.kt must enable WAL mode and PRAGMA synchronous = NORMAL")


def check_zero_recyclerview_legacy() -> None:
    """Ensure zero legacy androidx.recyclerview.widget imports remain after single-track Compose cutover."""
    for dirpath, _, filenames in os.walk(os.path.join(ROOT, "android-tv/src/main/kotlin")):
        for fn in sorted(filenames):
            if not fn.endswith(".kt"):
                continue
            path = os.path.join(dirpath, fn)
            text = open(path, "r", encoding="utf-8", errors="ignore").read()
            if "import androidx.recyclerview.widget." in text:
                fail("ZERO_RECYCLERVIEW", f"{os.path.relpath(path, ROOT)} still imports androidx.recyclerview.widget.*")


def check_domain_subpackages() -> None:
    """Verify Phase 4 modular domain subpackages exist and stay populated."""
    required_pkgs = (
        "android-tv/src/main/kotlin/com/poixtig/kino/app/KinoMainLifecycleCoordinator.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/app/KinoMainStartupCoordinator.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/app/KinoMainStageCoordinator.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/live/KinoLiveControllerPolicySupport.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/danmu/DanmuOwnership.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/backup/SettingsBackupJsonCodec.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/scrape/KinoSeriesScrapeStoreCodecSupport.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/playback/KinoPlaybackVideoOutputListener.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/playback/KinoPlaybackSurfaceListener.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/playback/KinoPlaybackEngineRouter.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/search/TvSearchBudget.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/source/KinoSourceKeyCodec.kt",
    )
    for rel in required_pkgs:
        if not os.path.isfile(os.path.join(ROOT, rel)):
            fail("DOMAIN_SUBPACKAGES", f"Missing required Phase 4 domain module: {rel}")


def check_compose_stateflow_bridges() -> None:
    """Verify Phase 5 core Compose UI state holders/bridges expose immutable StateFlow and collectAsState."""
    stateflow_holders = (
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoHomeStateController.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoDetailStateController.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSearchBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlayerHud.kt",
    )
    for rel in stateflow_holders:
        txt = open(os.path.join(ROOT, rel), encoding="utf-8", errors="replace").read()
        if "StateFlow<" not in txt or "MutableStateFlow(" not in txt:
            fail("COMPOSE_STATEFLOW", f"{rel} must expose immutable StateFlow backed by MutableStateFlow")
    collectors = (
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeHomeBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeDetailBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposeSearchBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/compose/KinoComposePlayerHud.kt",
    )
    for rel in collectors:
        txt = open(os.path.join(ROOT, rel), encoding="utf-8", errors="replace").read()
        if ".collectAsStateWithLifecycle()" not in txt:
            fail("COMPOSE_STATEFLOW", f"{rel} must observe StateFlow via collectAsStateWithLifecycle()")
        if ".collectAsState()" in txt:
            fail("COMPOSE_STATEFLOW", f"{rel} must not use raw collectAsState(); use collectAsStateWithLifecycle()")




def check_rust_production_zero_panic() -> None:
    """Enforce zero unwrap()/expect()/panic!() in Rust production code (outside #[cfg(test)])."""
    rs_root = os.path.join(ROOT, "native", "kino-stream-core", "src")
    if not os.path.isdir(rs_root):
        return
    panic_pat = re.compile(r"\.(?:unwrap|expect)\s*\(|\b(?:panic|todo|unimplemented)!\s*\(")
    for dirpath, _, filenames in os.walk(rs_root):
        for fn in sorted(filenames):
            if not fn.endswith(".rs"):
                continue
            fp = os.path.join(dirpath, fn)
            rel = os.path.relpath(fp, ROOT)
            in_test = False
            with open(fp, encoding="utf-8", errors="replace") as f:
                for lineno, line in enumerate(f, 1):
                    if "#[cfg(test)]" in line:
                        in_test = True
                    if in_test:
                        continue
                    stripped = line.strip()
                    if stripped.startswith("//"):
                        continue
                    if panic_pat.search(stripped):
                        fail("RUST_ZERO_PANIC", f"{rel}:{lineno}: production panic/unwrap/expect forbidden -> {stripped[:100]}")


def check_no_new_marco_traces() -> None:
    """Prevent regression of removed MarcoMovie/Pilipala/mm_* identifiers and legacy upstream notice assets."""
    forbidden_res_or_id = re.compile(
        r"(?i)\b(?:mm_tv_[a-z0-9_]*|mm_background|mm_tv_background|mm_monochrome|mm_cloud_share|com\.pilipala\.marcomovie)\b|\.mm_perm_probe|Copyright\s*\(C\)\s*2026\s+Pilipala"
    )
    forbidden_filename = re.compile(r"(?i)^MarcoMovie-")
    legacy_token_pat = re.compile(r"(?i)_mm_token")
    legacy_proto_pat = re.compile(r"(?i)marco:catvod-crypto|marco://python-native")

    token_compat_whitelist = {
        "android-tv/src/main/kotlin/com/poixtig/kino/LocalProxy.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/ProxyAddress.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/TvLanConfigBridge.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/KinoPlaybackEngineMenus.kt",
        "android-tv/src/main/kotlin/com/poixtig/kino/JsEngine.kt",
        "scripts/kino_ci_gate.py",
    }
    proto_compat_whitelist = {
        "android-tv/src/main/kotlin/com/poixtig/kino/JsEngine.kt",
        "scripts/kino_ci_gate.py",
    }
    skip_dirs = {".git", "build", "target", "dist", "__pycache__"}

    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames if d not in skip_dirs]
        for fn in sorted(filenames):
            rel = os.path.relpath(os.path.join(dirpath, fn), ROOT)
            if forbidden_res_or_id.search(fn) or forbidden_filename.search(fn):
                fail("MARCO_TRACE_GATE", f"Forbidden legacy filename: {rel}")
            if not fn.endswith((".kt", ".xml", ".py", ".mjs", ".js", ".cjs", ".rs", ".md", ".txt")) and fn != "NOTICE":
                continue
            if rel == "scripts/kino_ci_gate.py":
                continue
            fp = os.path.join(dirpath, fn)
            with open(fp, encoding="utf-8", errors="replace") as f:
                for lineno, line in enumerate(f, 1):
                    if forbidden_res_or_id.search(line):
                        fail("MARCO_TRACE_GATE", f"{rel}:{lineno}: forbidden legacy identifier -> {line.strip()[:100]}")
                    if legacy_token_pat.search(line) and rel not in token_compat_whitelist:
                        fail("MARCO_TRACE_GATE", f"{rel}:{lineno}: use _kino_token instead of _mm_token")
                    if legacy_proto_pat.search(line) and rel not in proto_compat_whitelist:
                        fail("MARCO_TRACE_GATE", f"{rel}:{lineno}: use kino: protocol instead of marco:")


def check_compose_motion_tokens() -> None:
    """Enforce MotionTokens usage for interactive Compose tween durations (spinner loops excluded)."""
    compose_dir = os.path.join(ROOT, "android-tv", "src", "main", "kotlin", "com", "poixtig", "kino", "compose")
    if not os.path.isdir(compose_dir):
        return
    hardcoded_tween = re.compile(r"animationSpec\s*=\s*tween\(\s*durationMillis\s*=\s*\d+")
    for fn in sorted(os.listdir(compose_dir)):
        if not fn.endswith(".kt"):
            continue
        fp = os.path.join(compose_dir, fn)
        rel = os.path.relpath(fp, ROOT)
        with open(fp, encoding="utf-8", errors="replace") as f:
            for lineno, line in enumerate(f, 1):
                if hardcoded_tween.search(line):
                    fail("MOTION_TOKENS", f"{rel}:{lineno}: use MotionTokens.DURATION_* instead of hardcoded durationMillis")



def check_compose_no_pure_white_glare() -> None:
    """Forbid raw Color.White / 0xFFFFFFFF in Compose UI to preserve high-contrast dark-screen anti-blooming."""
    compose_dir = os.path.join(ROOT, "android-tv", "src", "main", "kotlin", "com", "poixtig", "kino", "compose")
    if not os.path.isdir(compose_dir):
        return
    pure_white = re.compile(r"\bColor\.White\b|0x[Ff]{8}")
    for fn in sorted(os.listdir(compose_dir)):
        if not fn.endswith(".kt"):
            continue
        fp = os.path.join(compose_dir, fn)
        rel = os.path.relpath(fp, ROOT)
        with open(fp, encoding="utf-8", errors="replace") as f:
            for lineno, line in enumerate(f, 1):
                if pure_white.search(line):
                    fail("PURE_WHITE_GLARE", f"{rel}:{lineno}: use KinoComposeTokens pearl/rim tokens instead of pure white")



def check_no_mobile_shell_legacy() -> None:
    """Forbid reintroducing stripped mobile shell classes in this pure Android TV repository."""
    kt_base = os.path.join(ROOT, "android-tv", "src", "main", "kotlin", "com", "poixtig", "kino")
    for forbidden in ("MobileShell.kt", "MobileDetailScreen.kt"):
        if os.path.exists(os.path.join(kt_base, forbidden)):
            fail("MOBILE_LEGACY", f"android-tv/.../{forbidden} must not exist in pure Android TV build")


def check_kotlin_zero_bang_and_tv_font_floor() -> None:
    """Lock in production Kotlin zero-`!!`, zero-GlobalScope, lifecycle-aware collect, and 12sp TV floor."""
    kt_root = os.path.join(SRC_MAIN, "kotlin", "com", "poixtig", "kino")
    js_in_html_allow = {
        "KinoRemoteConfigConsoleHtmlSupport.kt",
        "KinoRemoteInputHttpAndHtmlSupport.kt",
    }
    font_rx = re.compile(r"fontSize\s*=\s*(\d+(?:\.\d+)?)\.sp")
    lifecycle_exit_allow = {"KinoMainLifecycleCoordinator.kt"}
    for dirpath, _, filenames in os.walk(kt_root):
        for fname in sorted(filenames):
            if not fname.endswith(".kt"):
                continue
            fpath = os.path.join(dirpath, fname)
            rel = os.path.relpath(fpath, ROOT)
            is_compose = os.path.basename(dirpath) == "compose"
            with open(fpath, "r", encoding="utf-8", errors="ignore") as f:
                lines = f.readlines()
            if is_compose and fname != "KinoComposeTheme.kt":
                hex_cnt = len(re.findall(r"Color\(0x[0-9A-Fa-f]{8}\)", "".join(lines)))
                if hex_cnt > 10:
                    fail("COMPOSE_HEX_CEILING", f"{rel}: {hex_cnt} raw Color(0x...) literals exceed ceiling 10; use KinoComposeTokens")
            for idx, line in enumerate(lines, 1):
                stripped = line.strip()
                if stripped.startswith("//") or stripped.startswith("*"):
                    continue
                if "!!" in line and fname not in js_in_html_allow:
                    fail("KOTLIN_ZERO_BANG", f"{rel}:{idx}: forbidden non-null assertion '!!' -> {stripped[:100]}")
                if re.search(r"\bGlobalScope\b", line):
                    fail("COROUTINE_GLOBAL_SCOPE", f"{rel}:{idx}: forbidden GlobalScope -> {stripped[:100]}")
                if re.search(r"\.(?:lowercase|uppercase)\(\s*\)", line):
                    fail("LOCALE_ROOT_CASE", f"{rel}:{idx}: use Locale.ROOT with lowercase()/uppercase() -> {stripped[:100]}")
                if re.search(r"String\.format\(\s*\"", line):
                    fail("LOCALE_ROOT_FORMAT", f"{rel}:{idx}: pass Locale.ROOT to String.format() -> {stripped[:100]}")
                if "isFinishing" in line and fname not in lifecycle_exit_allow:
                    win = "".join(lines[max(0, idx - 2):min(len(lines), idx + 1)])
                    if "isDestroyed" not in win and "isHostAlive" not in win:
                        fail("ACTIVITY_DESTROYED_GUARD", f"{rel}:{idx}: isFinishing guard missing isDestroyed -> {stripped[:100]}")
                if is_compose:
                    if "collectAsState(" in line:
                        fail("COMPOSE_RAW_COLLECT", f"{rel}:{idx}: use collectAsStateWithLifecycle() instead of collectAsState()")
                    if re.search(r"\bdlg\??\.(?:show|dismiss)\(\)", line):
                        fail("COMPOSE_SAFE_DIALOG", f"{rel}:{idx}: use TvDialogFocusCoordinator.safeShow/safeDismiss instead of raw dlg.show/dismiss")
                    if re.search(r"\brunCatching\s*\{[^\n]*\.(?:scrollToItem|animateScrollToItem|kinoScrollToItem|kinoSnapToItem)\s*\(", line):
                        fail("COMPOSE_SUSPEND_RUN_CATCHING", f"{rel}:{idx}: use cancellation-safe kinoScrollToItem()/kinoSnapToItem() instead of runCatching around suspend scroll")
                    for m in font_rx.finditer(line):
                        if float(m.group(1)) < 12.0:
                            fail("TV_FONT_FLOOR", f"{rel}:{idx}: fontSize {m.group(1)}.sp < 12.sp TV accessibility floor")



def check_compose_dialog_focus_and_brand_sync() -> None:
    """Ratchet: ban raw attachToDialog() outside HostBridge and guard monochrome Kinema 24 assets + weak-GPU splash gate."""
    compose_dir = os.path.join(ROOT, "android-tv/src/main/kotlin/com/poixtig/kino/compose")
    for fn in sorted(os.listdir(compose_dir)):
        if not fn.endswith(".kt") or fn == "KinoComposeHostBridge.kt":
            continue
        p = os.path.join(compose_dir, fn)
        txt = open(p, "r", encoding="utf-8", errors="ignore").read()
        if "attachToDialog(" in txt:
            fail("COMPOSE_BIND_DIALOG_FOCUS", f"compose/{fn} must use KinoComposeHostBridge.bindDialogFocus() instead of raw attachToDialog()")

    required_brand = (
        "android-tv/src/main/res/mipmap-anydpi-v26/kino_tv_launcher.xml",
        "android-tv/src/main/res/drawable-xxxhdpi/kino_tv_foreground.png",
        "android-tv/src/main/res/drawable-xxxhdpi/kino_tv_banner.png",
        "android-tv/src/main/res/drawable-nodpi/logo_mark.png",
    )
    for rel in required_brand:
        if not os.path.isfile(os.path.join(ROOT, rel)):
            fail("KINO_BRAND_MONOCHROME_SYNC", f"Missing required brand asset: {rel}")

    splash = open(os.path.join(compose_dir, "KinoComposeLaunchSplash.kt"), "r", encoding="utf-8", errors="ignore").read()
    if "TvGlassTier.isWeakTvGpu()" not in splash or "KinemaGlideSplashContent" not in splash:
        fail("KINO_BRAND_MONOCHROME_SYNC", "KinoComposeLaunchSplash.kt must keep KinemaGlideSplashContent and TvGlassTier.isWeakTvGpu() gate")


def main() -> int:
    print("Running Poixtig/Kino CI Quality & Security Gate...")
    check_banned_labels_and_emojis()
    check_monochrome_palette()
    check_api23_and_android14()
    check_embedded_web_js_and_security()
    check_kotlin_spdx_headers()
    check_version_manifest()
    check_tv_ux_and_stability_invariants()
    check_settings_no_duplicate_rows()
    check_kotlin_no_inline_regex()
    check_architecture_layer_boundaries()
    check_native_16kb_page_alignment_contract()
    check_single_track_compose_ui()
    check_sqlite_data_layer()
    check_zero_recyclerview_legacy()
    check_domain_subpackages()
    check_compose_stateflow_bridges()
    check_rust_production_zero_panic()
    check_no_new_marco_traces()
    check_compose_motion_tokens()
    check_compose_no_pure_white_glare()
    check_no_mobile_shell_legacy()
    check_kotlin_zero_bang_and_tv_font_floor()
    check_compose_dialog_focus_and_brand_sync()

    if failures:
        print(f"\nFAILED ({len(failures)} violation(s)):")
        for item in failures:
            print("  -", item)
        return 1

    print("ALL KINO CI QUALITY & SECURITY GATES PASSED!")
    return 0


if __name__ == "__main__":
    sys.exit(main())
