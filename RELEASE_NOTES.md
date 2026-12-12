# Kino v0.0.15（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 F 第一阶段（Phase F1）**，将 6 个视觉与元数据子系统的 9 个分散 Java 线程池统一收敛至 Kotlin 协程运行时 `KinoArtworkRuntime.kt`，打通 ClearLogo 内存缓存与 `KinoMemoryGuardian` 低内存联动，并加固 CI 构建依赖下载重试机制。

## 本次更新内容
- **TV 视觉与元数据协程统一调度（`KinoArtworkRuntime.kt`）**：
  - 将 `TvArtworkHttp`、`TvClearLogoResolver`（3 池）、`TvEpisodeFocusCard`（2 池）、`TvEpisodeStillFrame`、`TvSeekFramePreview`（原常驻单线程池）及 `DoubanScoreRepository`（2 池）共 **9 个分散线程池**收敛至共享自动回收后台池与隔离的 `limitedParallelism` 协程通道，显著降低 32 位 Android TV 设备的原生线程栈开销与快速遥控器翻页时的并发解码抖动。
- **ClearLogo 缓存接入内存守护（`KinoMemoryGuardian.kt`）**：
  - 将 `TvClearLogoResolver` 的 `LOGO_BITMAP_CACHE` 注册至 `KinoArtworkRuntime` 内存回调，在系统内存告警或重度播放前自动裁剪/释放图片缓存，降低 OOM 风险。
- **CI 构建稳定性加固（`scripts/build_android_tv.py`）**：
  - 为 Maven 依赖拉取增加 4 次指数退避重试与 `.tmp` 校验后原子落盘，消除偶发网络抖动导致的构建中断。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.15-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.15-armeabi-v7a-tv.apk.sha256`
