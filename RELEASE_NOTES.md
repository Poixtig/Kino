## Kino v0.1.29 (build 138)

### 蓝光原盘 ISO 播放与测速深度修复
- **消除本地多线程代理并发风暴**：`KinoIsoEngine` 新增对 `/kaiser` 及带 `thread=` 参数的本地多线程代理自动识别，改为单连接 12 MiB 异步预读（`PROXY_SINGLE`）而非在其外层再套 10～14 路并发，彻底修复《唐伯虎点秋香》《纵横四海》等原盘因并发爆炸导致的 45 秒起播卡死。
- **修复长流回退 7 秒强断与黑盒静默**：`ResumableRangeInputStream` 切换为无总时长超时限制的长连接客户端（`sharedIsoLongStreamClient`）；分片拉取异常与非 206 状态码现按限频记录至 `UpstreamHttp` 日志，首片卡死自动平滑降级单连接预读。
- **修复《冰雪奇缘》类原盘切音轨后字幕全丢与音轨锐减**：`ISO NPE` 与 `StuckPlayer` 回退时不再关闭 `BluRayTsPayloadReaderFactory`，完整保留全部蓝光 **PGS 字幕（`0x90`）**、**DTS-HD**、**E-AC-3** 与 **AC-3** 音轨，仅在 `safeAudioMode` 下隔离异常 `0x83` 音频封装并在超时回退时支持蓝光 `MODE_MULTI_PMT`。
- **修复 ISO 实时网速频繁显示 `0 KB/s`**：`KinoIsoEngine` 新增底层上游真实字节计数（`totalUpstreamBytes()`），`MoviePlayer` 针对 `/iso/` 路由直接接入真实网盘拉流吞吐，挂载与缓冲全程平滑显示实时网速。
- **零延迟识别代理内嵌原盘**：`KinoIsoEngine.isIsoSource()` 新增识别 `video/x-iso` 及查询参数 `url` 内嵌 `.iso` 文件名，避免先报错 `code=3003` 再等待 14.5 秒魔数探测挂载。
