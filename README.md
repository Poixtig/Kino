# Kino

面向大屏 Android TV（`armeabi-v7a`，适配 4K HDR / 高刷大屏与四键遥控器交互）的高性能纯净影音客户端。

## 核心架构与特性
- **渐进式 Kotlin 2.1.20 + Coroutines 1.10.1 架构**：将网盘竞速解析、原盘流式读取、HLS/Range 并发预读、低堆内存守护与视觉动效解耦为独立 Kotlin 模块。
- **蓝光 / DVD 原盘 ISO 零下载直播（`KinoIsoEngine`）**：支持 UDF 2.50 / BDMV MPLS 与 ISO-9660 / `VIDEO_TS` 原盘直接网络流式播放，内置 256 KB 分片协程滑窗预读。
- **网盘与高码率流并发加速**：详情双线预热、单飞解析缓存、EMA 线路评分与熔断切换、6 通道 HTTP 206 并发预读、HLS 分片预取与全局 DNS 缓存。
- **CatPaw Open JS 站源低内存优化**：为嵌入式 Node.js 注入 V8 内存上限与体积优化参数，配合单飞短缓存降低大屏长时运行内存压力。
- **自托管多镜像自动更新与崩溃反馈**：应用内自动更新指向 `Poixtig/Kino` Releases，内置多条 GitHub 镜像加速线路与详细选路运行日志；崩溃脱敏报告直接对接 `Poixtig/Kino` GitHub Issue。

## 构建与发布
- 通过 GitHub Actions 自动构建 `armeabi-v7a` Android TV 正式包，随每个版本 Tag 发布 APK、SHA-256 校验文件与 `android-tv.json` 自动更新元数据。
- 前往 [Releases](https://github.com/Poixtig/Kino/releases) 获取最新版本。
