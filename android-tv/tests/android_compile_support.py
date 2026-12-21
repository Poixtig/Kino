"""Shared pure-JVM JDK path resolution for Kino Android TV offline checks."""

from pathlib import Path
import os

ROOT = Path(__file__).resolve().parents[2]
SUFFIX = ".exe" if os.name == "nt" else ""


def resolve_jdk_bin() -> Path:
    jdk_home = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")
    if not jdk_home:
        raise RuntimeError("Set MARCOMOVIE_JDK or JAVA_HOME to JDK 17 before running Android checks")
    return Path(jdk_home) / "bin"
