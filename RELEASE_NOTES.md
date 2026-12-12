# Kino v0.0.16（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 F 第二阶段（Phase F2）**，新增 `KinoLanServerRuntime.kt`，将 8 个局域网辅助 HTTP 微服务器的独立线程池统一收敛为共享按需协程会话池。

## 本次更新内容
- **局域网辅助微服务器池统一（`KinoLanServerRuntime.kt`）**：
  - 将 `ConfigTransferServer`、`CrashReportShareServer`、`NavCustomizeServer`、`RemoteInputServer`、`SearchInputServer`、`TvLanConfigBridge`、`TvRemoteConfigServer` 与 `WallpaperUploadServer` 共 **8 个局域网微服务器**的独立 `ThreadPoolExecutor` 统一收敛至共享自动回收后台池 + 独立 `Session`（按会话隔离并发上限、背压拒绝与 `close()` 协程取消），空闲 20 秒自动归零线程占用。
- **零回归保障**：保持全部扫码传配置、局域网遥控输入、导航自定义、远程管理、壁纸上传、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.16-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.16-armeabi-v7a-tv.apk.sha256`
