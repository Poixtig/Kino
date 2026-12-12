# Kino v0.0.7（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本正式启动**方案 C（内存、缓存与 IO 基础设施 Kotlin 化）第一阶段（Phase C1）**，重构海报内存预算与解码管线，大幅降低 32 位大屏浏览海报墙时的 GC 抖动与 OOM 风险。

## 本次更新内容
- **海报动态内存预算与降采样（`KinoImageBudget.kt`）**：
  - 接入 `ImageDecodePolicy.java` 与 `ImageLoader.java`，在解码海报时实时监测 Dalvik 堆占用率；当堆占用超过 72% / 85% 时自动收紧最大像素预算并优先切换 `RGB_565` 配置，防止快速翻页触发内存溢出。
  - 与 `KinoMemoryGuardian.kt` 建立双向联动，在低内存回调与重型播放准备阶段同步分级收缩或清空内存海报 `LruCache`。
- **海报协程预热与作用域取消（`KinoPosterPipeline.kt`）**：
  - 将 `ImageLoader` 启动时的本地磁盘海报索引预热（`ensurePosterDiskIndexAsync`）迁移至结构化 Kotlin 协程管线，并在 `cancelScope` / `cancel` 切页时联动取消全部在途协程任务。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.7-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.7-armeabi-v7a-tv.apk.sha256`
