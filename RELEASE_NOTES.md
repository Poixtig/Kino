## Kino TV v0.1.21 (`versionCode: 130`)

三阶段优化收口版本，聚焦开源许可合规闭环、自动化回归门禁固化与项目文档同步。

### 开源合规与文档同步
- **全量 Kotlin 模块 GPL-3.0-only SPDX 合规**：为全部剩余 41 个 Kotlin 源文件补齐 `SPDX-License-Identifier: GPL-3.0-only` 文件头，实现 51/51 Kotlin 模块 100% 合规。
- **文档与版权声明对齐**：更新 `README.md`（同步 Kotlin 2.5.0、双 ABI 构建、伴侣端安全加固、网盘并发加速与 IPTV 1080i 抗撕裂特性）与 `NOTICE`（保留上游 Marco Movie GPL-3.0-only 版权声明并补充 Kino 衍生说明）。

### CI 质量门禁与自动化回归加固
- **静态门禁新增永久守卫（`scripts/kino_ci_gate.py`）**：
  - 强制校验 `android-tv/src/main/kotlin/**/*.kt` 全量携带 `SPDX-License-Identifier: GPL-3.0-only`。
  - 强制校验 `AndroidManifest.xml` 与 `android-tv/edition-versions.json` 的 `versionCode` / `versionName` 严格一致，杜绝版本号漂移。
- **自动化回归全量接入 CI（`.github/workflows/build-kino-tv.yml`）**：
  - 修复并接入 `run_secure_storage_checks.py`（47 项安全存储与 `CloudSyncDialog` 线程安全校验）。
  - 新增并接入 `run_kino_regression_checks.py`（14 项核心回归校验，覆盖 ExoPlayer 长播防死锁、MPV 异步切集、IPTV 1080i 开关与配置注册表同步、32 位线程池隔离、8 秒预取超时、ISO 8 MiB 防 OOM、已移除引擎拦截及字幕多编码 JVM 行为测试）。
  - 在 APK 构建后自动执行 `run_api23_callback_checks.py` 全量字节码 API 23 兼容校验。

### 安装说明
- **32 位设备（推荐小米电视 S Pro Mini LED 等 32 位系统电视）**：下载 `Kino-v0.1.21-armeabi-v7a-tv.apk`
- **64 位设备（Android TV 64 位盒子/电视）**：下载 `Kino-v0.1.21-arm64-v8a-tv.apk`
