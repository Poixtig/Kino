# Kino v0.0.33（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 K 第三阶段（Phase K3）**，收口播放解析与原生销毁剩余线程池至 **Kotlinx Coroutines 1.11.0** 结构化协程调度器，并深度融入 **Media3 1.11.1** 与 **libmpv 1.1.0** 新一代播放内核特性。

## 本次更新内容
- **Kotlinx Coroutines 1.11.0 播放线程池彻底收口（`KinoPlaybackSession.kt`）**：
  - 基于 `Dispatchers.IO.limitedParallelism(...)` 新增 `resolveExecutor()`（6 并发）与 `serialNativeExecutor()`（严格单道串行）协程执行器，彻底移除 `PlaybackController.PLAYER_RESOLVE`（6 线程独立池）与 `MpvPlayer.MPV_DESTROY_POOL`（独立销毁线程），零空闲 OS 线程常驻开销。
- **Media3 1.11.1 新一代 TV 播放防卡死与防 ANR 调优（`KinoMedia3Tuning.kt` + `MoviePlayer.java`）**：
  - 接入 Media3 1.11.1 原生 **卡顿自检测机制**：`setStuckBufferingDetectionTimeoutMs`（缓冲停滞 30s 自动上报）、`setStuckPlayingDetectionTimeoutMs`（画面静默假死 18s 自动触发恢复/切核）、`setStuckPlayingNotEndingTimeoutMs`（片尾卡 99% 12s 自动解除），与现有 `KinoStallRecoveryPolicy` 无缝联动。
  - 启用 `setDetachSurfaceTimeoutMs(2000)` 与 `setReleaseTimeoutMs(1500)`，防止 32 位 Android TV 硬解驱动在切集/退出时阻塞主线程引发 ANR。
  - 启用 `setHandleAudioBecomingNoisy(true)`（蓝牙耳机/回音壁断开自动暂停）并对齐 10 秒遥控器快进/快退步进。
- **libmpv 1.1.0 + FFmpeg 流媒体断线重连与零拷贝直渲（`MpvPlayer.java`）**：
  - 启用 `stream-lavf-o=reconnect=1,reconnect_streamed=1,reconnect_delay_max=4`，弱网或 CDN 瞬断时自动续连不断播。
  - 启用 `vd-lavc-dr=yes`（FFmpeg 直接渲染减少内存拷贝）与 `demuxer-donate-buffer=yes`（动态共享前后缓存池，提升 32 位低内存设备高码率缓存利用率）。
- **零回归保障**：保持全部 Android TV D-Pad 导航、蓝光/DVD ISO 原盘直放、双内核自动切换、弹幕与字幕记忆、CatPaw Open 低内存优化及多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.33-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.33-armeabi-v7a-tv.apk.sha256`
