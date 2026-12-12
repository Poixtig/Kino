# Kino v0.0.18（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 G 第一阶段（Phase G1）**，将 `ImmersivePoster.java` 与 `ImmersiveMetadataScraper.java` 依赖的 8 个独立后台线程池（原峰值上限 50 个原生线程）全部收敛至 `KinoArtworkRuntime.kt` 的共享 `Dispatchers.IO` 隔离协程通道。

## 本次更新内容
- **全屏海报与宽图探测 8 池协程化收口（`KinoArtworkRuntime.kt` + `ImmersivePoster.java`）**：
  - 移除 `HERO_POOL`、`HD_POOL`、`PREWARM_POOL`、`RACE_POOL`、`SUB_PROBE_POOL`、`RATING_POOL`、`CURATED_PORTRAIT_POOL` 与 `HERO_PHOTO_REVIEW_POOL` 共 **8 个独立 `ThreadPoolExecutor`** 及 `newBoundedBackgroundPool` 样板代码。
  - 统一接入基于 `Dispatchers.IO.limitedParallelism(...)` 的无死锁隔离协程通道（总并发上限收紧至 32 且复用全局 IO 池，空闲自动回收），`HERO_PHOTO_REVIEW` 升级为最新优先可取消协程任务，进一步降低 32 位 Android TV 的原生线程栈占用与首页/详情页切换时的 GC 抖动。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、海报氛围色、ClearLogo、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.18-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.18-armeabi-v7a-tv.apk.sha256`
