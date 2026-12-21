"""Offline regression for TV startup, source switching and explicit credential sharing."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin
from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
JAVA_SOURCES = ROOT / "android-tv/src/main/java/com/pilipala/marcomovie"
KOTLIN_SOURCES = ROOT / "android-tv/src/main/kotlin/com/pilipala/marcomovie"
ORIGINAL = len(sys.argv) == 3 and sys.argv[1] == "--original"

STUBS = {
    "android/content/SharedPreferences.java": """
package android.content;
import java.util.*;
public final class SharedPreferences {
    private final Map<String, Object> values = new HashMap<>();
    public synchronized Map<String, ?> getAll() { return new HashMap<>(values); }
    public synchronized boolean contains(String key) { return values.containsKey(key); }
    public synchronized String getString(String key, String fallback) {
        return (String) values.getOrDefault(key, fallback);
    }
    public synchronized long getLong(String key, long fallback) {
        return (Long) values.getOrDefault(key, fallback);
    }
    public Editor edit() { return new Editor(); }
    public final class Editor {
        private final Map<String, Object> changes = new HashMap<>();
        public Editor putString(String key, String value) { changes.put(key, value); return this; }
        public Editor putLong(String key, long value) { changes.put(key, value); return this; }
        public Editor remove(String key) { changes.put(key, null); return this; }
        public void apply() {
            synchronized (SharedPreferences.this) {
                changes.forEach((key, value) -> {
                    if (value == null) values.remove(key); else values.put(key, value);
                });
            }
        }
    }
}
""",
    "android/content/Context.java": """
package android.content;
import java.io.File;
import java.util.*;
public class Context {
    public static final int MODE_PRIVATE = 0;
    private final Map<String, SharedPreferences> prefs = new HashMap<>();
    public Context getApplicationContext() { return this; }
    public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
        return prefs.computeIfAbsent(name, n -> new SharedPreferences());
    }
    public static final ThreadLocal<Runnable> beforeFilesDir = new ThreadLocal<>();
    public File getFilesDir() {
        Runnable hook = beforeFilesDir.get();
        if (hook != null) { beforeFilesDir.remove(); hook.run(); }
        return new File(System.getProperty("fixture.root"), "files");
    }
    public File getCacheDir() { return null; }
    public File getExternalFilesDir(String type) { return null; }
    public File getExternalCacheDir() { return null; }
}
""",
    "android/content/DialogInterface.java": """
package android.content;
public interface DialogInterface {
    int BUTTON_NEGATIVE = -2;
    interface OnClickListener { void onClick(DialogInterface dialog, int which); }
}
""",
    "android/os/Environment.java": """
package android.os;
import java.io.File;
public class Environment {
    public static final ThreadLocal<Runnable> beforeExternalRoot = new ThreadLocal<>();
    public static File getExternalStorageDirectory() {
        Runnable hook = beforeExternalRoot.get();
        if (hook != null) { beforeExternalRoot.remove(); hook.run(); }
        return new File(System.getProperty("fixture.root"), "external");
    }
}
""",
    "com/pilipala/marcomovie/MainActivity.java": """
package com.pilipala.marcomovie;
import android.content.*;
import java.util.*;
import java.util.concurrent.Executor;
public class MainActivity extends Context {
    public Cms.Config config = new Cms.Config();
    public Cms.Site center;
    public final List<String> loggedDrives = new ArrayList<>();
    public final SourceEngine configEngine = new SourceEngine();
    public SourceEngine engine(Cms.Site site) { return configEngine; }
    public Executor worker = Runnable::run;
    public Ui ui = new Ui();
    public boolean isFinishing() { return false; }
    public void toast(String text) {}
    public String message(Throwable error) { return error.getMessage(); }
}
""",
    "com/pilipala/marcomovie/Cms.java": """
package com.pilipala.marcomovie;
import java.util.*;
public class Cms {
    public static class Config { public List<Site> sites = new ArrayList<>(); public String origin = "", spider = ""; }
    public static class Site {
        public String key, name, api, jar;
        public Object ext;
        public String primaryJar(Config config) { return jar == null || jar.isEmpty() ? config.spider : jar; }
    }
}
""",
    "com/pilipala/marcomovie/FixtureDependencies.java": """
package com.pilipala.marcomovie;
import android.content.*;
import java.util.*;
class Ui { void post(Runnable task) { task.run(); } }
class JsEngine { static boolean eligible(Cms.Site site) { return site.api.endsWith(".js"); } }
class SourceEngine { boolean verified; }
class ProxyAddress { static int port = 45678; }
class AccountPanel {
    static Cms.Site findConfigCenterSite(MainActivity a) { return a.center; }
    static List<String> scopedPanLogins(MainActivity a, Cms.Site center) { return new ArrayList<>(a.loggedDrives); }
    static boolean isVerifiedPanEngine(SourceEngine engine) { return engine.verified; }
    static void promoteGlobalVaultLogin(MainActivity a, String drive) {}
    static void notifyLiveRefreshIfShowing() {}
    static void markDriveLoggedIn(MainActivity a, String drive, boolean state) {}
}
class SourceController {
    static void ensureProxy(MainActivity a, Cms.Config c) {}
    static int evictIdleVodEnginesForCookieSync(MainActivity a) { return 0; }
}
class AppLog {
    static void w(String tag, String text, Throwable error) { throw new AssertionError(text, error); }
}
class AppDialog {
    static DialogInterface.OnClickListener positive, negative;
    static int defaultFocus;
    static class Builder {
        Builder(MainActivity a) {}
        Builder setTitle(String s) { return this; }
        Builder setMessage(String s) { return this; }
        Builder setNegativeButton(String s, DialogInterface.OnClickListener fn) {
            negative = fn; return this;
        }
        Builder setPositiveButton(String s, DialogInterface.OnClickListener fn) {
            positive = fn; return this;
        }
        Builder setDefaultFocusButton(int which) { defaultFocus = which; return this; }
        void show() {}
    }
}
""",
}


def _resolve_prod_source(stem: str) -> Path:
    kt_path = KOTLIN_SOURCES / f"{stem}.kt"
    if kt_path.exists():
        return kt_path
    return JAVA_SOURCES / f"{stem}.java"


def _iter_active_sources():
    kt_stems = set()
    if KOTLIN_SOURCES.is_dir():
        for path in sorted(KOTLIN_SOURCES.rglob("*.kt")):
            kt_stems.add(path.stem)
            yield path
    if JAVA_SOURCES.is_dir():
        for path in sorted(JAVA_SOURCES.rglob("*.java")):
            if path.stem not in kt_stems:
                yield path


def check_call_sites():
    """These entry points run in Android; the executable fixture below tests the real writer."""
    matcher = re.compile(r"NetdiskCookieSync\s*\.\s*(\w+)\s*\(")
    consent_calls = []
    for path in _iter_active_sources():
        source = path.read_text(encoding="utf-8")
        for method in matcher.findall(source):
            assert method not in {
                "syncAllSources", "syncAllSourcesAsync", "prepareSiteBeforeInit",
                "mirrorVaultToDirectories", "rewriteSiteExtForRuntime",
            }, f"{path.name}: automatic credential write or substitution via {method}"
            if method == "confirmSyncAllSources":
                consent_calls.append(path.name)
                assert (
                    '"syncAllSources".equals(action)' in source
                    or '"syncAllSources" == action' in source
                    or 'action == "syncAllSources"' in source
                )
    assert consent_calls in (["AccountPanel.kt"], ["AccountPanel.java"]), consent_calls
    writer = _resolve_prod_source("NetdiskCookieSync").read_text(encoding="utf-8")
    assert len(re.findall(r"\bsyncAllSourcesAsync\(", writer)) == 2
    assert len(re.findall(r"\bsyncAllSources\(", writer)) == 2
    print("PASS: app entry points fan out only from explicit AccountPanel confirmation", flush=True)


def main():
    if not ORIGINAL:
        check_call_sites()
    jdk = resolve_jdk_bin()
    json_jar = ensure_json_jar()
    with tempfile.TemporaryDirectory(prefix="tv-netdisk-isolation-") as tmp:
        work = Path(tmp)
        paths = []
        for name, text in STUBS.items():
            file = work / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(text, encoding="utf-8")
            paths.append(file)
        original_source = Path(sys.argv[2]).resolve() if ORIGINAL else _resolve_prod_source("NetdiskCookieSync")
        extra_sources = [] if ORIGINAL else [_resolve_prod_source("NetdiskCookiePurgeAndCatPawSupport")]
        prod_sources = [original_source, *extra_sources]
        prod_kt = [p for p in prod_sources if p.suffix == ".kt"]
        prod_java = [p for p in prod_sources if p.suffix == ".java"]
        fixture_java = Path(__file__).parent / "fixtures/netdisk-account-isolation/NetdiskAccountIsolationChecks.java"
        runtime_cp = [str(work), str(json_jar)]

        if prod_kt:
            kotlinc = os.environ.get("KOTLINC") or shutil.which("kotlinc")
            if not kotlinc:
                print(
                    "SKIP JVM NetdiskAccountIsolationChecks (kotlinc not found locally; "
                    "call-site invariants passed and CI runs full Kotlin JVM suite)",
                    flush=True,
                )
                return
            kotlin_stdlib = Path(kotlinc).resolve().parents[1] / "lib" / "kotlin-stdlib.jar"
            if not kotlin_stdlib.exists():
                raise AssertionError(f"kotlin-stdlib.jar not found next to kotlinc: {kotlin_stdlib}")
            runtime_cp.append(str(kotlin_stdlib))

            # 1. Compile stubs
            subprocess.run(
                [
                    str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-Xlint:-options", "-classpath", str(json_jar), "-d", str(work),
                    *map(str, paths),
                ],
                check=True,
            )
            # 2. Compile Kotlin production sources against stubs + org.json
            subprocess.run(
                [
                    kotlinc, "-jvm-target", "1.8",
                    "-cp", os.pathsep.join((str(work), str(json_jar))),
                    "-d", str(work),
                    *map(str, prod_kt),
                ],
                check=True,
            )
            # 3. Compile NetdiskAccountIsolationChecks.java against Kotlin classes
            subprocess.run(
                [
                    str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-Xlint:-options", "-classpath", os.pathsep.join(runtime_cp), "-d", str(work),
                    *map(str, prod_java), str(fixture_java),
                ],
                check=True,
            )
        else:
            subprocess.run(
                [
                    str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-classpath", str(json_jar), "-d", str(work),
                    *map(str, prod_java), str(fixture_java), *map(str, paths),
                ],
                check=True,
            )

        subprocess.run(
            [
                str(jdk / ("java" + SUFFIX)), f"-Dfixture.root={work / 'data'}",
                "-classpath", os.pathsep.join(runtime_cp),
                "com.pilipala.marcomovie.NetdiskAccountIsolationChecks",
                *(["original"] if ORIGINAL else []),
            ],
            check=True,
        )


if __name__ == "__main__":
    main()
