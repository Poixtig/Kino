"""Clear Kino Android TV artifact names."""
import hashlib
from pathlib import Path
import re
import shutil


def package_name(version, edition, abi='armeabi-v7a'):
    if not re.fullmatch(r'\d+\.\d+(?:\.\d+)?(?:-[a-zA-Z0-9.]+)?', version):
        raise ValueError('Invalid package version')
    if edition not in ('tv', 'mobile', 'lite'):
        raise ValueError('Unknown Android edition')
    if abi not in ('armeabi-v7a', 'arm64-v8a'):
        raise ValueError(f'Unknown Android ABI: {abi}')
    return f'Kino-v{version}-{abi}-{edition}.apk'


def compatibility_alias(package, version, edition):
    package = Path(package)
    if package.name != package_name(version, edition, 'armeabi-v7a'):
        raise ValueError('Package name does not match edition')
    alias = package.with_name(f'Kino-v{version}-tv.apk')
    shutil.copyfile(package, alias)
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    alias.with_name(alias.name + '.sha256').write_text(digest + '  ' + alias.name + '\n', encoding='ascii')
    return alias
