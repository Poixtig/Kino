## v0.1.15 (versionCode 124)
- **修复 60GB 原盘 ISO 播放闪退**：修复 `TvExoLoadControl.allocatedBytes()` 在 ExoPlayer 异常停止后调用 Media3 `DefaultLoadControl.getTotalBufferBytesAllocated()` 触发空指针闪退的问题，改为直接持有底层 `DefaultAllocator` 实例并在 `MoviePlayer.onPlayerError` 诊断日志处增加异常隔离保护。
- **超大蓝光原盘 ISO 流畅度深度优化**：将 `KinoIsoEngine` 并发切片从 `1 MiB × 6` 升级为渐进式 `2 MiB × 6`（12 MiB 复用预读池，HTTP 206 请求频率减半），新增 3.5 秒队头阻塞推测对冲重试（Hedged Retry）与 `6s/9s` 快速超时策略，并将 ISO 重缓冲恢复门槛提升至 `8 秒`，大幅缓解 50–90 GiB 高码率原盘反复卡顿。
- **崩溃日志与运行日志全面接入全局手机伴侣**：设置页点击「运行日志」或「崩溃日志」统一弹出全局手机伴侣二维码并自动同步至「工具 · 脱敏日志」页；手机端已打开伴侣页时无需重扫即可自动切换并刷新日志，直接一键复制或下载 `.txt`。
