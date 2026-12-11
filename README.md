# Kino (Android TV)

面向大屏 Android TV（`armeabi-v7a`，深度适配小米电视 S Pro Mini LED 4K HDR / 120Hz / 192 MB Dalvik 堆与四键遥控器）的高性能纯净影音客户端。

## 主要特性
- **Kotlin 2.1.20 + Coroutines 1.10.1 解耦架构**：核心网盘缓存、并发预读、原盘流式代理、线路健康度择优、HLS 预取、DNS 缓存、内存守护与 CatPaw 缓存均以独立 Kotlin 模块实现。
- **原盘 ISO 零下载流式播放**：原生支持蓝光 BDMV / UDF 2.50 与 DVD `VIDEO_TS` / ISO-9660 网络流式直播与滑窗预读。
- **网盘与多站源加速**：支持详情页主备双线并发预热、连播下一集后台静默预热、6 通道 HTTP 206 并发预读、CatPaw Open 低内存优化与多线路故障自动切线。
- **独立更新与诊断体系**：内置多条 GitHub 镜像自动更新与详细运行日志，崩溃日志脱敏一键跳转 `Poixtig/Kino` Issues 反馈。

## 最新版本
前往 [Releases](https://github.com/Poixtig/Kino/releases) 下载最新 `Kino-v*-armeabi-v7a-tv.apk` 安装包与 `.sha256` 校验文件。
