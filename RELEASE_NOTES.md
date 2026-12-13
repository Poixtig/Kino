## Kino v0.0.76 更新内容

### 蓝光 ISO 32 位电视原生崩溃 (`SIGABRT / Signal 6`) 根因修复
- **32 位设备 ISO 安全路由**：在 `armeabi-v7a`（32 位 / 192 MB 堆上限）电视设备上，蓝光 `.iso` 不再强制调度高内存占用的 `libmpv` 内核，默认优先使用 **Media3 (ExoPlayer) + FFmpeg 音频软解 + 内置 PGS 字幕解析 + `KinoIsoEngine`** 链路播放，彻底消除 4K 原盘起播时 RSS 冲顶导致的 `SIGABRT` 闪退；仅在 64 位设备或用户手动选择 MPV 内核时优先走 MPV。
- **`MpvPlayer` 32 位深度加固**：针对 `armeabi-v7a` 设备（如 TV SoC Android 14），音频输出改为更稳的 `audiotrack`（非直通时自动立体声下混，避免 AAudio 7.1/TrueHD 崩溃），关闭易触发对齐崩溃的 `vd-lavc-dr` 与 `hdr-compute-peak`，硬解切换为兼容性更高的 `mediacodec-copy`，并将 32 位解复用缓冲收敛为 `16MiB / 4MiB`（`probesize=6MB`）。
- **崩溃日志真实内核记录**：修正 `CrashReportStore.notePlayerState` 仅记录设置偏好而非实际运行内核的问题，后续崩溃报告将准确反映真实生效的播放器内核（Exo / MPV / System）。
