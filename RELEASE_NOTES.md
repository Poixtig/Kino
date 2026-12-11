# Kino v0.0.1（Android TV 专版）

面向大屏 Android TV（针对小米电视 S Pro Mini LED · `armeabi-v7a` · 192 MB Dalvik 堆深度优化）的纯净高码率影音播放器，采用 **Kotlin 2.1.20 + Coroutines 1.10.1** 渐进式解耦架构。

## 核心特性
- **全新 Kino 品牌视觉**：采用 A1 光学平衡版 `K•` 应用图标、无字 16:9 TV 横幅与银幕扫光（Aperture Sweep）零分配加载动效；应用内部首页移除左上角图标干扰，界面更沉浸。
- **原盘 ISO 零下载流式播放（`KinoIsoEngine.kt`）**：支持蓝光 UDF 2.50 / BDMV MPLS 与 DVD ISO-9660 / `VIDEO_TS` 原盘零下载直播，内置 256 KB 分片协程异步滑窗预读。
- **网盘起播与播放速率深度优化**：
  - `NetdiskResolveCache.kt` + `KinoDetailWarmup.kt`：详情页主备双线并发预热 + 单飞 5 分钟缓存。
  - `NetdiskFastRace.kt` + `NetdiskLineSelector.kt`：线路首包耗时 EMA 评分 + 180 秒故障熔断自动切线。
  - `KinoEpisodePrefetcher.kt`：连播稳定后后台静默预热下一集（N+1）。
  - `NetdiskRangeReadAhead.kt` + `KinoHlsPrefetcher.kt` + `KinoNetworkDns.kt`：6 通道 HTTP 206 并发预读（24 MB 堆安全窗口）、HLS 后 2 分片预取与 120 秒全局 DNS 缓存。
- **CatPaw Open JS 站源低内存优化**：为嵌入式 Node.js 注入 `--max-old-space-size=96 --optimize-for-size` 防止 32 位电视进程 OOM，并新增 `KinoCatPawCache.kt` 首页/分类/详情单飞短缓存。
- **192 MB 堆内存守护与纯 TV 瘦身**：`KinoMemoryGuardian.kt` 统一调度低内存回收；裁撤纯手机端页面、手势、桌面 Python 标准库与 `.so` 冗余符号。
- **独立仓库更新与崩溃反馈**：
  - 自动更新完全切换至 `Poixtig/Kino` GitHub Releases，内置多条国内高速镜像（`ghfast.top`、`gh-proxy.com`、`mirror.ghproxy.com` + GitHub 直连兜底）并输出详细镜像选路与下载运行日志。
  - 崩溃反馈完全切换至 `Poixtig/Kino` GitHub Issue，移除所有无关第三方及原作者信息与弹窗。

## 下载与校验
- 安装包：`Kino-v0.0.1-armeabi-v7a-tv.apk`（支持直接覆盖安装）
- 校验文件：`Kino-v0.0.1-armeabi-v7a-tv.apk.sha256`
