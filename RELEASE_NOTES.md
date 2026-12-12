# Kino v0.0.19（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 G 第二阶段（Phase G2）**，扩展 `KinoLanServerRuntime.kt` 的 `closeAndDrain()` 安全排空能力，将爬虫网关、DLNA 投屏 HTTP 服务、磁力本地播放代理与下载队列持久化共 **5 个独立线程池**全部收敛至共享按需协程运行时。

## 本次更新内容
- **网络与本地代理服务池统一（`KinoLanServerRuntime.kt`）**：
  - 为 `Session` 新增线程安全的 `closeAndDrain()` 未执行任务排空机制，确保关闭服务时精准回收挂起中的连接套接字。
  - 将 `SpiderGatewayServer`（`httpPool`）、`CastService`（`httpPool`）、`MagnetStream`（`control` + `clients`，消除常驻单线程池泄漏）及 `DownloadManager`（`saver`，消除常驻单线程池泄漏）共 **5 个线程池**统一迁入 `KinoLanServerRuntime`，空闲 20 秒线程自动归零。
- **零回归保障**：保持全部局域网爬虫桥接、DLNA 投屏、磁力边下边播、离线下载队列持久化、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.19-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.19-armeabi-v7a-tv.apk.sha256`
