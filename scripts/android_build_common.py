"""Shared Android SDK/toolchain helpers for independent TV, Mobile, and Lite builds."""
from pathlib import Path
import os
import platform
import subprocess

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / 'dist'
JDK = Path(os.environ.get('KINO_JDK', os.environ.get('JAVA_HOME', 'missing-jdk')))
SDK = Path(os.environ.get('KINO_BUILD_TOOLS', 'missing-build-tools'))
ANDROID = Path(os.environ.get('KINO_ANDROID_JAR', str(ROOT / 'tools/android-35/android.jar')))
ENV = dict(os.environ, JAVA_HOME=str(JDK), PATH=str(JDK / 'bin') + os.pathsep + os.environ.get('PATH', ''))
# Development default only. A release key must supply its own password through
# KINO_KEY_PASSWORD; an externally provided value is never overridden.
ENV.setdefault('KINO_KEY_PASSWORD', 'android')

RELEASE_SIGNER_SHA256 = '2549f01e89c41201ea171847048228c6df79a7c57fff2ec9a439195c757a80de'


def exe(parent, name):
    return Path(parent) / (name + ('.exe' if os.name == 'nt' else ''))


def run(*args, capture=False):
    r = subprocess.run(
        [str(x) for x in args],
        cwd=ROOT,
        env=ENV,
        check=True,
        text=True,
        encoding='utf-8',
        errors='replace',
        stdout=subprocess.PIPE if capture else None,
        stderr=subprocess.STDOUT if capture else None,
    )
    return r.stdout if capture else None


def resolve_signing_key(module_dir: Path, fallback_dirs=(), auto_generate=True) -> Path:
    """Resolve signing key from KINO_SIGNING_KEY or the module's private keystore."""
    release_mode = os.environ.get('KINO_RELEASE', '') == '1' or 'KINO_SIGNING_KEY' in os.environ
    explicit = os.environ.get('KINO_SIGNING_KEY')
    if explicit:
        key = Path(explicit)
    else:
        key = Path(module_dir) / 'private/development.p12'
        if not key.exists():
            for fb in fallback_dirs:
                cand = Path(fb) / 'private/development.p12'
                if cand.exists():
                    key = cand
                    break
    key.parent.mkdir(parents=True, exist_ok=True)
    if not key.exists():
        if release_mode or not auto_generate:
            raise RuntimeError(f'Release/explicit signing key missing; refusing to auto-generate: {key}')
        run(
            exe(JDK / 'bin', 'keytool'),
            '-genkeypair',
            '-keystore', key,
            '-storetype', 'PKCS12',
            '-alias', (os.environ.get('KINO_KEY_ALIAS', '').strip() or 'kino'),
            '-storepass:env', 'KINO_KEY_PASSWORD',
            '-keypass:env', 'KINO_KEY_PASSWORD',
            '-keyalg', 'RSA',
            '-keysize', '2048',
            '-validity', '10000',
            '-dname', 'CN=Poixtig, OU=Kino Preview',
        )
    return key


def _ndk_ver_key(p: Path):
    parts = []
    for tok in p.name.split('.'):
        parts.append(int(tok) if tok.isdigit() else 0)
    return tuple(parts)


def toolchain():
    custom = os.environ.get('KINO_NDK_TOOLCHAIN')
    if custom:
        return Path(custom)
    # Prefer the newest installed NDK so libc++_shared.so satisfies C++20 symbols (e.g. libmpv).
    ndk = os.environ.get('ANDROID_NDK_LATEST_HOME') or os.environ.get('ANDROID_NDK_HOME')
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    choices = sorted((Path(sdk) / 'ndk').glob('*'), key=_ndk_ver_key) if sdk else []
    if choices:
        newest = str(choices[-1])
        if not ndk or _ndk_ver_key(Path(newest)) > _ndk_ver_key(Path(ndk)):
            ndk = newest
    if not ndk:
        raise RuntimeError('Native build requires an Android NDK toolchain')
    host = {'Windows': 'windows-x86_64', 'Darwin': 'darwin-x86_64', 'Linux': 'linux-x86_64'}[platform.system()]
    return Path(ndk) / 'toolchains/llvm/prebuilt' / host
