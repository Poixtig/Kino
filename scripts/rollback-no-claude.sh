#!/bin/sh
# 一键回滚 Kino 的 Anthropic/Claude Soft Mode 防护配置（不影响 GPL-3.0-only LICENSE、NOTICE、Cargo.toml 及业务代码）。
# 用法：
#   sh scripts/rollback-no-claude.sh --dry-run   # 预览将被移除的文件
#   sh scripts/rollback-no-claude.sh             # 执行回滚
set -eu

DRY_RUN=0
if [ "${1:-}" = "--dry-run" ]; then
  DRY_RUN=1
fi

REPO_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$REPO_ROOT"

remove_file() {
  target="$1"
  if [ -e "$target" ]; then
    if [ "$DRY_RUN" -eq 1 ]; then
      echo "[dry-run] remove $target"
    else
      rm -f -- "$target"
      echo "[removed] $target"
    fi
  fi
}

remove_file ".claudeignore"
remove_file "CLAUDE.md"
remove_file "CONTRIBUTING.md"
remove_file ".claude/settings.json"
remove_file "scripts/rollback-no-claude.sh"

if [ "$DRY_RUN" -eq 0 ]; then
  rmdir ".claude" 2>/dev/null || true
  echo "[done] Rollback complete. Original LICENSE (GPL-3.0-only), NOTICE, and Cargo.toml were never modified."
fi
