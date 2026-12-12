# Kino v0.0.27（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本开启**方案 J 第一阶段（Phase J1）**，对核心播放调度类 `PlaybackController.java` 进行大体积模块化拆分，将完整的流媒体解析、回环代理解包、探测预算与线路刷新重解析引擎独立抽离至 `PlaybackResolver.java`。

## 本次更新内容
- **播放解析引擎独立化（`PlaybackResolver.java`，2,051 行）**：
  - 将 `PlaybackController.java` 中的网盘线路识别、不可达本地回环代理解包与端口探测缓存、播放器探测预算（`PlayerProbeBudget`）、同站线路刷新重解析（`triggerFreshOriginalLineReResolve`、`searchFreshVideoOnSameSite`、`resolveFreshOriginalTarget`）、双线路预取、弹幕上下文初始化及 CMS 解析链路（`resolvePlayer`、`resolveWithinPlayRequest`、`resolveCmsWithParser`）完整迁出至 `PlaybackResolver.java`。
  - 在 `PlaybackController.java` 保留 1 行轻量转发代理，实现全仓调用方与测试零改动；`PlaybackController.java` 行数由 `5,579` 行大幅缩减至 `3,639` 行（净减 **1,940 行**，缩减 **34.8%**），职责聚焦于播放器页面生命周期、焦点按键分发与播放恢复控制。
- **零回归保障**：保持全部 Android TV 线路解析、网盘直连/换线、弹幕自动匹配、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.27-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.27-armeabi-v7a-tv.apk.sha256`
