# Kino v0.0.21（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 H 第一阶段（Phase H1）**，彻底清理 5 个常驻不回收的 `Executors.newSingleThreadExecutor` 单线程泄漏与直播频道排序微服务器独立线程池，全仓累计收口 **37 个分散线程池**。

## 本次更新内容
- **消除 5 处常驻单线程池泄漏 + 直播排序微服务器池收口（`KinoLanServerRuntime.kt`）**：
  - `KinoLanServerRuntime.Session` 实现标准 `java.util.concurrent.Executor` 接口，实现零改动无缝接入。
  - 将 `SystemPlayer`（`RELEASE_WORKER`，原非守护常驻线程）、`TvFocusSound`（`INIT_POOL`）、`UpdateManager`（`worker`，原非守护常驻线程）、`SettingsBackupEngine`（`BACKUP_RESTORE_EXECUTOR`）、`TvPreviewRangeFile`（`Budget.DISCONNECT`）及 `TvLiveChannelDrawer`（`live-order-http` 微服务器）共 **6 个独立执行器**统一迁入共享按需协程池，空闲 20 秒线程自动归零。
- **零回归保障**：保持全部 Android TV 大屏播放、焦点音效、备份恢复、多镜像自动更新、直播频道局域网排序、蓝光/DVD ISO 原盘直放与 CatPaw Open 低内存优化完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.21-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.21-armeabi-v7a-tv.apk.sha256`
