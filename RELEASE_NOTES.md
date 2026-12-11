# Kino v0.0.2（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本重点推进**纯 TV 架构瘦身第一批清理**，进一步减少无用手机端遗留类与冗余代码，并统一脱敏文档与注释中的设备描述。

## 本次更新内容
- **纯 TV 深度瘦身（第一批）**：
  - 彻底删除 6 个仅用于手机端或全库零引用的触控/竖屏遗留类（`PlayerGestureStateMachine`、`AuroraSurfaceView`、`FirstPlayGestureHint`、`TouchPlayerGesture`、`MobileIosSettings`、`MobileDownloads`），削减约 1,600+ 行冗余 Java 代码。
  - 清理 `MainActivity`、`PlaybackControls`、`PlaybackController`、`PlayerChrome`、`SourceController`、`AccountPanel`、`PrivacySpace`、`SettingsScreen`、`PhoneConfigDialog` 与 `MobileShell` 中的手机端导航/触控死调用，保持 TV 端全部设置与播放功能零回归。
- **隐私与文档规范化**：
  - 移除仓库文档、发布说明及代码注释中的具体机型描述，统一采用通用的 Android TV 硬件适配说明。

## 延续核心能力
- **蓝光 / DVD 原盘 ISO 零下载流式播放（`KinoIsoEngine`）**与 256 KB 分片滑窗预读。
- **网盘与高码率流并发加速**：详情预热、单飞缓存、EMA 选线熔断、6 通道 HTTP 206 预读、HLS 分片预取、全局 DNS 缓存与连播下集静默预热。
- **CatPaw Open JS 站源低内存优化**：V8 堆上限约束 + 单飞短缓存，联动内存守护自动回收。
- **多镜像自动更新与崩溃反馈**：内置多条 GitHub 镜像线路（含 `UpdateMirror` 详细选路与下载运行日志），崩溃报告对接 `Poixtig/Kino` GitHub Issue。

## 下载与校验
- 安装包：`Kino-v0.0.2-armeabi-v7a-tv.apk`（支持直接覆盖安装）
- 校验文件：`Kino-v0.0.2-armeabi-v7a-tv.apk.sha256`
