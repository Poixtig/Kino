# Kino v0.1.32

## 更新内容

- **蓝光 TrueHD/Atmos（`0x83`）纯净子流分离**：在 `BluRayTsPayloadReaderFactory` 中新增 PES 扩展子流过滤器，精准提取 `0x71`（AC-3 5.1 核心）并跳过交错的 `0x72`（TrueHD MLP）包，修复《冰雪奇缘》等蓝光原盘切换英文主音轨触发 FFmpeg 解码器崩溃并丢失主音轨（只剩英文解说轨）的问题。
- **修复蓝光原盘 `alloc=144 MiB / bufMs=0` 起播假死**：在蓝光 ISO 模式下跳过无起播音频数据的 BonusView 画中画副音轨（`0xA1` / `0xA2`），避免 `ProgressiveMediaPeriod` 在准备阶段无限等待副轨格式而塞满 144 MiB 内存卡死。
- **`/kaiser` 本地多线程代理直通大流模式（`PROXY_DIRECT`）**：检测到 `/kaiser` 等自带 `thread=16` 的本地多线程代理时，不再切分 `1 MiB` 碎分片，改用与 MKV 相同的开放式单条连续大流（`Range: bytes=start-` + `8 MiB` 环形预读，保留完整 `thread=16`，元数据块仍保持 `thread=1`），消除每秒重建分片任务的带宽损耗，把 ISO 吞吐拉齐至 MKV 水平。
