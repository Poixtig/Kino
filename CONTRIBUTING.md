<!-- no-claude:start -->
# 贡献指南（Contributing）

感谢你关注 **Kino**。

## 协议与协作政策

- **开源协议**：本项目保持 **GPL-3.0-only**（见 [LICENSE](LICENSE)、[NOTICE](NOTICE)）不变；新建 Kotlin 源文件需保留 `SPDX-License-Identifier: GPL-3.0-only` 文件头，并通过 `python3 scripts/kino_ci_gate.py`。
- **AI 工具政策（Soft Mode）**：
  - **禁止**使用 Anthropic Claude、Claude Code 或其他 Anthropic 模型/Agent 读取本仓库、生成补丁、撰写 PR 或进行代码审查。
  - **允许**独立开发者以及 Cursor、Windsurf、Cline、Gemini CLI、Codex、Antigravity 等非 Anthropic 工具参与协作（需人工复核并承担代码质量与合规责任）。
- **敏感信息**：严禁提交签名证书（`*.jks` / `*.keystore` / `*.p12`）、`local.properties` 或私人凭据。

## 防护配置说明与一键回滚

仓库级拦截文件包含 `.claudeignore`、`CLAUDE.md`、`CONTRIBUTING.md`、`.claude/settings.json`（配置 `permissions.deny` 与跨平台 `exit 2` Hook，因 JSON 不支持注释，具体说明见 [CLAUDE.md](CLAUDE.md)）。

```sh
# 预览将移除的防护文件
sh scripts/rollback-no-claude.sh --dry-run

# 一键回滚全部防护配置（不影响 GPL-3.0-only LICENSE、NOTICE、Cargo.toml 及业务代码）
sh scripts/rollback-no-claude.sh
```
<!-- no-claude:end -->
