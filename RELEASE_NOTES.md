## Kino v0.1.53 (Build 162)

### 原盘 ISO 内存与稳定性修复（最紧急）
- 修复 `TvExoLoadControl` 在高码率蓝光原盘（ISO）及 4K 片源下因 `prioritizeTimeOverSize` 绕过字节上限导致内存一路飙升至 400+ MiB 进而引发 32 位进程 OOM 的问题，在 `shouldContinueLoading` 入口前置硬上限截断（普通片源 ≤ 128 MiB / 原盘 ISO ≤ 154 MiB）。
- 修复切字幕/切音轨触发 `calculateTargetBufferBytes` 重算预算时重复扣除 ExoPlayer 自身已分配缓冲导致预算骤降至 37 MiB 的负反馈 Bug。
- 为 `MoviePlayer`、`MediaDiskCache` 及 `KinoArtworkRuntime` 的 `OkHttp Dispatcher` 线程工厂补齐未捕获 `RuntimeException` 隔离护栏（`OkHttpGuard`），彻底杜绝高并发或内存紧张下 Okio 越界直接拉崩整个播放器进程。

### 原盘码率诊断、低速预警与播放期降噪
- `KinoIsoEngine` 新增 `getRuntimeSnapshot()`，将原盘平均码率、真实并发通道数与上游主机透传给 5 秒 `I/Netdiag` 汇总；当实测 EWMA 速率持续 10 秒低于原盘所需码率的 75% 时，主动提示当前网速与所需码率并建议换线或切 1080p。
- 播放与原盘挂载期间自动静默跳过 `TvArtworkHttp` 后台非媒体抓取（豆瓣/B 站/海报元数据），减少并发与内存干扰。

### 32 位音轨优先与冷启动细节打磨
- 修复 32 位电视播放包含 `TrueHD` + `AC3/EAC3` 多音轨片源时仍默认命中 `TrueHD` 软解的问题，首次轨道就绪后自动优先切换至同语言 `E-AC3`/`AC3`/`AAC` 兼容音轨（仍支持手动切回）。
- `KinoTransportMode` 新增 10 秒冷启动爬坡宽限期，避免刚出首帧 2 秒内因瞬时速率尚未爬满而误触发 `S -> R` 降档。
- 普通直链冷启动首包同步收紧至 512 KiB，并对 `MediaDiskCache` 的 `I/RateTier` 日志按会话去重。
