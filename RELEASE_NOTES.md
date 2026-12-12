# Kino v0.0.6（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**核心业务 Kotlin 协程化重构第三阶段（Phase B3）**，至此方案 B 三个阶段的片源调度、播放器会话与全局多源搜索聚合全部完成 Kotlin 协程化落地。

## 本次更新内容
- **全局多源搜索聚合协程化（`KinoSearchAggregator.kt`）**：
  - 接管 `SearchCoordinator.java` 全部会话超时、单源超时、并发耗尽宽限期与控制面调度，移除原有的独立 `movie-search-deadline` 定时线程（`ScheduledExecutorService TIMER`），改由结构化 Kotlin 协程 `delay` 与 `DeadlineHandle` 统一管理。
  - 在 `GlobalSearchScreen.java` 多源并发派发前接入健康度优先排序（`prioritizeHealthyFirst`），自动将处于 90 秒软降级冷却期的异常片源后置，优先返回健康快源结果；并将每次搜索耗时与成败实时回写至 `KinoSiteHealthTracker`。
  - 使用协程化联想任务接管片名输入联想（`updateTitleSuggestions` / `cancelSuggestions`），快速输入或退出搜索页时即时取消陈旧任务。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.6-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.6-armeabi-v7a-tv.apk.sha256`
