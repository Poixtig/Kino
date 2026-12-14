## v0.0.93

- **修复 ISO 流关闭或拖动进度条时的僵尸单线程回退泄漏**：在 `KinoIsoEngine.ParallelIsoPrefetchInputStream.read()` 的并发等待与局部补拉分支中补充 `closed || aborted` 守卫，彻底阻止流关闭取消请求后误触发 `switchToFallback()` 并残留新连接线程的问题，沙盒实测 `close()` 响应由 >1000 ms 降至 5 ms。
