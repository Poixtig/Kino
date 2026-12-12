# Kino v0.0.32（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**语言工具链、协程运行时与双播放器内核全栈最新稳定版升级**，全面刷新底层编译性能、硬解/软解稳定性与磁力/网络传输能力。

## 本次更新内容
- **语言与并发运行时升级**：
  - **Kotlin 编译器与标准库（`kotlin-stdlib`）**：`2.1.20` → **`2.5.0`**（最新稳定版）。
  - **Kotlinx Coroutines（`core-jvm` / `android`）**：`1.10.1` → **`1.11.0`**（最新稳定版）。
- **双播放器与传输内核升级**：
  - **AndroidX Media3 / ExoPlayer（全套 12 个核心模块）**：`1.10.0` → **`1.11.1`**（涵盖 `exoplayer`、`dash`、`hls`、`rtsp`、`extractor`、`datasource-okhttp`、`decoder`、`ui` 等）。
  - **libmpv 原生播放内核（`dev.jdtech.mpv:libmpv`）**：`0.4.1` → **`1.1.0`**（含新版 `armeabi-v7a` FFmpeg/libmpv 原生库，并同步适配 `MpvPlayer.java` 至 `MPVLib.MpvEvent` / `MPVLib.MpvFormat` 常量接口）。
  - **jlibtorrent 磁力边下边播引擎**：`2.0.12.9` → **`2.1.3.3`**（同步升级 `armeabi-v7a` 原生引擎）。
- **网络、解析与 UI 基础组件升级**：
  - **OkHttp**：`4.12.0` → **`4.12.1`**，**Okio**：`3.6.0` → **`3.18.2`**。
  - **Gson**：`2.10.1` → **`2.15.0`**，**jsoup**：`1.15.4` → **`1.24.1`**，**ZXing core**：`3.5.3` → **`3.5.4`**，**Guava**：`33.3.1-android` → **`33.8.0-android`**，**AndroidX RecyclerView**：`1.3.0` → **`1.4.0`**。
- **零回归保障**：保持全部 Android TV D-Pad 导航、蓝光/DVD ISO 原盘直放、双内核自动切换、弹幕与字幕记忆、CatPaw Open 低内存优化及多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.32-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.32-armeabi-v7a-tv.apk.sha256`
