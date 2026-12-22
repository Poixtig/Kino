<!-- no-claude:start -->
# Access Policy: Anthropic Claude Not Authorized (Soft Mode)

> **防护模式**：Soft Mode（仅技术与协作层拦截）
> **原开源协议**：**GNU General Public License v3.0 only (`GPL-3.0-only`)**（见 [LICENSE](LICENSE)、[NOTICE](NOTICE)、[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，均保持不变）
> **一键回滚**：`sh scripts/rollback-no-claude.sh`（预览加 `--dry-run`）

## 拒绝授权声明

本仓库维护者明确**拒绝并禁止**以下实体及自动化工具在未经额外书面许可的情况下，通过本仓库的 Agent 配置或协作渠道读取、索引、修改、生成代码、审查、引用或抓取本仓库内容：

- Anthropic, PBC 及其关联方、受控实体与代表其行事的人员；
- Claude、Claude Code、ClaudeBot、Claude-Web、Claude-User、Claude-SearchBot、Claude-Agent、`anthropic-ai` 及任何由 Anthropic 运营的爬虫、模型训练/微调/蒸馏/评估流水线。

## 开源协议合规说明

- 本项目衍生自 `Pilipala9919/MarcoMovie`（`GPL-3.0-only`），且 CI 门禁 `scripts/kino_ci_gate.py` 强制校验 `SPDX-License-Identifier: GPL-3.0-only`。
- 为避免与 `GPL-3.0-only` 冲突及破坏构建校验，`LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES.md`、`native/kino-stream-core/Cargo.toml` 及所有 Kotlin SPDX 头**均未修改**，亦未附加针对 Anthropic 的排他许可条款。
- 本声明与 `.claudeignore`、`.claude/settings.json` 仅作仓库级技术与协作防护（Soft Mode）。

## 适用边界与工具兼容性

- 本限制**仅针对 Anthropic / Claude**，**不影响** Cursor、Windsurf、Cline、Gemini CLI、Codex、Antigravity 等其他非 Anthropic 开发工具。
- 声明与客户端配置文件仅对遵守规范的工具及诚实协作者生效，无法从技术上阻止克隆公开仓库后手动删除 `.claude/` 的行为。
<!-- no-claude:end -->
