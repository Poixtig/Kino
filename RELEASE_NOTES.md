## v0.0.90

- **启用 64 位双架构（arm64-v8a + armeabi-v7a）原生构建**：在 Android 14 等 64 位电视上自动运行 `arm64-v8a` 原生进程，全面解锁零拷贝硬解 `mediacodec`、低延迟音频 `aaudio`、更大进程地址空间与 `MPV(ISO首选)` 引擎，同时保持 32 位老旧设备完整兼容与无感 OTA 升级。
- **全协议直链多线程并发分片预读**：升级 `MediaDiskCache`（`/kcache/`）拉流引擎，将原本仅限夸克限速分片的并发 HTTP 206 预读扩展至所有 `>= 32 MiB` 的直链片源（WebDAV / Alist / Emby / 40–80 GB 超大码率 MKV 与 MP4），2 MiB 分片多通道并发跑满带宽，异常自动回退单流。
- **MPV 堆外大缓冲深度调优**：64 位设备 `demuxer-max-bytes` 由 `64MiB` 提升至 `128MiB`、`demuxer-readahead-secs` 由 `12s` 提升至 `20s`（32 位同步提升至 `32MiB` / `8s`），保持回看缓冲精简，显著吸收高码率网络波动。
- **进度条缩略图优先复用磁盘缓存与缓冲让路**：`TvPreviewRangeFile` 优先直接命中 `MediaDiskCache` 已缓存数据块（零网络请求、不扣预览流量预算），并在主播放器处于缓冲状态时自动延迟网络缩略图抓帧，杜绝与正片抢占带宽。
