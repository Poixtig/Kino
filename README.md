<div align="center">

<br />

<img src="android-tv/src/main/res/drawable-xxhdpi/mm_tv_banner.png" width="320" alt="Kino Android TV Banner" />

<h1>Kino</h1>

<p><strong>面向大屏 Android TV 的 4K 原盘与网盘直连影音播放器</strong></p>

<p>
  <a href="https://github.com/Poixtig/Kino/releases"><img src="https://img.shields.io/github/v/release/Poixtig/Kino?style=flat-square&color=2A2A30&labelColor=0E0E11&label=Release" alt="Release" /></a>
  <a href="https://github.com/Poixtig/Kino/releases"><img src="https://img.shields.io/github/downloads/Poixtig/Kino/total?style=flat-square&color=2A2A30&labelColor=0E0E11&label=Downloads" alt="Downloads" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0--only-2A2A30?style=flat-square&labelColor=0E0E11" alt="License" /></a>
  <a href="#安装与版本选择"><img src="https://img.shields.io/badge/Android%20TV-API%2023%2B-2A2A30?style=flat-square&labelColor=0E0E11" alt="Platform" /></a>
  <a href="#安装与版本选择"><img src="https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-2A2A30?style=flat-square&labelColor=0E0E11" alt="ABI" /></a>
  <a href="#系统架构"><img src="https://img.shields.io/badge/Core-Kotlin%202.5%20%2B%20Rust-2A2A30?style=flat-square&labelColor=0E0E11" alt="Stack" /></a>
</p>

<p>
  <a href="https://github.com/Poixtig/Kino/releases/latest"><strong>下载最新版</strong></a>
  &nbsp;·&nbsp;
  <a href="#核心特性">核心特性</a>
  &nbsp;·&nbsp;
  <a href="#格式与协议支持">格式与协议</a>
  &nbsp;·&nbsp;
  <a href="#遥控器操作指南">遥控器指南</a>
  &nbsp;·&nbsp;
  <a href="#系统架构">系统架构</a>
  &nbsp;·&nbsp;
  <a href="#常见问题">常见问题</a>
  &nbsp;·&nbsp;
  <a href="THIRD_PARTY_NOTICES.md">许可与商标</a>
</p>

<br />

</div>

> [!NOTE]
> **Kino** 是一款专为大屏 Android TV 打造的开源影音客户端，基于 [MarcoMovie](https://github.com/Pilipala9919/MarcoMovie) 衍生重构，采用 **100% Kotlin + Rust** 原生架构（全仓零 Java 生产代码），遵循 **GNU GPL-3.0-only** 开源协议。
>
> Kino 仅作为本地与网络媒体播放工具，**不内置、不提供任何影视资源、订阅源、账号或付费服务**，所有片源与扩展配置均由用户自行管理。

---

## 核心特性

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>4K 蓝光 / DVD 原盘 ISO 零下载直播</h3>
      <p>内置 <code>KinoIsoEngine</code>，直接流式解析 <strong>UDF 2.50 / BDMV MPLS</strong> 与 <strong>ISO-9660 / VIDEO_TS</strong> 目录结构，无需将几十 GB 原盘下载到本地即可即时起播。</p>
      <ul>
        <li>8 MiB 元数据防 OOM 上限，兼顾低内存 32 位设备</li>
        <li>支持多主片播放列表选择、HDMV 音轨解析与伪 ISO 自动回退</li>
        <li>首帧启动看门狗与异常自动降级切换，避免长时间黑屏卡死</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>Media3 + libmpv 双播放内核</h3>
      <p>同时集成 <strong>AndroidX Media3 1.11.1</strong>（配 FFmpeg 6.1.6 解码扩展）与 <strong>libmpv 1.1.0</strong>（mpv 0.42.0 / FFmpeg 9.0.2），按片源特征灵活切换。</p>
      <ul>
        <li>原生支持 4K HEVC / AV1、Dolby Vision / HDR10+ / HDR10</li>
        <li>完整覆盖 TrueHD、DTS-HD MA、E-AC-3、20/24-bit LPCM 等高规格音轨</li>
        <li>ExoPlayer 长播高水位防死锁守卫 + MPV 异步串行切集防阻塞</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>Rust 零 GC 数据面与网盘并发加速</h3>
      <p>独立 Rust 原生引擎 <code>kino-stream-core</code>（<code>tokio</code> + <code>hyper</code> + <code>reqwest</code>）承接高码率滑窗 Range 预读与环形缓存，显著降低 JVM 内存抖动。</p>
      <ul>
        <li>支持 302 CDN 动态 TTL 缓存、403/410 静默重签与单飞解析（Single-Flight）</li>
        <li>自适应多通道 HTTP 206 并发预读，提供稳态 / 爆发 / 救援三档传输策略</li>
        <li>内置网盘链路体检、测速与多账号 Cookie 严格域隔离</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>中性液态玻璃大屏 UI 与 60fps 调优</h3>
      <p>面向高对比度大屏与暗场观影环境打造的统一视觉体系，兼顾层次通透感与电视端帧率稳定。</p>
      <ul>
        <li>全局统一中性暗黑液态玻璃基底（<code>#0E0E11</code> / <code>#16161A</code> / <code>#1E1E22</code> / <code>#F5F5F7</code>）</li>
        <li>内置 47 枚中性液态玻璃画质/音效规格徽标（后台异步预热），保留原生评分标识</li>
        <li>单层渐变头图去离屏合成、弱 GPU 阴影自动降级、高速连按跳过海报淡入</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>智能刮削、在线字幕、弹幕与片头跳过</h3>
      <p>打通影视元数据、外挂字幕与追剧辅助能力，减少遥控器手动操作成本。</p>
      <ul>
        <li>支持 TMDB / IMDb 双语片名清洗、透明 ClearLogo 匹配与多季年份对齐</li>
        <li>多源在线字幕检索与外挂持久化，自动识别 UTF-8 / UTF-16 / GB18030 / GBK</li>
        <li>集成弹幕匹配、云端/社区片头片尾自动跳过及 5 秒一键撤销</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>IPTV 直播与局域网安全伴侣</h3>
      <p>完整的电视直播与局域网手机辅助配置体验，默认遵循最小权限与本地隐私原则。</p>
      <ul>
        <li>三栏透明直播抽屉、实时 EPG 节目进度、一键收藏、多源竞速与 1080i 抗撕裂</li>
        <li>局域网扫码伴侣服务默认关闭、按需启用，退后台或进隐私模式自动停服</li>
        <li>全接口强制 128-bit 配对 Cookie 鉴权（<code>HttpOnly; SameSite=Strict</code>）与局域网白名单</li>
      </ul>
    </td>
  </tr>
</table>

---

## 格式与协议支持

| 类别 | 支持范围 |
| --- | --- |
| **视频封装与原盘** | MKV、MP4、TS、M2TS、FLV、WebM、AVI、BDMV 蓝光原盘 ISO、DVD `VIDEO_TS` ISO |
| **视频编码与动态范围** | H.264 / AVC、H.265 / HEVC、AV1、VP9、MPEG-2、VC-1；SDR、HDR10、HDR10+、HLG、Dolby Vision |
| **音频编码** | Dolby TrueHD / Atmos、Dolby Digital Plus (E-AC-3)、Dolby Digital (AC-3)、DTS-HD MA、DTS、LPCM、FLAC、AAC、Opus |
| **字幕与弹幕** | 内封/外挂 ASS、SSA、SRT、VTT、PGS 图形字幕；自动编码探测（UTF-8 / BOM / UTF-16 / GB18030 / GBK）；兼容弹幕池 |
| **网络与片源协议** | HTTP/HTTPS（支持 Range 并发预读）、HLS (M3U8)、DASH、WebDAV、Emby、主流网盘分享/直连、磁力链接 / BT（jlibtorrent）、IPTV M3U/TXT 直播源 |
| **本地脚本与扩展** | 兼容用户自行导入的 CatPaw（Node 运行时）、Drpy / QuickJS、Python（内嵌 CPython 3.11）与多仓订阅配置 |

---

## 遥控器操作指南

针对标准 Android TV 四键遥控器深度优化，**全程无需依赖传统菜单键（Menu）**：

| 使用场景 | 遥控器按键 | 交互行为 |
| --- | --- | --- |
| **全屏播放中** | `OK / 确认` | 播放 / 暂停（片头自动跳过后 5 秒内按 `OK` 可一键撤销） |
| **全屏播放（无控制栏）** | `↑ 上键` | 一键直达 **选集 / 换源抽屉**（单集电影直达播放控制项） |
| **全屏播放（无控制栏）** | `↓ 下键` | 呼出 / 收起底部播放控制栏与进度条 |
| **全屏播放中** | 短按 `← / →` | 精准单步快退 / 快进 |
| **全屏播放中** | 长按 `← / →`（300ms） | 立即进入丝滑连续快进/快退，居中弹出等宽数字液态玻璃胶囊并压暗底栏 |
| **全屏播放中** | `返回 Back` | 控制栏展开时先收起控制栏；无控制栏时 **2 秒内双击返回** 干净退回详情页 |
| **首页瀑布流** | `返回 Back` | 位于下方海报行时先一键平滑回到顶部头图；已在顶部时 **0 延迟提示“再按一次返回退出 Kino”** |
| **设置页** | `返回 Back` | 焦点在右侧具体设置项时先退回左侧分类栏；在左侧分类栏时再按返回退出设置 |
| **IPTV 直播中** | `OK` / `←` | 不中断播放呼出三栏透明选台抽屉（支持分组切换、频道收藏与 EPG 查看） |

---

## 安装与版本选择

前往 **[GitHub Releases](https://github.com/Poixtig/Kino/releases/latest)** 下载对应架构的正式版 APK。

> [!TIP]
> 不确定设备架构时，优先安装 **`arm64-v8a`** 版本；若系统提示“应用未安装”或设备为较早期的 32 位电视系统，再改用 **`armeabi-v7a`** 版本。

| 安装包 | 架构 | 适用设备 | 特点 |
| --- | --- | --- | --- |
| `Kino-vX.Y.Z-arm64-v8a-tv.apk` | **64 位 ARM64** | 绝大多数近几年发布的 64 位 Android TV / 电视盒子 | **首选推荐**：完整 64 位地址空间、零拷贝硬解与更佳大文件缓存表现 |
| `Kino-vX.Y.Z-armeabi-v7a-tv.apk` | **32 位 ARMv7** | 仅支持 32 位 ABI 的电视或入门级盒子 | 针对 192 MB Dalvik 堆限制做了专项池化与防 OOM 约束 |

- **最低系统要求**：Android 6.0（API 23）及以上。
- **完整性校验**：每个版本均同步发布 `.sha256` 校验文件，安装前可核对摘要。
- **应用内更新**：内置自托管多镜像自动更新（基于 `android-tv.json`），支持在设置页一键检查并升级新版本。

---

## 系统架构

```mermaid
flowchart LR
    UI["Android TV 大屏交互层\n(纯 Kotlin · 中性液态玻璃 · DPAD 导航)"]
    CTRL["播放与会话编排\n(PlaybackController · 字幕 · 弹幕 · 跳过)"]
    ISO["KinoIsoEngine\n(UDF 2.50 / BDMV / ISO-9660)"]
    RUST["Rust 数据面 (kino-stream-core)\n(零 GC 环形缓存 · 滑窗 Range 预读)"]
    PLAYER["双播放内核\n(Media3 1.11.1 + libmpv 1.1.0)"]
    SRC["片源与元数据层\n(WebDAV · Emby · 网盘 · IPTV · TMDB)"]

    UI --> CTRL
    UI --> SRC
    CTRL --> PLAYER
    CTRL --> ISO
    ISO --> RUST
    SRC --> RUST
    RUST --> PLAYER
```

<details>
<summary><strong>展开查看仓库目录结构与技术栈明细</strong></summary>

```text
Kino/
├── android-tv/                  # Android TV 主工程（纯 Kotlin，0 Java 生产代码）
│   ├── src/main/kotlin/         # 大屏 UI、焦点导航、双内核播放器、ISO/IPTV/网盘/字幕引擎
│   ├── src/main/cpp/            # 超薄 C FFI 胶水（QuickJS / Python 桥接）
│   ├── src/main/assets/         # 47 枚中性液态玻璃规格徽标、词典与第三方许可文本
│   ├── src/main/res/            # 品牌图标、16:9 TV Banner 与资源配置
│   └── tests/                   # 回归断言、网盘传输、账号隔离、安全存储与 API 23 校验
├── native/kino-stream-core/     # Rust 2021 流式引擎（tokio + hyper + reqwest + dashmap）
├── shared/                      # 跨端共享 Kotlin 模块、动效 Token 规范与 CatPaw 运行时（含 node_bridge.c）
└── scripts/                     # 自动化构建打包脚本（build_android_tv.py）与 CI 安全质量门禁
```

- **核心语言**：Kotlin 2.5.0（Coroutines）+ Rust 2021 Edition（生产代码零 `unsafe` / `unwrap` / `panic!`；单元测试使用 `unwrap`/`expect`）
- **播放与解码**：AndroidX Media3 1.11.1、ExoPlayer FFmpeg 6.1.6、libmpv 1.1.0（mpv 0.42.0 / FFmpeg 9.0.2）
- **网络与协议**：OkHttp 4.12、Rust `hyper`/`reqwest`/`rustls`、FrostWire `jlibtorrent`、QuickJS

</details>

---

## 自行构建与质量门禁

本项目通过 GitHub Actions 自动化执行静态门禁、回归测试、API 23 字节码兼容校验与双 ABI 正式包发布。

<details>
<summary><strong>展开查看本地门禁脚本与构建命令</strong></summary>

```bash
# 1. 静态质量与安全门禁（SPDX、无内联正则、隐私脱敏与安全基线）
python3 scripts/kino_ci_gate.py

# 2. 核心回归校验（架构、播放、刮削与交互断言）
python3 android-tv/tests/run_kino_regression_checks.py

# 3. 网盘传输、滑窗预读与看门狗回归校验
python3 android-tv/tests/run_netdisk_transport_checks.py

# 4. 账号隔离、安全存储与 API 23 回调兼容校验（需 JDK 17）
python3 android-tv/tests/run_netdisk_account_isolation_checks.py
python3 android-tv/tests/run_secure_storage_checks.py
python3 android-tv/tests/run_api23_callback_checks.py

# 5. 构建双 ABI Android TV APK（需配置 Android SDK / NDK / JDK 17 / Kotlin / Rust）
python3 scripts/build_android_tv.py
```

</details>

---

## 常见问题

<details>
<summary><strong>为什么安装打开后里面没有影片？</strong></summary>

Kino 是纯粹的开源播放器客户端，不内置任何影视片源、订阅链接或网盘账号。你可以在设置页中自行添加 WebDAV、Emby、本地存储、IPTV 直播列表或兼容的外部片源配置。

</details>

<details>
<summary><strong>播放 4K 蓝光原盘或高码率网盘影片卡顿怎么调优？</strong></summary>

1. 优先确认已安装与设备匹配的 `arm64-v8a` 版本；
2. 针对复杂封装、特效 ASS 字幕或部分蓝光原盘，可在播放设置中切换 **Media3（ExoPlayer）** 与 **libmpv** 内核对比体验；
3. 在设置页「网络与播放」中可按带宽情况调整网盘传输模式与预读缓冲时长，或使用内置的网盘链路体检排查线路速度。

</details>

<details>
<summary><strong>手机扫码局域网配置连不上怎么办？</strong></summary>

1. 请确认手机与电视处于**同一局域网 / 同一 Wi-Fi 网段**（路由器未开启 AP 隔离）；
2. 出于隐私与安全考虑，伴侣服务默认关闭且离开前台会自动停服，请在电视端保持扫码配置弹窗处于前台显示状态后再用手机访问。

</details>

---

## 开源协议、商标与免责声明

- **开源协议**：本项目源代码遵循 **[GNU General Public License v3.0 only (GPL-3.0-only)](LICENSE)** 协议开源。基于 [MarcoMovie](https://github.com/Pilipala9919/MarcoMovie) 衍生重构，完整上游版权与归属说明见 **[NOTICE](NOTICE)**。
- **第三方开源组件**：所有引入的第三方库、解码器及 Rust crates 许可清单均完整收录于 **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**，并随发布 APK 一并分发。
- **商标声明**：应用中用于识别媒体编码规格或公开评分来源的标识（包括但不限于 Dolby、Dolby Vision、Dolby Atmos、DTS、HDR10+、IMAX、Blu-ray Disc、Ultra HD、AV1 及各影视评分平台标识）均归各自权利人所有。本项目与上述任何公司、标准组织或平台不存在隶属、赞助或官方认证关系。
- **使用声明**：本软件仅供个人合法本地/局域网影音播放与开源技术交流使用，请严格遵守所在地区法律法规并尊重版权。
