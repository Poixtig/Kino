# 第三方组件、许可与商标声明

**Kino** 是基于 [Marco Movie](https://github.com/Pilipala9919/MarcoMovie)（作者：Pilipala）衍生的开源项目，遵循 `GPL-3.0-only`。以下第三方组件保留其各自版权与开源许可，不归属于本项目作者原创。

## 1. Android TV 核心与第三方依赖

| 组件 | 说明与许可记录 |
| --- | --- |
| AndroidX Media3、Guava、Kotlin 及相关依赖 | `android-tv/media-dependencies.json`；完整许可及声明见 `android-tv/src/main/assets/media-third-party-notices.txt` |
| libmpv (`dev.jdtech.mpv:libmpv:1.1.0` / mpv / FFmpeg) | MIT（封装库）及 LGPL-2.1-or-later / GPL-2.0-or-later（随上游构建配置）；上游项目 [mpv-player/mpv](https://github.com/mpv-player/mpv) |
| OkHttp 4.12.1 / Okio 3.18.2 | Apache-2.0；`android-tv/src/main/assets/third-party-notices.txt` |
| Gson 2.15.0、jsoup 1.24.1、kotlinx-coroutines 1.11.0 及其他接口依赖 | Apache-2.0 / MIT；`android-tv/dependencies.json` 与 `android-tv/src/main/assets/source-engine-third-party-notices.txt` |
| QuickJS 及 Java/Android Wrapper (`3.2.3`) | `android-tv/src/main/assets/js-host/quickjs.LICENSE`、`quickjs-wrapper.LICENSE` |
| CryptoJS、JSONPath | `android-tv/src/main/assets/js-host/` 中对应 LICENSE 文件 |
| libtorrent / FrostWire jlibtorrent | `android-tv/torrent-dependencies.json` 与 `android-tv/src/main/assets/torrent-third-party-notices.txt` |
| ZXing core 3.5.4 | Apache-2.0；`android-tv/src/main/assets/zxing-LICENSE.txt`、`zxing-NOTICE.txt` |
| Rime 简体拼音词典、Unicode Unihan 数据 | `android-tv/src/main/assets/search/` 中许可及 provenance 清单 |
| Glasswork | [kubai087/glasswork](https://github.com/kubai087/glasswork)，MIT，许可副本见 `android-tv/src/main/assets/glasswork-LICENSE.txt` |
| Anime4K 着色器许可副本 | [bloc97/Anime4K](https://github.com/bloc97/Anime4K)，MIT，许可副本见 `android-tv/src/main/assets/shaders/ANIME4K-LICENSE.txt` |

固定依赖版本和摘要用于构建复核。本文件在构建 APK 时由 `scripts/build_android_tv.py` 随包复制到 `assets/THIRD_PARTY_NOTICES.md`，连同 `assets/` 内各第三方许可文本一并分发。运行时由用户自行载入的外部片源或脚本扩展不随本仓库分发，其权利和内容不由本清单覆盖。

## 2. 原生解码组件

FFmpeg 6.1.6（LGPL-2.1-or-later / GPL 许可副本随包附带）、Media3 解码适配以及 `assets/decoder-licenses/` 中归档的 `cpu_features`、Abseil（Apache-2.0）、libgav1、libvpx（BSD 许可及专利声明）。实际 TV 发布包 `decoder-dependencies.json` 提取 `libffmpegJNI.so`；完整许可文本随 APK 保存在 `android-tv/src/main/assets/decoder-licenses/`。

## 3. Rust 流式数据面（`native/kino-stream-core`）

`kino-stream-core` 本身采用 `GPL-3.0-only` 许可，构建时静态链接以下开源 Rust crates（声明于 `native/kino-stream-core/Cargo.toml`；仓库当前未提交 `Cargo.lock`，实际解析版本以构建时生成的锁文件为准）：

- `tokio`、`hyper`、`hyper-util`、`http-body-util`、`bytes`、`dashmap` — MIT
- `reqwest`、`futures-util`、`jni`、`serde`、`serde_json` — MIT OR Apache-2.0
- `rustls` / `webpki-roots`（经由 `reqwest` `rustls-tls-webpki-roots` 特性引入）— Apache-2.0 / ISC / MIT / MPL-2.0

## 4. 本地脚本解释器与 CatPaw 运行时

- **内嵌 CPython `3.11.17-0`**（`com.chaquo.python.target`，PSF-2.0 / OpenSSL，由 `scripts/build_python_android.py` 按固定 SHA-256 拉取打包），以及以下纯 Python 依赖：
  - `requests 2.32.3`（Apache-2.0）、`urllib3 2.2.3`（MIT）、`certifi 2024.08.30`（MPL-2.0）、`idna 3.10`（BSD-3-Clause）、`charset-normalizer 3.4.0`（MIT）、`soupsieve 2.6`（MIT）、`pyaes 1.6.1`（MIT）。
- **CatPaw / nodejs-mobile 18.20.4**：来自官方发布归档并由构建脚本固定 SHA-256 校验，许可文件见 `shared/catpaw/node-mobile-LICENSE.txt`。应用自有的宿主与原生桥接代码采用 `GPL-3.0-only`。用户自行导入的 CatPaw 扩展包不随应用再分发。

## 5. 品牌资产与第三方商标归属声明（Trademark Notice）

- **项目自有品牌资产**：Kino 的应用图标、桌面横幅与界面动效均为本项目原创设计，不包含任何第三方影视海报或未授权字体（界面文字使用系统自带字体）。
- **媒体规格与评分平台标识（非背书声明）**：应用中用于识别用户自有媒体文件编码规格或展示公开评分来源的标识与名称——包括但不限于 **Dolby、Dolby Vision、Dolby Atmos、Dolby TrueHD、Dolby Digital、Dolby Digital Plus**（Dolby Laboratories 商标）、**DTS、DTS-HD Master Audio**（DTS, Inc. / Xperi 商标）、**HDR10+**（HDR10+ Technologies, LLC 商标）、**IMAX**（IMAX Corporation 商标）、**Blu-ray Disc、Ultra HD Blu-ray**（Blu-ray Disc Association 商标）、**Ultra HD**、**AV1**（Alliance for Open Media 商标），以及 **豆瓣、IMDb、TMDB、Rotten Tomatoes、Metacritic** 等——均归各自权利人所有。
- 本项目与上述任何公司、标准组织或平台均**不存在隶属、赞助、授权或官方认证关系**；相关标识仅作媒体技术参数与信息来源的描述性识别（nominative use）。`GPL-3.0-only` 版权许可不授予任何第三方商标使用权。
