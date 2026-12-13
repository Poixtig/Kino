# Kino Android TV Release Notes

## v0.0.70 (versionCode 79)
- **蓝光原盘 .m2ts 192 字节包对齐与加密检测**：在 `BlurayIsoProxy` / `KinoIsoEngine` 的流输出、多段 `.m2ts` 拼接及 HTTP Range Seek 偏移计算中强制按 192 字节边界对齐；输出首包前校验 `0x47` 同步头并在首 `192×16` 字节窗口内自动修正偏移，连续未命中时记录前 32 字节 Hex 并提示疑似 AACS 加密原盘或扇区偏移异常，杜绝 demuxer 无限 resync 吃满 CPU。
- **ExoPlayer（Media3 1.11.1）满血优化并设为蓝光 ISO 首选引擎**：保持 `DefaultRenderersFactory` 开启 `EXTENSION_RENDERER_MODE_ON`（硬件解码优先，TrueHD/MLP/DTS-HD/AC-3/E-AC-3/FLAC 自动回落 FFmpeg 软解）；为 `TsExtractor` 保持 `FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS` 并将蓝光 ISO `timestampSearchBytes` 提升至 4 MiB；补全 `.sup` 外挂 PGS MIME 映射与 PGS / TextST / ASS / SRT 字幕轨暴露切换；取消 ISO 强制直走 MPV，改为默认优先 ExoPlayer，仅在致命 `PlaybackException` 或首帧超时时自动无缝回退 MPV。
- **MPV 兜底稳定性与 32 位内存安全加固**：针对 `armeabi-v7a` 32 位进程收紧缓存为 `demuxer-max-bytes=32MiB`、`demuxer-max-back-bytes=8MiB`、`demuxer-readahead-secs=8`，并补齐 `demuxer-lavf-o=probesize=50000000,analyzeduration=10000000`、`sub-auto=fuzzy`、`sub-visibility=yes`、`blend-subtitles=no` 及完整 `track-list` 字幕元数据采集。
- **修复运行日志扫码导出网页打不开**：`KinoCompanionServer` 自动避开 `LocalProxy` 已占用的 9978 端口并提供实时 `listeningPort()`，二维码生成与弹窗明文 URL 强制读取当前实际绑定端口，同时修复 `/export/<slot>/download` 响应头缺失 `Content-Disposition:` 前缀的问题。
