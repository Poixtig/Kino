"""Clear Kino Android TV artifact names."""
import hashlib
from pathlib import Path
import re
import shutil


def package_name(version, edition):
    if not re.fullmatch(r'\d+\.\d+(?:\.\d+)?(?:-[a-zA-Z0-9.]+)?', version):
        raise ValueError('Invalid package version')
    if edition not in ('tv', 'mobile', 'lite'):
        raise ValueError('Unknown Android edition')
    return f'Kino-v{version}-armeabi-v7a-{edition}.apk'


def compatibility_alias(package, version, edition):
    package = Path(package)
    if package.name != package_name(version, edition):
        raise ValueError('Package name does not match edition')
    alias = package.with_name(f'Kino-v{version}-tv.apk')
    shutil.copyfile(package, alias)
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    alias.with_name(alias.name + '.sha256').write_text(digest + '  ' + alias.name + '\n', encoding='ascii')
    return alias
