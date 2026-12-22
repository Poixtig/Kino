<div align="center">

<img src="android-tv/src/main/res/drawable-nodpi/logo_mark.png" width="112" height="112" alt="Kino Logo" />

# Kino

**面向大屏 Android TV 的 4K 原盘与网盘直连影音播放器**

[![Release](https://img.shields.io/github/v/release/Poixtig/Kino?style=flat-square&color=1E1E22&labelColor=0E0E11)](https://github.com/Poixtig/Kino/releases)
[![License](https://img.shields.io/badge/License-GPL--3.0--only-1E1E22?style=flat-square&labelColor=0E0E11)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%20TV%20(API%2023%2B)-1E1E22?style=flat-square&labelColor=0E0E11)](#安装与版本选择)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-1E1E22?style=flat-square&labelColor=0E0E11)](#安装与版本选择)
[![Stack](https://img.shields.io/badge/Stack-Kotlin%202.5%20%2B%20Rust-1E1E22?style=flat-square&labelColor=0E0E11)](#技术架构)

纯净无广告 · 蓝光/DVD 原盘 ISO 零下载流式直播 · Media3 + libmpv 双内核 · 中性液态玻璃大屏交互

[下载最新版](https://github.com/Poixtig/Kino/releases/latest) · [遥控器操作指南](#遥控器操作指南) · [架构与构建](#技术架构) · [第三方许可与商标声明](THIRD_PARTY_NOTICES.md)

</div>

---

## 项目简介

**Kino** 是一款专为大屏 Android TV 打造的开源影音客户端，基于 [MarcoMovie](https://github.com/Pilipala9919/MarcoMovie) 衍生重构，采用 **100% Kotlin + Rust** 原生架构，遵循 **GNU GPL-3.0-only** 开源协议。

项目聚焦于大屏观影最核心的四件事：**4K HDR / 杜比视界与蓝光原盘的稳定硬解**、**高码率网盘与局域网片源的低缓冲起播**、**低晕光中性液态玻璃视觉统一**，以及**面向标准四键遥控器的直觉操作与 60fps 流畅度调优**。

> Kino 仅为本地与网络媒体播放工具，不内置、不提供任何影视资源、订阅源、账号或付费内容服务，所有片源与配置均由用户自行添加。

## 核心特性

### 1. 4K 原盘 ISO 零下载流式直播（`KinoIsoEngine`）
- **BDMV / DVD 原盘直连**：原生解析 UDF 2.50 / BDMV MPLS 与 ISO-9660 / `VIDEO_TS` 结构，无需将几十 GB 原盘下载到本地即可直接流式起播。
- **内存与异常保护**：内置 8 MiB 元数据防 OOM 上限、伪 ISO 自动回退、音轨智能优选与首帧启动看门狗，兼顾 32 位与 64 位电视内存约束。

### 2. 双播放引擎与高码率网盘加速
- **Media3 1.11.1 + libmpv 1.1.0 双内核**：支持 ExoPlayer（Media3 + FFmpeg 6.1.6 扩展）与 libmpv（mpv 0.42.0 / FFmpeg 9.0.2）自由切换，覆盖 4K HEVC / AV1、HDR10 / HDR10+ / Dolby Vision、TrueHD / DTS-HD MA / LPCM 等常见高规格音视频封装。
- **Rust 零 GC 数据面（`kino-stream-core`）**：独立 Rust 流式引擎承担滑窗并发 Range 预读、环形缓存与热点扫描，降低高码率播放时的 JVM 内存抖动。
- **网盘与局域网直连优化**：支持 302 CDN 动态 TTL、403/410 静默重签、单飞解析缓存（Single-Flight）、自适应多通道 HTTP 206 并发预读与网盘链路体检。

### 3. 中性液态玻璃大屏 UI 与流畅度调优
- **统一视觉体系**：全局采用低晕光中性暗黑液态玻璃基底（`#0E0E11` / `#16161A` / `#1E1E22` / `#F5F5F7`），适配高对比度大屏与 Mini LED 电视暗场表现。
- **丰富画质规格与评分呈现**：内置 47 枚中性液态玻璃画质/音效规格徽标（后台预热解码，零主线程卡顿），保留原生影视评分平台标识。
- **大屏 GPU 渲染减负**：首页头图采用单层线性渐变羽化（无全屏离屏合成开销），播放控制栏与直播抽屉支持弱 GPU 阴影自动降级，高速连按遥控器时自动跳过海报淡入动画。

### 4. IPTV 直播、在线字幕与安全伴侣端
- **IPTV 直播优化**：内置多源竞速超时收敛、1080i 隔行抗撕裂开关、三栏直播抽屉与实时 EPG 进度展示。
- **多编码字幕与弹幕**：支持外挂字幕挂载与持久化，自动识别 UTF-8 / BOM / UTF-16 / GB18030 / GBK 编码，兼容弹幕与片头片尾自动跳过。
- **局域网安全伴侣**：手机扫码配置服务默认关闭、按需开启，离开前台或进入隐私模式自动停服，强制 128-bit 配对 Cookie 鉴权（`HttpOnly; SameSite=Strict`）与局域网同源校验。

## 遥控器操作指南

针对标准 Android TV 遥控器（无需依赖传统菜单键）优化了按键直觉：

| 场景 | 按键操作 | 效果说明 |
| --- | --- | --- |
| **全屏播放中** | `OK / 确认` | 播放 / 暂停 |
| **全屏播放中（无控制栏）** | `↑ 上键` | 一键直达 **选集 / 换源抽屉**（单集电影直达控制项） |
| **全屏播放中（无控制栏）** | `↓ 下键` | 呼出 / 收起底部播放控制栏 |
| **全屏播放中** | 短按 `← / →` | 精准单步快退 / 快进 |
| **全屏播放中** | 长按 `← / →`（300ms） | 丝滑连续快退 / 快进（弹出液态玻璃快进胶囊并自动压暗底栏） |
| **全屏播放中** | `返回 Back` | 控制栏展开时先收起控制栏；无控制栏时 2 秒内双击返回直接退回详情页 |
| **首页浏览** | `返回 Back` | 位于下方海报行时先一键回到顶部头图；位于顶部时 2 秒内双击返回退出应用 |
| **设置页** | `返回 Back` | 焦点在右侧设置项时先退回左侧分类栏；在左侧分类栏时再按返回退出设置 |

## 安装与版本选择

前往 [GitHub Releases](https://github.com/Poixtig/Kino/releases) 下载对应架构的单 ABI 正式版 APK：

| 安装包文件名 | 适用设备 | 说明 |
| --- | --- | --- |
| `Kino-vX.Y.Z-arm64-v8a-tv.apk` | **绝大多数 64 位 Android TV / 电视盒子** | **优先推荐**，性能与内存上限表现更佳 |
| `Kino-vX.Y.Z-armeabi-v7a-tv.apk` | 老款或仅支持 32 位 ABI 的 Android TV | 针对 32 位低内存堆空间专门做过池化与限制 |

- 最低系统要求：**Android 6.0（API 23）及以上**。
- 每个版本均附带对应的 `.sha256` 校验文件与 `android-tv.json` 自动更新元数据，支持在应用内直接检查与更新版本。

## 技术架构

```text
Kino/
├── android-tv/                  # Android TV 主工程（纯 Kotlin，0 Java）
│   ├── src/main/kotlin/         # UI、导航、播放器封装、网盘加速、ISO/IPTV/字幕引擎
│   ├── src/main/cpp/            # 极薄 C FFI 胶水（QuickJS / Python / Node 桥接）
│   ├── src/main/assets/         # 规格徽标、词典、第三方许可与元数据
│   └── tests/                   # 回归测试、网盘传输、安全存储与 API 23 兼容校验
├── native/kino-stream-core/     # Rust 流式引擎（tokio + hyper + reqwest + ring cache）
├── shared/                      # 跨端 Kotlin 共享代码、动效 Token 规范与 CatPaw 运行时配置
└── scripts/                     # 自动化打包脚本与 CI 质量/安全门禁
```

- **语言与工具链**：Kotlin 2.5.0（Coroutines）+ Rust 2021 Edition（`kino-stream-core`）
- **媒体内核**：AndroidX Media3 1.11.1 + libmpv 1.1.0 + FFmpeg
- **网络与扩展**：OkHttp 4.12 + jlibtorrent + QuickJS + CatPaw 本地运行时

## 自行构建与质量门禁

仓库通过 GitHub Actions 执行完整的静态门禁、回归测试、API 23 字节码校验与双 ABI 正式包构建。本地可运行以下门禁脚本进行验证：

```bash
# 1. 静态质量与安全门禁（SPDX、无内联正则、安全规范等）
python3 scripts/kino_ci_gate.py

# 2. 核心回归校验（80+ 项架构与行为断言）
python3 android-tv/tests/run_kino_regression_checks.py

# 3. 网盘传输与 Range 预读回归校验
python3 android-tv/tests/run_netdisk_transport_checks.py

# 4. 本地构建 Android TV APK（需配置 Android SDK / NDK / JDK 17 / Kotlin / Rust）
python3 scripts/build_android_tv.py
```

## 免责声明、商标与开源协议

- **开源协议**：本项目源代码遵循 [GNU General Public License v3.0 only (GPL-3.0-only)](LICENSE) 协议开源。衍生自 [MarcoMovie](https://github.com/Pilipala9919/MarcoMovie)，完整上游归属见 [NOTICE](NOTICE)。
- **第三方组件**：所有第三方开源库及其许可声明均收录于 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 并随 APK 分发。
- **商标声明**：应用中用于识别媒体封装与画质/音效规格的标识（包括但不限于 Dolby、Dolby Vision、Dolby Atmos、DTS、HDR10+、IMAX、Blu-ray Disc、Ultra HD、AV1 及各影视评分平台标识）均归各自权利人所有。Kino 与上述机构不存在任何隶属、授权或官方认证关系。
- **使用声明**：本软件仅供个人合法影音播放与技术学习研究使用，请严格遵守当地法律法规并尊重版权。
