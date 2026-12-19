# Kino v0.1.67 (Build 176)

## 网盘播放与缓存稳定性修复
- **修复夸克直链误回退代理导致持续缓冲**：隔离 `MediaDiskCache.serveCold()` 上游探测与下游流式写出，直链成功返回 HTTP 206/200 后即锁定直链（`directVerified`），避免 ExoPlayer 正常关闭/Seek 连接时被误判为直链故障并永久退回慢速本地代理；同时补齐热缓存（已有 `meta.json`）场景下直链首次失败时的代理兜底。
- **修复缓冲期间网速显示 `0 KB/s` 与速率衰减**：`readQuarkRange()` 补齐 `recordUpstreamBytes(n)` 字节统计，`snapshotSessionDiag()` 主动刷新 `rateEstimator` 采样，避免切换读取路径后缓冲速度归零及诊断速率单调衰减。
- **网盘并发爬坡与即时释放**：`streamCloudParallelMiss()` 引入会话级阶梯并发爬坡（2 → 6 → 满载 8/12 路）并即时同步码率解析后的传输模式，既降低首片 TTFB 又避免 16 MiB 窗口锯齿降速；并行分片与预取连接绑定会话并在退出播放时立即取消。
- **避免后台预取与主路撞车**：`NetdiskAheadPrefetcher` 起始偏移延后 8 MiB 避开主路活跃窗口，`prefetchRange()` 代理回退时跳过并限制单次预取上限为 4 块（8 MiB）。

## 音轨与诊断日志优化
- **修复 32 位机智能选轨覆盖兼容音轨**：在 `SMART` 模式下保留 32 位设备已自动切换的兼容音轨，避免起播后 56ms 被二次切回无损音轨引发 3 秒级首帧卡顿。
- **优化原盘网速告警与切轨统计**：`isoUnderSpeed` 结合实时网速判定，实时速度达标时不再因冷启动 EWMA 偏低误报；ISO 切音轨触发的短暂 Seek 缓冲不再计入网络卡顿。
- **清理冗余与过期诊断日志**：每次播放开始清空上次 ISO 的 `lastPmtSummary`，非 ISO 影片不再输出残留 PMT；多分段 ISO 的 `RateTier` 日志按档位去重并调整为 `INFO` 级别。
