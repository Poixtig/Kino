# Kino v0.0.4（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本正式启动**核心业务 Kotlin 协程化重构第一阶段（Phase B1）**，将片源调度、引擎异步回收、HTTP/DNS 传输与站点健康度追踪下沉至结构化 Kotlin 协程模块。

## 本次更新内容
- **片源调度协程化（`KinoSourceRuntime.kt`）**：
  - 引入基于 `SupervisorJob + Dispatchers.IO` 的结构化协程运行时，接管 `SourceController.load` 页面加载与 `closeEnginesAsync` 片源引擎异步释放（移除旧单线程 `CLOSE_EXECUTOR`）。
  - 实现按页面代际（`generation`）自动取消陈旧协程任务，并在 `MainActivity.cancelPageRequests` 切页时联动中断在途协程，减少无用后台请求与内存抖动。
- **站点健康度与软熔断追踪（`KinoSiteHealthTracker.kt`）**：
  - 新增无锁站点延迟（EMA 平滑均值）与连续失败计数追踪；当站点连续失败达到阈值时自动进入 90 秒软降级冷却期，触发快速失败超时保护，避免慢源或故障源拖垮页面切换。
  - 已接入 `SourceController.loadDetail`、`Cms.fetchOnce` 与 `KinoMemoryGuardian` 低内存统一清理链路。
- **CMS 网络与 DNS 辅助层（`KinoCmsHttpClient.kt`）**：
  - 统一封装 `Cms.java` 的自适应连接/读取超时配置、网关可重试状态码判定、有界可中断流读取与短时负向 DNS 缓存，同时完整保留原有 UA 轮换与 DoH 兜底机制。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.4-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.4-armeabi-v7a-tv.apk.sha256`
