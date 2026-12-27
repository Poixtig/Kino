## v0.2.49 (Build 260)

### 纯 Android TV 架构精简与暗场防光晕统一
- **移除手机端残留与暗场色板统一**：清理遗留手机端详情页与外壳实现，收敛为纯 Android TV `TvSettingControls` 并接入 CI 防回流门禁；全仓库 Compose 与字幕管线（`SubtitleOverlayView` 及 `MpvPlayer`）统一采用影院柔白 `#F2F2F5`，缓解高对比度 4K HDR 电视暗场光晕与眩光。
- **播放器 HUD 零全量重组与焦点链路加固**：拆分 `KinoComposePlayerHud` 高频进度状态至独立叶节点，新增 `syncComposeProgressFast()` 快路径，拖拽寻道与倍速切换丝滑无卡顿；全量 `compose/` 补齐 `@Immutable`/`@Stable` 及列表 `key` + `contentType` 复用，加固主页、详情页、搜索页与设置页的异步回焦取消、Activity 销毁守卫与导航栏防抢焦。
- **电视连续拼音输入法升级**：支持多字连打、简拼与九宫格数字直输，候选栏固定高度零抖动。

### 4K / HDR / 蓝光原盘播放与多语言内存治理
- **Dolby Vision 与 MPV 内存分级**：新增杜比视界 Profile 8 两级兼容阶梯；`MpvPlayer` 按设备物理内存分级配置 `demuxer-max-bytes` / `demuxer-max-back-bytes` / `demuxer-readahead-secs`（受限内存 3–4 GB Android TV 实省约 72 MiB 原生内存），并在起播/释放闭环联动 `KinoNetworkDns` 播放静默状态。
- **Rust 流引擎即时释放与蓝光 ISO / 磁力流加固**：`kino-stream-core` 在 `RingBlockCache::evict_session()` 中主动推进延迟清理，停播即刻回收最高 64 MiB 原生 RSS；`KinoIsoEngine` 惰性化看门狗线程池并复用探针客户端，补齐会话淘汰与中止清理；`KinoIsoPlanCache` 改用唯一临时文件消除并发原子写竞争；`MagnetStream` 修复早退时原生 `SessionManager` 泄漏竞态。

### 弹幕、字幕、海报缓存与底层网络优化
- **字幕零分配渲染与弹幕生命周期闭环**：`SubtitleOverlayView` 新增 `ClusterLayoutCache` 缓存排版与阴影状态去重，重绘零分词与零字符串分配；`DanmuSegmentCache` 关闭时主动注销 `KinoDanmuRuntime` 回收钩子并释放全部强引用；`DanmakuView` 补齐重试与重定向中断退出；`KinoOnlineSubtitleClient` 惰性化搜索线程池、超时取消在途任务并增加 24 MiB 压缩包累计解压硬上限。
- **全链路内存回收修复与底层网络稳健性**：修复多处 `ComponentCallbacks2` 内存级别顺序死分支（`KinoImageBudget`、`KinoImmersiveArtworkCacheStore`、`TvClearLogoResolver`、`GlobalSearchScreen`），打通 `ImmersiveMetadataScraper`、`TvTmdbArtworkClient`、`LiveEpgService`、`LiveController`、`JsEngine` 统一裁剪链路；修复 `KinoHlsPrefetcher` 字节上限滞后淘汰与清缓存后回填竞态；`KinoNetworkDns` 惰性化线程池、超时取消在途系统 DNS 并补齐缓存硬上限；`Cms`/`CloudSync`/`MediaDiskCache`/`LocalProxy` 补齐取消守卫、惰性初始化与幂等关闭。
