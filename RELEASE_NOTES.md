# Kino v0.0.9（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 C 第三阶段（Phase C3）**，至此方案 C（内存、海报加载、持久化存储、磁盘缓存与本地代理基础设施 Kotlin 化）全部收官。

## 本次更新内容
- **本地代理协程调度与背压保护（`KinoProxyScheduler.kt`）**：
  - 接入 `LocalProxy.java`，以基于 `SupervisorJob + Dispatchers.IO` 与信号量（`Semaphore`）的有界协程调度器替代原有的独立 `local-proxy-req` 线程池（4–20 线程）。
  - 联动 `KinoImageBudget` 实时堆占用状态：在内存吃紧时自动收紧代理总并发上限与 Socket 发送缓冲区（256 KB → 128 KB），避免高码率并发拉流叠加海报浏览引发 OOM；并在代理关闭时一键取消全部在途协程。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.9-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.9-armeabi-v7a-tv.apk.sha256`
