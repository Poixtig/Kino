# Kino v0.0.10（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本正式启动**方案 D（直播与弹幕异步引擎协程化）第一阶段（Phase D1）**，重构直播多源并发拉取与 EPG 节目单异步加载链路。

## 本次更新内容
- **直播多源并发拉取协程化（`KinoLiveChannelRace.kt`）**：
  - 接入 `LiveController.java`，以基于 `Dispatchers.IO` 与信号量（`Semaphore`）的结构化协程并发扇出替换原有的临时 `live-merge-worker` 固定线程池，避免每次合并直播源反复创建/销毁 OS 线程，并在预算超时后协同取消在途请求。
- **EPG 节目单异步协程运行时（`KinoEpgRuntime.kt`）**：
  - 接管 `LiveController.ensureEpgGuideAsync` 异步拉取流程，不再占用主页面加载线程池，切台或新请求到来时自动取消陈旧 EPG 任务。
  - 在 `LiveEpgService.java` 增加 `clearCache()` 并联动 `KinoMemoryGuardian.kt`，低内存时自动释放已缓存的大规模 XMLTV 节目单对象。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.10-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.10-armeabi-v7a-tv.apk.sha256`
