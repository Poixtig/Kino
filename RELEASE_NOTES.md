## v0.0.91

- **修复 ExoPlayer 未读取 `largeHeap` 导致大内存电视被锁死在低档缓冲**：`MoviePlayer` 此前读取 `getMemoryClass()`（多数电视仅返回 128–192 MB）而非 `getLargeMemoryClass()`（4 GB 电视为 512 MB），导致 47 GB 蓝光原盘被误判为低内存设备并锁死在 16–32 MiB 极小缓冲（仅约 1.5–3 秒）。现已按 `largeHeap` 真实可用堆动态释放至 96–128 MiB 前向缓冲。
- **修复 ISO 并发拉流关闭时不取消底层 Socket 导致僵尸请求堵死带宽**：为 `KinoIsoEngine.ParallelIsoPrefetchInputStream` 增加独立的 `myCalls` 句柄追踪，在探针关闭、拖动进度条或 56 分段无缝分支切换时立即 `cancel()` 旧连接的 4 路 HTTP 206 请求，彻底消除旧请求占满 `maxRequestsPerHost` 引发的“播一下卡一下”。
- **ISO 双粒度自适应分片与精确探针截断**：将 `ParallelIsoPrefetchInputStream` 首片由固定 `2 MiB` 改为 `256 KiB × 2 → 512 KiB × 2 → 2 MiB` 渐进放大（首帧与拖动响应提速约 8 倍，同时保留 4 路 2 MiB 稳态吞吐）；并将 `streamVirtualRange` 精确按实际请求长度截断，避免小范围探针触发 8 MiB 并发预读，同时以可取消 `delay(120)` 替代阻塞 `Thread.sleep`。
- **新增播放质量诊断日志**：在运行日志中输出 `abi=64/32`、`BufferProfile` 内存与目标缓冲档位，以及卡顿重缓冲时的 `bufMs`、已分配缓冲与实时网速，便于一眼定位瓶颈。
