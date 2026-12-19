## Kino v0.1.69 (Build 178)

### 播放流畅度与蓝光 ISO 核心优化
- **32 位高码率蓝光 ISO 防卡顿**：32 位设备高码率 ISO 改用 `1 MiB × 12 并发`（在途内存由 16 MiB 降至 12 MiB，同时突破夸克单连接限速）；按分片大小动态放宽投机重发阈值（`1 MiB -> 2.5s`、`2 MiB -> 4.0s`），消除低单路速率下的无效重复拉流，并收紧 32 位空闲缓冲池上限。
- **无 `EP_map` 原盘拖进度条提速**：直连模式非 0 偏移请求改用 256 KiB 懒升级单流探测，避免 ExoPlayer 二分定位关键帧时每次都拉起多路并行预取，大幅降低拖动等待时间。
- **区分拖动进度条与真实卡顿**：通过 `DISCONTINUITY_REASON_SEEK` 识别用户拖动进度条引发的缓冲，不再误计入 `Rebuffer` 次数或误触发 `AdaptiveRebuffer` 拉长缓冲垫；切集/切源时完整复位全部重缓冲与 Seek 遥测状态机。
- **蓝光 ISO Pre-PMT 快速降级**：新增 10 秒（活跃流 ≥128 KB/s）与 20 秒二次兜底 Pre-PMT 快速失败看门狗，主动中止旧 ISO 会话并切换至兼容内核，避免 180 秒黑屏超时。

### Rust 流引擎与传输稳定性修复
- **修复 32 位 `armeabi-v7a` 4 GiB 整数截断**：修正 `fetcher.rs` 中先强转 32 位 `usize` 再取最小值的截断隐患，杜绝 4 GiB 以上电影在边界处的零进度死循环或首包跳过。
- **背压限流与毫秒级取消传播**：新增 `reserve_owned()` 背压控制，避免满缓冲 `loadPaused=true` 期间提前刷空上游连接触发 EOF；首包 `.send()` 接入 `cancel_rx`，切集/拖动时立即释放上游连接；开启 `tcp_nodelay` 与 30s `tcp_keepalive`，读取超时统一提升至 30 秒，分片重试升级为 4 次指数退避并覆盖 `401/403/404/410` 直链失效刷新。
- **防 Native Panic 与遥测完善**：移除 `reqwest` 客户端初始化与 HTTP 响应构建中的 `.unwrap()` / `.expect()`，校验 `total_len == 0` 与 `Content-Type`；修复 `speed=0KB/s` 与 `bitrate=0Kbps` 统计缺失并在 5 秒诊断周期自动补推。

### 深度模块化拆分与安全加固（Phase 4A–4D）
- **核心类解耦（共拆出 7 个独立 Kotlin 模块，精简 2,214 行 Java 代码）**：
  - `MoviePlayer` / `PlaybackController` → `KinoBluRaySeekSupport`、`KinoMediaCodecFormatter`、`KinoPlaybackHelper`（修复 ISO LRU 非原子竞态与候选请求头空指针）；
  - `TvV17DetailScreen` → `KinoDetailCustomViews`（零分配评分渐变绘制、常量化字体、空安全演员列表）；
  - `HomeScreen` → `KinoHomeFocusNavigator`（去重焦点连线、消除 `!!` 强解包与空行越界风险）；
  - `Cms` → `KinoConfigUnwrapper`、`KinoCmsVideoParser`（Base64 解码 16 MiB 上限防 OOM、去回溯扫描防 ReDoS、XML 正则缓存限容 64）。
