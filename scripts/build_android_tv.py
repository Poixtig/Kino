"""Build the standalone Kino Android TV APK from android-tv/."""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

from android_build_common import (
    DIST,
    ENV,
    JDK,
    RELEASE_SIGNER_SHA256,
    ROOT,
    SDK,
    exe,
    resolve_signing_key,
    run,
)
from prepare_android_tv_platform import prepare as tv_compile_sdk
from android_package_names import compatibility_alias, package_name
from android_build_common import toolchain
from native_elf import inspect_elf, missing_libcpp_symbols
from build_python_android import TARGETS as PYTHON_TARGETS, build_for_module as build_python_module
from build_quickjs_deadline import build as build_quickjs_deadline
from build_rust_stream_core import build as build_rust_stream_core
from build_catpaw_android import assets_for_package, build as build_catpaw

MODULE = ROOT / 'android-tv'
SRC = MODULE / 'src/main'
BUILD = MODULE / 'build'
ABIS = ('armeabi-v7a', 'arm64-v8a')


def build_tv_python_runtime():
    native_libs, assets = build_python_module(MODULE, abis=ABIS)
    ndk = toolchain()
    for abi in ABIS:
        unpack = BUILD / 'python/unpack' / abi
        bridge = BUILD / 'python/so' / abi / 'libkino_python.so'
        # The packaged CPython library has no SONAME. Link by basename so Android
        # can resolve it in the app's native library directory on every device.
        subprocess.run([
            exe(ndk / 'bin', 'clang'), '--target=' + PYTHON_TARGETS[abi][2],
            '--sysroot=' + str(ndk / 'sysroot'), '-shared', '-fPIC', '-O2',
            '-I' + str(unpack / 'include/python3.11'), '-Wl,--no-undefined',
            '-Wl,-z,max-page-size=16384', '-Wl,-soname,libkino_python.so',
            SRC / 'cpp/python_bridge.c', '-L' + str(unpack / 'jniLibs' / abi),
            '-l:libpython3.11.so', '-llog', '-o', bridge,
        ], check=True)
        dynamic = subprocess.check_output([exe(ndk / 'bin', 'llvm-readelf'), '-d', bridge])
        needed = re.findall(rb'\(NEEDED\)[^\n]*?\[([^\]\r\n]+)\]', dynamic)
        if b'libpython3.11.so' not in needed or any(b'/' in name or b'\\' in name for name in needed):
            raise RuntimeError(f'Invalid TV CPython bridge dependencies for {abi}: {needed}')
        native_libs[f'lib/{abi}/{bridge.name}'] = bridge.read_bytes()
    return native_libs, assets


def main():
    android_jar = tv_compile_sdk()

    dependencies = []
    compiler_plugins = []
    native_files = {}
    cpp_candidates = {abi: [] for abi in ABIS}
    java_resources = {}
    resource_dirs = []
    aar_asset_dirs = []
    packages = []
    dep_proguard_files = []

    items = json.loads((MODULE / 'dependencies.json').read_text(encoding='utf-8'))
    for filename in ('media-dependencies.json', 'torrent-dependencies.json', 'decoder-dependencies.json', 'compose-dependencies.json'):
        manifest = MODULE / filename
        if manifest.exists():
            items += json.loads(manifest.read_text(encoding='utf-8'))

    for item in items:
        native_members = item.get('native_members') or []
        if not item.get('java_classes', True) and native_members:
            if not any(any(m.startswith(f'lib/{abi}/') for abi in ABIS) for m in native_members):
                continue
        jar = ROOT / 'tools/java-dependencies' / item['url'].rsplit('/', 1)[1]
        jar.parent.mkdir(parents=True, exist_ok=True)
        if not jar.exists():
            last_err = None
            tmp_jar = jar.with_suffix(jar.suffix + '.tmp')
            for attempt in range(4):
                try:
                    req = urllib.request.Request(
                        item['url'],
                        headers={'User-Agent': 'Kino-Android-TV-Builder/1.0'},
                    )
                    data = urllib.request.urlopen(req, timeout=45).read()
                    if hashlib.sha256(data).hexdigest() != item['sha256']:
                        raise RuntimeError('Dependency digest mismatch: ' + item['name'])
                    tmp_jar.write_bytes(data)
                    tmp_jar.replace(jar)
                    last_err = None
                    break
                except Exception as exc:
                    last_err = exc
                    if tmp_jar.exists():
                        tmp_jar.unlink()
                    if attempt < 3:
                        import time
                        time.sleep(2 ** (attempt + 1))
            if last_err is not None:
                raise last_err
        if hashlib.sha256(jar.read_bytes()).hexdigest() != item['sha256']:
            raise RuntimeError('Dependency digest mismatch: ' + item['name'])
        if jar.suffix == '.aar':
            unpack = BUILD / 'aar' / jar.stem
            unpack.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(jar) as z:
                names = set(z.namelist())
                if 'classes.jar' in names:
                    classes = unpack / 'classes.jar'
                    classes.write_bytes(z.read('classes.jar'))
                    dependencies.append(classes)
                for name in sorted(names):
                    if name.startswith('libs/') and name.endswith('.jar'):
                        lib_jar = unpack / name.replace('/', '_')
                        lib_jar.write_bytes(z.read(name))
                        dependencies.append(lib_jar)
                if 'AndroidManifest.xml' in names:
                    manifest = ET.fromstring(z.read('AndroidManifest.xml'))
                    pkg = manifest.get('package')
                    if pkg:
                        packages.append(pkg)
                for name in z.namelist():
                    if any(name.startswith(f'jni/{abi}/') for abi in ABIS) and name.endswith('.so'):
                        so_bytes = z.read(name)
                        rel_lib = 'lib/' + name[4:]
                        native_files[rel_lib] = so_bytes
                        if rel_lib.endswith('/libc++_shared.so'):
                            abi_part = rel_lib.split('/')[1]
                            cpp_candidates[abi_part].append((f"aar:{item['name']}", so_bytes))
                    if (name.startswith('res/') or name.startswith('assets/')) and not name.endswith('/'):
                        target = (unpack / name).resolve()
                        if not target.is_relative_to(unpack.resolve()):
                            raise RuntimeError('Invalid AAR resource path')
                        target.parent.mkdir(parents=True, exist_ok=True)
                        target.write_bytes(z.read(name))
                if 'proguard.txt' in z.namelist():
                    pg = unpack / 'proguard.txt'
                    pg.write_bytes(z.read('proguard.txt'))
                    dep_proguard_files.append(pg)
                if (unpack / 'res').exists() and any(p.is_file() for p in (unpack / 'res').rglob('*')):
                    resource_dirs.append(unpack / 'res')
                if (unpack / 'assets').exists() and any(p.is_file() for p in (unpack / 'assets').rglob('*')):
                    aar_asset_dirs.append(unpack / 'assets')
        else:
            if item.get('compiler_plugin'):
                compiler_plugins.append(jar)
            if item.get('java_classes', True):
                dependencies.append(jar)
            if item['name'] == 'OkHttp':
                # Legacy OkHttp 4 JAR stores publicsuffixes.gz in classpath; OkHttp 5 AAR ships assets/PublicSuffixDatabase.list.
                suffix_list = 'okhttp3/internal/publicsuffix/publicsuffixes.gz'
                with zipfile.ZipFile(jar) as z:
                    if suffix_list in z.namelist():
                        java_resources[suffix_list] = z.read(suffix_list)
            if item['name'] in ('Kotlinx Coroutines Core', 'Kotlinx Coroutines Android'):
                with zipfile.ZipFile(jar) as z:
                    for name in z.namelist():
                        if name.startswith('META-INF/services/kotlinx.coroutines.'):
                            java_resources[name] = z.read(name)
            if item.get('native_members'):
                with zipfile.ZipFile(jar) as z:
                    for name in item['native_members']:
                        if not (name.startswith('lib/armeabi-v7a/') or name.startswith('lib/arm64-v8a/')) or not name.endswith('.so'):
                            raise RuntimeError('Unexpected native dependency member')
                        if any(name.startswith(f'lib/{abi}/') for abi in ABIS):
                            native_files[name] = z.read(name)

    catpaw_files, catpaw_assets = build_catpaw(module_dir=MODULE, abis=ABIS)
    native_files.update(catpaw_files)

    deadline_files = build_quickjs_deadline(module_dir=MODULE, abis=ABIS)
    native_files.update(deadline_files)
    rust_stream_files = build_rust_stream_core(abis=ABIS)
    native_files.update(rust_stream_files)

    bundle_cpython = os.environ.get('KINO_BUNDLE_CPYTHON', '1').strip().lower() not in ('0', 'false', 'no')
    if bundle_cpython:
        python_tv_libs, python_tv_assets = build_tv_python_runtime()
        native_files.update(python_tv_libs)
    else:
        python_tv_libs, python_tv_assets = {}, {}

    ndk_dir = toolchain()
    abi_triples = {
        'armeabi-v7a': 'arm-linux-androideabi',
        'arm64-v8a': 'aarch64-linux-android',
    }
    for abi in ABIS:
        cpp_key = f'lib/{abi}/libc++_shared.so'
        cpp_src = ndk_dir / 'sysroot/usr/lib' / abi_triples[abi] / 'libc++_shared.so'
        if cpp_src.is_file():
            cpp_candidates[abi].insert(0, (f'ndk:{ndk_dir.parent.parent.parent.name}', cpp_src.read_bytes()))
        if not cpp_candidates[abi]:
            raise RuntimeError(f'Missing libc++_shared.so candidate for {abi}: {cpp_src}')

        abi_prefix = f'lib/{abi}/'
        abi_blobs = {
            k[len(abi_prefix):]: v
            for k, v in native_files.items()
            if k.startswith(abi_prefix) and k.endswith('.so')
        }
        chosen_name = None
        chosen_bytes = None
        best_missing = None
        for cand_name, cand_bytes in cpp_candidates[abi]:
            missing = missing_libcpp_symbols(abi_blobs, cand_bytes)
            if not missing:
                chosen_name, chosen_bytes, best_missing = cand_name, cand_bytes, missing
                break
            total_miss = sum(len(v) for v in missing.values())
            if best_missing is None or total_miss < sum(len(v) for v in best_missing.values()):
                chosen_name, chosen_bytes, best_missing = cand_name, cand_bytes, missing

        if best_missing:
            summary = '; '.join(
                f'{so}({len(syms)} missing: {", ".join(syms[:3])})'
                for so, syms in best_missing.items()
            )
            raise RuntimeError(
                f'Unresolved libc++_shared.so symbols for {abi} (best={chosen_name}): {summary}'
            )
        native_files[cpp_key] = chosen_bytes
        print(f'Verified libc++_shared.so for {abi}: source={chosen_name}, missing=0')

    strip_candidates = sorted((ndk_dir / 'bin').glob('llvm-strip*'))
    if strip_candidates:
        strip_bin = strip_candidates[0]
        strip_dir = BUILD / 'stripped-so'
        strip_dir.mkdir(parents=True, exist_ok=True)
        before_bytes = 0
        after_bytes = 0
        catpaw_protected_so = ('libnode.so', 'libkino_node.so', 'libc++_shared.so', 'libkino_stream_core.so')
        for rel_name in list(native_files.keys()):
            if not rel_name.endswith('.so'):
                continue
            if rel_name.rsplit('/', 1)[-1] in catpaw_protected_so:
                continue
            raw_bytes = native_files[rel_name]
            before_bytes += len(raw_bytes)
            tmp_so = strip_dir / rel_name.replace('/', '_')
            tmp_so.write_bytes(raw_bytes)
            res = subprocess.run([str(strip_bin), '--strip-unneeded', str(tmp_so)], capture_output=True)
            if res.returncode == 0:
                stripped = tmp_so.read_bytes()
                native_files[rel_name] = stripped
                after_bytes += len(stripped)
            else:
                after_bytes += len(raw_bytes)
        print(f'Stripped native .so: {before_bytes // 1024} KB -> {after_bytes // 1024} KB (saved {(before_bytes - after_bytes) // 1024} KB)')

    first_party_arm64_prefixes = (
        'lib/arm64-v8a/libkino_',
        'lib/arm64-v8a/libquickjs_deadline.so',
        'lib/arm64-v8a/libcatpaw',
        'lib/arm64-v8a/libffmpegJNI.so',
    )
    arm64_aligned = 0
    arm64_unaligned = []
    for rel_name, so_bytes in sorted(native_files.items()):
        if not (rel_name.startswith('lib/arm64-v8a/') and rel_name.endswith('.so')):
            continue
        info = inspect_elf(so_bytes)
        if info.get('compatible_16kb'):
            arm64_aligned += 1
        else:
            arm64_unaligned.append(rel_name)
            if rel_name.startswith(first_party_arm64_prefixes):
                raise RuntimeError(f'First-party arm64-v8a library is not 16KB page aligned: {rel_name} ({info})')
    print(f'16KB ELF alignment audit (arm64-v8a): {arm64_aligned} aligned, {len(arm64_unaligned)} third-party unaligned')
    for rel_name in arm64_unaligned:
        print(f'  [WARN 16KB] third-party unaligned .so: {rel_name}')

    catpaw_tv_assets = assets_for_package(catpaw_assets, native_files, BUILD / 'catpaw/assets-tv')

    ui_spec_assets = BUILD / 'ui-spec-assets'
    badge_rules_src = ROOT / 'shared/ui-spec/badge-rules.json'
    if badge_rules_src.exists():
        (ui_spec_assets / 'ui-spec').mkdir(parents=True, exist_ok=True)
        (ui_spec_assets / 'ui-spec/badge-rules.json').write_bytes(badge_rules_src.read_bytes())
    notices_src = ROOT / 'THIRD_PARTY_NOTICES.md'
    if notices_src.exists():
        ui_spec_assets.mkdir(parents=True, exist_ok=True)
        (ui_spec_assets / 'THIRD_PARTY_NOTICES.md').write_bytes(notices_src.read_bytes())
    ui_spec_asset_args = ['-A', ui_spec_assets] if ui_spec_assets.exists() and any(ui_spec_assets.iterdir()) else []

    for p in (exe(JDK / 'bin', 'java'), exe(SDK, 'aapt2'), android_jar):
        if not p.exists():
            raise RuntimeError(f'Required existing tool missing: {p}')

    for folder in (BUILD, BUILD / 'classes', BUILD / 'dex', DIST):
        folder.mkdir(parents=True, exist_ok=True)
    boundary = BUILD.resolve()
    for folder, pattern in ((BUILD / 'classes', '*.class'), (BUILD / 'dex', '*.dex')):
        for old in folder.rglob(pattern):
            if not old.resolve().is_relative_to(boundary):
                raise RuntimeError('Generated output leaves build directory')
            old.unlink()

    manifest_root = ET.parse(SRC / 'AndroidManifest.xml').getroot()
    manifest_version = manifest_root.get('{http://schemas.android.com/apk/res/android}versionName')
    manifest_version_code = int(manifest_root.get('{http://schemas.android.com/apk/res/android}versionCode', '0'))
    edition_versions_file = MODULE / 'edition-versions.json'
    edition_versions = json.loads(edition_versions_file.read_text(encoding='utf-8')) if edition_versions_file.exists() else {}
    tv_meta = edition_versions.get('android-tv', {})
    version = tv_meta.get('versionName', manifest_version)
    version_code = int(tv_meta.get('versionCode', manifest_version_code))

    tv_manifest = BUILD / 'AndroidManifest.tv.xml'
    tv_xml = (SRC / 'AndroidManifest.xml').read_text(encoding='utf-8')
    tv_xml = re.sub(r'android:versionCode="[^"]+"', f'android:versionCode="{version_code}"', tv_xml)
    tv_xml = re.sub(r'android:versionName="[^"]+"', f'android:versionName="{version}"', tv_xml)
    tv_manifest.write_text(tv_xml, encoding='utf-8')

    run(exe(SDK, 'aapt2'), 'compile', '--dir', SRC / 'res', '-o', BUILD / 'resources.zip')
    overlays = []
    for i, folder in enumerate(resource_dirs):
        resource = BUILD / f'dep-res-{i}.zip'
        run(exe(SDK, 'aapt2'), 'compile', '--dir', folder, '-o', resource)
        overlays += ['-R', resource]

    generated = BUILD / 'generated'
    generated.mkdir(exist_ok=True)
    for old in generated.rglob('*.java'):
        old.unlink()
    extra = ['--extra-packages', ':'.join(sorted(set(packages)))] if packages else []

    run(
        exe(SDK, 'aapt2'), 'link',
        '-o', BUILD / 'resources.apk',
        '--manifest', tv_manifest,
        '--rename-manifest-package', 'com.poixtig.kino',
        '--custom-package', 'com.poixtig.kino',
        '-I', android_jar,
        '-A', SRC / 'assets',
        '-A', catpaw_tv_assets,
        '-A', python_tv_assets,
        *ui_spec_asset_args,
        *[arg for d in aar_asset_dirs for arg in ('-A', d)],
        '--java', generated,
        '--proguard', BUILD / 'aapt-proguard.pro',
        '--auto-add-overlay',
        *extra,
        *overlays,
        '-R', BUILD / 'resources.zip',
    )

    java_sources = sorted(generated.rglob('*.java'))
    kotlin_sources = (
        (sorted((SRC / 'kotlin').rglob('*.kt')) if (SRC / 'kotlin').exists() else [])
        + (sorted((ROOT / 'shared/kotlin').rglob('*.kt')) if (ROOT / 'shared/kotlin').exists() else [])
    )
    base_cp = os.pathsep.join(str(p) for p in [android_jar, *dependencies])
    if kotlin_sources:
        import shutil as _shutil
        kotlinc = os.environ.get('KOTLINC') or _shutil.which('kotlinc')
        if not kotlinc:
            raise RuntimeError('kotlinc not found; set KOTLINC or install Kotlin compiler')
        kt_argfile = BUILD / 'kotlinc-sources.txt'
        kt_inputs = [*kotlin_sources, *java_sources]
        kt_argfile.write_text('\n'.join('"' + str(p).replace('\\', '/') + '"' for p in kt_inputs) + '\n', encoding='utf-8')
        run(
            kotlinc,
            f"-J-Xmx{os.environ.get('KOTLINC_XMX', '3g')}",
            '-jvm-target', '11',
            '-no-stdlib',
            '-no-reflect',
            *[f'-Xplugin={p}' for p in compiler_plugins],
            *(
                ['-P', f'plugin:androidx.compose.compiler.plugins.kotlin:stabilityConfigurationPath={MODULE / "compose-stability.conf"}']
                if (MODULE / 'compose-stability.conf').is_file()
                else []
            ),
            '-classpath', base_cp,
            '-d', BUILD / 'classes',
            '@' + str(kt_argfile),
        )
    argfile = BUILD / 'javac-sources.txt'
    argfile.write_text('\n'.join('"' + str(p).replace('\\', '/') + '"' for p in java_sources) + '\n', encoding='utf-8')
    run(
        exe(JDK / 'bin', 'javac'),
        '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
        '-classpath', os.pathsep.join(str(p) for p in [BUILD / 'classes', android_jar, *dependencies]),
        '-d', BUILD / 'classes',
        '@' + str(argfile),
    )

    # Verify critical runtime classes required by AndroidX RecyclerView 1.4.0 & Core 1.13.1
    required_runtime_classes = {
        'androidx/core/view/DifferentialMotionFlingTarget.class',
        'androidx/core/view/DifferentialMotionFlingController.class',
        'androidx/recyclerview/widget/RecyclerView.class',
        'androidx/collection/LongSparseArray.class',
        'androidx/interpolator/view/animation/FastOutSlowInInterpolator.class',
    }
    found_runtime_classes = set()
    for dep_jar in dependencies:
        with zipfile.ZipFile(dep_jar) as dz:
            for member in dz.namelist():
                if member in required_runtime_classes:
                    found_runtime_classes.add(member)
    missing_runtime_classes = sorted(required_runtime_classes - found_runtime_classes)
    if missing_runtime_classes:
        raise RuntimeError(f'Missing critical runtime classes in dependencies: {missing_runtime_classes}')

    with zipfile.ZipFile(BUILD / 'classes.jar', 'w', zipfile.ZIP_DEFLATED) as z:
        for p in (BUILD / 'classes').rglob('*.class'):
            z.write(p, p.relative_to(BUILD / 'classes').as_posix())

    pg_confs = [BUILD / 'aapt-proguard.pro', MODULE / 'proguard-rules.pro', *dep_proguard_files]
    pg_args = []
    for cfg in pg_confs:
        if cfg.is_file():
            pg_args += ['--pg-conf', cfg]
    run(
        exe(JDK / 'bin', 'java'),
        '-Xmx2g',
        '-cp', SDK / 'lib/d8.jar', 'com.android.tools.r8.R8',
        '--release', '--min-api', '23',
        '--lib', android_jar,
        *pg_args,
        '--output', BUILD / 'dex',
        BUILD / 'classes.jar', *dependencies,
    )

    key = resolve_signing_key(MODULE)
    release_mode = os.environ.get('KINO_RELEASE', '') == '1'
    expected_signer = (
        os.environ.get('KINO_EXPECTED_SIGNER_SHA256', '').strip()
        or (RELEASE_SIGNER_SHA256 if release_mode else '')
    ).lower()
    if release_mode and not expected_signer:
        raise RuntimeError('Release build requires a non-empty expected signer SHA-256 digest')

    git_commit = ''
    git_dirty = False
    if (ROOT / '.git').exists():
        try:
            git_commit = subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
            git_dirty = bool(subprocess.run(['git', 'status', '--porcelain'], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip())
        except Exception:
            pass

    abi_artifacts = {}
    primary_apk = None
    primary_digest = ''
    primary_signer = ''

    for target_abi in ABIS:
        unsigned_apk = BUILD / f'unsigned-{target_abi}.apk'
        aligned_apk = BUILD / f'aligned-{target_abi}.apk'
        abi_prefix = f'lib/{target_abi}/'
        with zipfile.ZipFile(BUILD / 'resources.apk') as source, zipfile.ZipFile(unsigned_apk, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as dest:
            for entry in source.infolist():
                dest.writestr(entry, source.read(entry.filename))
            for dex in (BUILD / 'dex').glob('*.dex'):
                dest.write(dex, dex.name)
            for name, data in java_resources.items():
                dest.writestr(name, data)
            for name, data in native_files.items():
                if name.startswith('lib/') and not name.startswith(abi_prefix):
                    continue
                dest.writestr(name, data)

        run(exe(SDK, 'zipalign'), '-f', '4', unsigned_apk, aligned_apk)

        apk = DIST / package_name(version, 'tv', target_abi)
        key_alias = os.environ.get('KINO_KEY_ALIAS', '').strip()
        sign_cmd = [
            exe(JDK / 'bin', 'java'), '-jar', SDK / 'lib/apksigner.jar', 'sign',
            '--ks', key,
        ]
        if key_alias:
            sign_cmd += ['--ks-key-alias', key_alias]
        sign_cmd += ['--ks-pass', 'env:KINO_KEY_PASSWORD', '--out', apk, aligned_apk]
        run(*sign_cmd)
        signature = run(exe(JDK / 'bin', 'java'), '-jar', SDK / 'lib/apksigner.jar', 'verify', '--verbose', '--print-certs', apk, capture=True)
        cert_match = re.search(r'certificate SHA-256 digest:\s*([0-9a-fA-F]{64})', signature)
        signer_sha256 = cert_match.group(1).lower() if cert_match else ''
        if expected_signer and signer_sha256 != expected_signer:
            raise RuntimeError(f'APK signer certificate mismatch ({target_abi}): got {signer_sha256}, expected {expected_signer}')

        run(exe(SDK, 'zipalign'), '-c', '4', apk, capture=True)
        badging = run(exe(SDK, 'aapt'), 'dump', 'badging', apk, capture=True)
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        (DIST / (apk.name + '.sha256')).write_text(digest + '  ' + apk.name + '\n', encoding='ascii')

        abi_artifacts[target_abi] = {
            'apk': apk.name,
            'sha256': digest,
            'bytes': apk.stat().st_size,
        }
        if target_abi == 'armeabi-v7a':
            primary_apk = apk
            primary_digest = digest
            primary_signer = signer_sha256
            compatibility_alias(apk, version, 'tv')
            (BUILD / 'apk-signature.txt').write_text(signature, encoding='utf-8')
            (BUILD / 'apk-badging.txt').write_text(badging, encoding='utf-8')

    result = {
        'edition': 'tv',
        'module': 'android-tv',
        'apk': primary_apk.name,
        'sha256': primary_digest,
        'bytes': primary_apk.stat().st_size,
        'abis': abi_artifacts,
        'signature_verified': True,
        'signer_sha256': primary_signer,
        'zipalign_verified': True,
        'package': 'com.poixtig.kino',
        'version': version,
        'version_code': version_code,
        'git_commit': git_commit,
        'git_dirty': git_dirty,
        'min_sdk': 23,
        'target_sdk': 35,
        'device_install_tested': False,
        'device_playback_tested': False,
        'signing': 'release-verified signing key' if expected_signer else 'independent local development key; not a store release',
    }
    (BUILD / 'build-validation.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
    print(json.dumps(result, indent=2))
    return result


if __name__ == '__main__':
    main()
