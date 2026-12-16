# Kino

面向大屏 Android TV（双 ABI：`armeabi-v7a` / `arm64-v8a`，适配 4K HDR、高刷大屏与四键遥控器交互）的高性能纯净影音客户端，基于 [MarcoMovie](https://github.com/Pilipala9919/MarcoMovie) 衍生优化，遵循 GNU GPL-3.0-only 开源许可。

## 核心架构与特性
- **渐进式 Kotlin 2.5.0 + Coroutines 架构**：将网盘竞速解析、蓝光/DVD 原盘流式读取、HLS/Range 并发预读、低堆内存守护与大屏交互模块解耦，针对 32 位 Android TV 内存与线程模型专门做池化隔离（`ioPool` / `netdiskPool`）。
- **蓝光 / DVD 原盘 ISO 零下载直播（`KinoIsoEngine`）**：支持 UDF 2.50 / BDMV MPLS 与 ISO-9660 / `VIDEO_TS` 原盘直接网络流式播放，内置 256 KB 分片协程滑窗预读、8 MiB 元数据防 OOM 上限与伪 ISO 自动回退。
- **网盘与高码率流并发加速**：支持 302 CDN 动态 TTL、403/410 静默重签、4K60 编码优选、网盘一键体检与测速、单飞解析缓存与多通道 HTTP 206 并发预读。
- **播放稳定性与 IPTV 1080i 直播调优**：内置 ExoPlayer 长播高水位防死锁守卫、MPV 切集异步串行执行、IPTV 1080i 隔行抗撕裂开关与直播竞速超时收敛、HLS 广告分片过滤与在线字幕多编码（UTF-8 / GB18030 / GBK / UTF-16）自动识别。
- **局域网伴侣端安全加固**：默认关闭伴侣服务（可在设置页按需启用），离开前台或隐私模式自动停服，全接口强制 128-bit 配对 Cookie 鉴权（`HttpOnly; SameSite=Strict`）与局域网同源白名单。
- **自托管多镜像自动更新与崩溃反馈**：应用内自动更新指向 `Poixtig/Kino` Releases，内置多条 GitHub 镜像加速线路；崩溃脱敏报告直接对接 `Poixtig/Kino` GitHub Issue。

## 构建与发布
- 通过 GitHub Actions 执行静态安全门禁、核心回归测试、API 23 字节码兼容校验与双 ABI（`armeabi-v7a` + `arm64-v8a`）正式包构建，随每个版本 Tag 自动发布 APK、SHA-256 校验文件与 `android-tv.json` 自动更新元数据。
- 前往 [Releases](https://github.com/Poixtig/Kino/releases) 获取最新版本。
