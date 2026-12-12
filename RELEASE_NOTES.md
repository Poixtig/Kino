# Kino v0.0.5（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**核心业务 Kotlin 协程化重构第二阶段（Phase B2）**，将播放器会话生命周期、串行化硬件解码器初始化、定时看门狗以及卡顿/分片重试策略收敛至结构化 Kotlin 协程模块。

## 本次更新内容
- **播放器会话协程调度（`KinoPlaybackSession.kt`）**：
  - 引入基于 `SupervisorJob + Dispatchers.IO` 与协程 `Mutex` 的串行化播放器初始化调度，替代 `PlaybackController.java` 原有的独立单线程 `PLAYER_INIT` 线程池；快速切集或退出播放时自动跳过已过期会话，避免抢占稀缺硬件解码器资源。
  - 在 `playerPage` 新建会话、`releasePlayer` 释放播放器以及 `clock` 定时轮询中建立会话级协程绑定，会话结束时自动取消所有挂起回调与看门狗任务。
- **卡顿恢复与分片重试策略（`KinoStallRecoveryPolicy.kt`）**：
  - 统一收敛 `MoviePlayer.java` 的首帧解码器启动卡顿检测（缓冲时长阈值与 15 秒卡顿判定）、分片代理重试次数决策、HTTP 可重试状态码判定与阶梯退避计算（250ms / 600ms / 1200ms）。
  - 接入 `PlaybackController.java` 黑屏重绑与降级续播链路，按会话记录恢复次数并联动 `KinoMemoryGuardian` 内存回收清理。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.5-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.5-armeabi-v7a-tv.apk.sha256`
