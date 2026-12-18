## Kino v0.1.62 (Build 171)

- **蓝光 ISO `0x80` LPCM 起播死锁与音轨解码修复**：
  - 修复 `BluRayTsPayloadReaderFactory` 在蓝光原盘模式下先调用 Media3 默认工厂导致 `0x80`（BD-LPCM）被误识别为 MPEG-2 视频（`H262Reader`）从而永久阻塞 `maybeFinishPrepare()` 的问题（解决《三傻大闹宝莱坞》《唐伯虎点秋香》等含 LPCM 原盘无法起播与 0 音轨异常）。
  - 完善 `BluRayLpcmElementaryStreamReader`，补齐 20-bit BD-LPCM 采样位深支持、奇数声道填充对齐以及无边界 PES 分包刷新，修复看门狗在缓存降级档位上的升级停滞问题。
- **4K / 小体积高码率防卡顿与网盘并发调度优化**：
  - 修复 `MoviePlayer.LoadControlProfile` 中 `backBufferMs` 在 ExoPlayer 构造期被永久缓存为 15 秒（高码率下占用 ~144 MiB 导致前向缓冲饥饿）的问题，统一收紧至 2 秒释放前向缓冲空间。
  - 新增码率感知分档 `NetdiskRangeReadAhead.resolveTierForMedia()`（取体积档与码率档较大值），避免短时长高码率原盘/Remux 分配过少并发通道；扩展 `unwrapKaiserUrl` 覆盖 `*.pds.quark.cn` 夸克直链域名。
  - 升级 `KinoTransportMode`（`STEADY 8x1MiB`、`BURST 12x1MiB`），仅在出现真实上游重试/限流压力时降档至 `RESCUE`，无错低速时自动升档 `S->B` 提升吞吐；`NetdiskAheadPrefetcher` 在缓冲中、余量 `<8s` 或非 `STEADY` 模式下自动暂停预取避免抢占主播放带宽。
- **运行日志与排障可观测性升级**：
  - 新增蓝光 PMT 按 `streamType` 映射摘要日志（`IsoPmt`）、起播 4 秒 `PrepareDiag` 快照、`Rebuffer` 加载暂停/丢帧/解码器字段、`PlaybackRoute` `/kaiser` 未解包原因日志，以及 ISO 真实上游域名/分片/TTFB/重试次数上报。
  - `AppLog` 环形缓冲容量由 `2000` 扩至 `4000` 条，稳态正常播放时 `Netdiag` 采样周期自动节流至 `15s`（起播与卡顿期保持 `5s`），延长有效排障窗口。
