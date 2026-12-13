## Kino v0.0.81

### 彻底修复 32 位电视播蓝光 `.ISO` 进 MPV 闪退（SIGABRT）与缓存双重代理
- **32 位电视强制阻断 ISO 进入 MPV 闪退**：修复在设置中选用 MPV 引擎或触发异常回退时，32 位 `armeabi-v7a` 电视仍将 `.ISO` 原盘交给 `libmpv` 导致 442 MB RSS 触顶 `SIGABRT` 闪退的致命 Bug；32 位设备播放任何 `.ISO`（含无后缀网盘直链）均强制直走 Media3 + `KinoIsoEngine` 长连接流式引擎。
- **开播前轻量魔数嗅探直通 ISO**：当用户选用 MPV 且遇到无明确视频后缀的网盘直链时，开播前在 IO 线程先执行 2 KiB 魔数探测（UDF AVDP / ISO-9660 PVD），命中后直接标记 `_detectedIso` 并直连 Media3 挂载，避免裸 ISO 喂给 MPV 崩溃或反复 3003 报错。
- **ISO 跳过 MediaDiskCache 双重代理**：播放 `.ISO` 时自动绕过 256 MB 本地磁盘缓存代理，由 `KinoIsoEngine` 直连网盘长连接拉流，消除本地回环二次转发与缓存抖动。
