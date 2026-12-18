## Kino v0.1.63 (Build 172)

- **4K 蓝光原盘（ISO）锯齿卡顿与队头阻塞修复**：
  - 将 `/kaiser` 夸克/UC 直链解包（附带 Cookie/UA/Referer 与 2 字节 Range 探测）扩展至蓝光/DVD ISO 资源，绕过爬虫本地代理的单连接队头阻塞，直接接入 Kino `ParallelIsoPrefetchInputStream` 多通道并行拉流（解决 `dl-pc-zb-j.drive.quark.cn` 等高码率 4K 原盘反复 10~15 秒停顿再冲高的锯齿卡顿）。
  - `KinoIsoEngine` 底层直连客户端强制 `HTTP/1.1` 多连接并行（避免 HTTP/2 单 TCP 流队头阻塞），并将分片粒度由 `2 MiB` 细化至 `1 MiB`、投机对冲重试阈值由 `3.5s` 收紧至 `2.0s`，且在协程取消时立即中止慢连接 OkHttp `Call` 释放带宽。
- **在线搜索字幕全面重构（TMDB 纠错式交互 + 双可用字幕源）**：
  - 替换已失效的旧字幕源（`rest.opensubtitles.org` Cloudflare 403 / `api.assrt.net` 503），切换为实测可用的 **迅雷字幕源（Xunlei Oracle）** 与 **OpenSubtitles v3** 并发检索，并支持按视频时长自动匹配打分与「时长吻合」标识。
  - 新增 `TvOnlineSubtitleDialog` 液态玻璃交互弹窗：支持遥控器/手机扫码（`TvQrInputHelper`）修改片名关键词与手动触发搜索，提供「全部 / 简体 / 繁体 / 双语 / 英文」语言筛选胶囊及结构化候选卡片（显示来源、语言、格式、时长吻合度），选中即下载并自动挂载。
  - 字幕菜单针对仅含 0 条或 1 条内封字幕的原盘自动提示「本片源仅含 1 条内封字幕 · 可在线搜字幕」，方便快速补充多语种外挂字幕。
- **蓝光 ISO 外挂字幕挂载修复**：
  - 修复 `MoviePlayer.addExternalSubtitle()` 在蓝光原盘模式下错误回传原始 `.iso` URI 导致挂载外挂字幕后播放中断的问题，改为保留 `activeIsoMountedUrl` 挂载地址，并将新挂载的外挂字幕自动设为默认并清除旧字幕轨覆盖，确保下载后立即生效。
