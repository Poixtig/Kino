# Kino v0.0.8（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 C 第二阶段（Phase C2）**，将配置写入、观看历史持久化、云同步与媒体磁盘缓存裁剪全面收敛至结构化 Kotlin 协程 IO 通道，减少常驻空闲线程与磁盘写抖动。

## 本次更新内容
- **持久化存储协程化（`KinoStorageRuntime.kt`）**：
  - 引入基于 `SupervisorJob + Dispatchers.IO` 与协程 `Mutex` 的串行持久化通道，替代 `ConfigStore.WRITE_EXECUTOR`、`WatchHistory.STORAGE_EXECUTOR` 与 `CloudSync.SyncRuntime.syncExec` 三个常驻单线程 `ExecutorService`，并支持同通道重入保护（`isOnLane`）防止嵌套调用死锁。
- **磁盘缓存裁剪协程化（`KinoDiskCachePolicy.kt`）**：
  - 接管 `MediaDiskCache.java` 的异步缓存清理调度（合并去重 + `Mutex` 串行裁剪），移除原有的独立常驻清理线程，并同步清理遗留的旧线程命名。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.8-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.8-armeabi-v7a-tv.apk.sha256`
