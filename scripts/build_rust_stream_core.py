"""Build libkino_stream_core.so for Android TV ABIs via cargo-ndk (API 23 / 16KB page aligned)."""
from pathlib import Path
import os
import shutil
import subprocess

from native_elf import inspect_elf

ROOT = Path(__file__).resolve().parents[1]
CRATE_DIR = ROOT / 'native' / 'kino-stream-core'
ABI_MACHINES = {
    'armeabi-v7a': 40,
    'arm64-v8a': 183,
}


def build(output=None, abis=('armeabi-v7a', 'arm64-v8a')):
    """Compile native/kino-stream-core into lib/{abi}/libkino_stream_core.so bytes dict.

    Returns an empty dict if MARCOMOVIE_SKIP_RUST=1 or cargo/cargo-ndk is unavailable locally,
    allowing dual-engine builds to fall back cleanly to Java MediaDiskCache.
    """
    if os.environ.get('MARCOMOVIE_SKIP_RUST') == '1':
        print('Skipping Rust kino-stream-core (MARCOMOVIE_SKIP_RUST=1)')
        return {}
    if not (CRATE_DIR / 'Cargo.toml').is_file():
        return {}
    if not shutil.which('cargo') or not shutil.which('cargo-ndk'):
        if os.environ.get('GITHUB_ACTIONS') == 'true':
            raise RuntimeError('cargo and cargo-ndk are required in CI to build libkino_stream_core.so')
        print('Skipping Rust kino-stream-core (cargo-ndk not installed in local environment)')
        return {}

    out_dir = Path(output).resolve() if output is not None else (ROOT / 'android-tv/build/rust-stream-core').resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    env = os.environ.copy()
    page_flag = '-C link-arg=-Wl,-z,max-page-size=16384'
    for key in (
        'CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS',
        'CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS',
    ):
        existing = env.get(key, '').strip()
        if page_flag not in existing:
            env[key] = f'{existing} {page_flag}'.strip()

    cmd = ['cargo', 'ndk', '--platform', '23', '-o', str(out_dir)]
    for abi in abis:
        cmd.extend(['-t', abi])
    cmd.extend(['build', '--release'])

    subprocess.run(cmd, cwd=str(CRATE_DIR), env=env, check=True)

    native_files = {}
    for abi in abis:
        so_path = out_dir / abi / 'libkino_stream_core.so'
        if not so_path.is_file():
            raise RuntimeError(f'Missing built Rust library: {so_path}')
        data = so_path.read_bytes()
        info = inspect_elf(data)
        expected_machine = ABI_MACHINES.get(abi)
        if expected_machine is not None and info.get('machine') != expected_machine:
            raise RuntimeError(f'Unexpected ELF machine for {abi}: {info}')
        if abi == 'arm64-v8a' and not info.get('compatible_16kb'):
            raise RuntimeError(f'Rust library {abi} is not 16KB page aligned: {info}')
        native_files[f'lib/{abi}/libkino_stream_core.so'] = data
    return native_files
