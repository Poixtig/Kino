## Kino v0.1.52 (Build 161)

### 网盘传输可观测性（P2-1）
- 新增 `KinoNetdiag` 统一 5 秒网盘诊断汇总（`I/Netdiag`），实时输出会话 ID、网盘源、传输模式（S/B/R）、码率、瞬时速率与 EWMA 平滑速率、缓冲时长、内存分配/上限、CDN 主机、分片与并发通道、TTFB、重试次数及磁盘缓存命中率，并保留 120 条环形缓冲区供诊断日志导出。
- 统一首帧里程碑日志 `I/PlaybackMetrics`（`firstByte` / `tracks` / `firstFrame`）及模式切换 `I/PlaybackRoute` 事件记录。

### 吞吐感知选路、重签联动与 DNS 竞速（P2-2）
- `KinoNetworkDns` 新鲜缓存 TTL 由 5 分钟收紧至 60 秒，新增多 IPv4 双路异步 TCP 竞速（2 秒超时优先提升最快边缘节点）与 10 分钟失败 IP 冷却，并在播放期间抑制非媒体后台域名 DNS 日志噪音。
- `NetdiskFastRace` 新增 EWMA 吞吐追踪与低速/频繁卡顿 5 分钟冷却降权，同时彻底移除 API 24+ 方法确保 Android 6.0 (API 23) 兼容。
- `MediaDiskCache` 重定向缓存 TTL 改为解析 CDN 链接 `Expires` / `exp` / `auth_key` / `x-oss-expires` 动态计算 `min(180s, 剩余有效期 - 30s)`，并与 `NetdiskResolveCache` 重签/失效事件联动清理旧重定向缓存。

### 播放设置项与文案对齐（P2-3）
- 播放设置新增「网盘传输模式」（自动自适应 / 稳健 6×512 KiB / 冲刺 8×1 MiB），直接控制 `KinoTransportMode` 状态机策略。
- 「网络缓冲」调整为 50 秒（默认）/ 100 秒 / 150 秒三档时间窗口，并在 128 MiB 硬内存上限内安全生效。

### 自动化回归保障（P2-4）
- 新增 `run_netdisk_transport_checks.py`（内置本地 Mock HTTP Range 限速服务器与 302 过期校验），全面覆盖冷启动 Range 上限、进度驱动看门狗、三模式状态机、缓存键归一化、`/kaiser` 脱壳隔离与设置同步，并接入 CI 自动门禁。
