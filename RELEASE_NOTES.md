## Kino v0.1.57 (Build 166)

### 全项目 7 批深度体检：冗余清理与稳定性加固
- **冗余资源与死代码清理**：移除 14 个无引用的旧版 `ic_launcher` / `mm_foreground` 图标与预编译 Python `__pycache__` 字节码文件；清理 `DetailScreen`、`MobileDetailScreen`、`Prefs` 与 `TvSeriesScrapeDialog` 中 ~720 行已退场的死代码，保留全部核心/可选播放与源站引擎。
- **播放器内核与 ISO 竞态修复**：`MoviePlayer` 与 `MpvPlayer` 在释放、取消或快速切集时主动 `BlurayIsoProxy.abort(...)` 孤儿 ISO 会话并校验代际 ticket，避免旧回调误杀新剧集；释放时清空全部监听器引用并补齐 `mpvCmdExecutor` 空指针防护。
- **网盘缓存、本地代理与磁力修复**：将 `TvCloudShareResolver`、`LocalProxy`、`MediaDiskCache`、`ImmersivePoster`、`ImageLoader`、`LiveEpgService`、`TvHistoryPage` 等多处缓存由“满容全清”升级为逐条过期/LRU/FIFO 淘汰，修复 32 位 TV 上活跃播放租约与热点缓存被误清空的问题；修复 `MediaDiskCache.enqueueBlockWrite` 并发重复写入与 `MagnetStream.close()` 套接字集合残留。
- **并发超时封顶与线程池隔离**：为 `SourceController`、`KinoSearchSuggestClient`、`KinoOnlineSubtitleClient`、`DandanplayProvider` 与 `LiveEpgService` 补齐共享总截止时间，消除多镜像/多源慢响应导致的累加阻塞；将 `NetdiskQrBubble` 180 秒扫码轮询迁移至 IO 池以免占满网盘池，并为 `JsEngine`、`NativePythonEngine`、`ImmersiveMetadataScraper` 与 `PlaybackControls`（片头学习缓存）收敛线程与内存上限。
- **HUD 退出与异步回调防护**：新增 `PlayerChrome.close()` 统一取消缓冲提示、轻快进胶囊、角标 Logo 淡出与长按切集回调，并补齐设置页异步下载壁纸后的 Activity 生命周期校验。
