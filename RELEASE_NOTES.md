# Kino v0.0.11（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 D 第二阶段（Phase D2）**，至此方案 D（直播与弹幕异步引擎协程化）全面收官。

## 本次更新内容
- **弹幕分片拉取与防抖协程化（`KinoDanmuRuntime.kt`）**：
  - 接入 `DanmuSegmentCache.java`，以基于 `SupervisorJob + Dispatchers.IO` 与信号量（`Semaphore(2)`）的有界协程运行时替换每个弹幕缓存实例原有的 `danmu-seg-worker` 线程池与 `danmu-seg-sched` 定时线程池，关闭播放时一键取消全部在途弹幕任务。
  - 新增非固定窗口弹幕缓存裁剪（`trimNonPinnedWindows`）并联动 `KinoMemoryGuardian.kt`，在低内存与重型播放准备阶段释放历史窗口弹幕内存，同时保留当前播放窗口弹幕不中断。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.11-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.11-armeabi-v7a-tv.apk.sha256`
