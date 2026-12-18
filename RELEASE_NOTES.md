## Kino v0.1.61 (Build 170)

### 修复蓝光原盘多轨起播死锁与自动降级未生效问题
- **修复 `StuckPlayerException` 误杀导致 `lvl=0` 死循环**：修正 `MoviePlayer` 中 `isIsoStuck` 判定逻辑（Media3 `StuckPlayerException` 继承自 `IllegalStateException`，此前被 `!(errCause instanceof IllegalStateException)` 误排除），确保 `code=1004` 起播卡死时可靠触发 ISO 音轨精简降级（`lvl 0 → 2 → 3`）。
- **补齐 `BluRayTsPayloadReaderFactory` 在 `lvl=2` 的 DTS-HD 过滤与 `lvl=3` PGS 保护**：在 `lvl=2` 时同时跳过 `0x80` LPCM、`0x83` TrueHD、`0x84` E-AC-3 与 `0x85/0x86` DTS-HD，确保多无损轨原盘优先命中 `0x81` AC-3 兼容起播；`lvl=3` 应急模式保留 1 条主音轨并收紧 PGS 字幕上限至 2 条，避免 32 位 128 MiB 缓冲池被大量无损轨与 PGS 队列撑满卡死。
- **打通 8 秒 `IsoStartupTimeout` 主动降级与稳定缓存 Key**：`KinoIsoEngine` 在确认网速充足但 8 秒未出首帧时主动回调 `MoviePlayer` 触发降级；`ISO_URL_FALLBACK_LEVELS` 新增归一化网盘 Key 与原盘体积/时长签名，确保外层重试或短时间内重开同一原盘稳定复用已验证的降级等级。
