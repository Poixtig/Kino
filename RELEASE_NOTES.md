# Kino v0.1.74 (Build 183)

## Rust 原生解析与高频文本扫描下沉
- `libkino_stream_core.so` 新增 9 个纯安全 Rust 原生解析/扫描模块（`xmltv_scan.rs`、`playlist_scan.rs`、`danmaku_scan.rs`、`hls_scan.rs`、`config_scan.rs`、`subtitle_scan.rs`、`nfo_scan.rs`、`html_scan.rs` 等，全仓 Rust 保持零 `unsafe` / 零 `unwrap` / 零 `panic!`），大幅降低 32 位 `armeabi-v7a` 电视盒子解析大型节目单、弹幕、字幕与片源配置时的 JVM 堆分配峰值
- 预编译全仓 264 处热点正则（Java 与 Kotlin 方法体内常量正则全面清零），并在 CI 门禁加入防回潮静态校验

## 全仓 Kotlin 模块化收关与 TV 焦点/渲染性能精修
- 完成 101 个 Kotlin 业务/UI 支持模块抽离，彻底收关全仓所有非单测锁定的大型 TV Java 类，同步清理 59 处不可达 `!isTvDevice()` 移动端死分支与冗余字段
- 统一在 `TvV17Surface.applyRounded`、本地磁盘海报墙、外观工作室双色调色盘、直播频道抽屉、选源管理、云同步、睡眠定时与首播导览等 11 处交互焦点路径改为**原地复用 `GradientDrawable`**，消除遥控器快速连按时的对象分配与 GC 抖动
- 修复 `EpisodeHoldSwitchOverlay`（60fps 长按切集）、`TvArtisticTitleView` 与 `TvSpecBadgeView` 在 `onDraw` 中每帧分配 `Paint.FontMetrics` / 倒计时字符串的问题，严格兑现零分配绘制

## 稳定性与并发安全加固
- 收敛 `CatPawSettings` 局域网中继（`LanCatPawRelay`）与 `KinoOnlineSubtitleClient` 并发请求至有界线程池，避免局域网突发连接或字幕竞速产生无界线程
- 修复 `FocusMotion.style()` 潜在空指针、`TvLocalDriveScreen` 刮削回调 `isFinishing()/isDestroyed()` 生命周期防护、`TvAppearanceStudioSupport` 预设数组越界保护、`TvFirstPlayGuideOverlay` 离屏动画泄漏及 `KinoCompanionServer` 套接字关闭竞态
- 优化 `scripts/build_android_tv.py` Kotlin 编译堆上限（`-J-Xmx2g`），确保多模块增量与全量构建稳定
