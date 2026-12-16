## Kino v0.1.26 (build 135)

### 网络起播与片库封面修复
- **全局 IPv4 优先 DNS（保留 IPv6 兜底）**：`KinoNetworkDns` 与爬虫 `Spider` DNS 解析对双栈域名优先返回 IPv4 地址、保留纯 IPv6 域名兜底，彻底消除因网络 IPv6 黑洞路由导致的 16–40 秒起播等待与 `ttfb` 超时。
- **片库封面加载加速**：参考 MarcoMovie 快速失败策略将 `TvArtworkHttp` 与 `ImageLoader` 连接超时缩短至 `2.5s`，403 重试优先留在 IPv4 优先的连接池内完成，并新增按域名限频的 `ArtworkHttp` 失败诊断日志，解决双栈豆瓣/阿里图床封面大面积空白问题。

### 蓝光原盘稳定性与并发修复
- **修复 `TvExoLoadControl` 12.5 MiB 选轨前锁死**：覆写 `shouldContinueLoading` 解除 Media3 在选轨完成前的默认 12.5 MiB 缓冲封顶，消除大体积 4K 蓝光原盘反复触发 `code=1004 (StuckPlayerException: buffering and not loading for 4000 ms)` 的假死循环。
- **修复多段蓝光 ISO 并发档位误判**：`KinoIsoEngine` 分段读取时传入整部 MPLS 影片总大小，不再把 50GB+ 多分段原盘按单个 M2TS 分段降级为 `LITE`（4 路并发）。
- **加固原盘 `FfmpegAudioDecoder` 空指针恢复**：异常回退时重置播放器队列与缓冲池并清除异常音轨覆盖，避免残留缓冲累加与连续崩溃。
