## v0.0.92

- **消除蓝光 ISO 20–39 秒长卡顿与永久单线程降级**：将 `KinoIsoEngine` 并发 HTTP 206 拉流由 4 路 × 2 MiB 升级为 **6 路 × 1 MiB**（`maxRequestsPerHost=24`），收紧单分片网络超时（`connect=5s / read=8s / call=12s`）避免单路网盘限速拖垮整条流水线；当个别分片 3 次重试仍失败时仅对该分片做局部同步补拉，不再永久销毁 6 路并发降级为单线程。
- **彻底修复 `StuckPlayerException: Player stuck buffering and not loading for 4000 ms`**：放开 `TvExoLoadControl` 在高码率原盘缓冲达到 92% 时的启动/恢复条件（不再因 PGS 字幕或次音轨早期无 PTS 导致 `bufferedDurationUs == 0` 而死锁）；同时为 `MoviePlayer` 的 ISO 原盘异常增加 `StuckPlayer` 标准 TS 解复用自动回退与 `alloc/bufMs` 诊断输出，并将高码率起播缓冲微调至 `3500ms` 提升抗抖动能力。
