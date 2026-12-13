## Kino v0.0.75 更新内容

### 蓝光 ISO 解析与播放优化
- **MPLS + CLPI 双重流信息解析**：修正 `KinoIsoEngine` 对蓝光 `STN_table` 中 `stream_type`（1/2/3/4）及副音轨（`numSecondaryAudio`）的 PID 解析，并新增 `BDMV/CLIPINF/*.clpi` `ProgramInfo` 回退补全，完整识别 TrueHD、DTS-HD MA、LPCM、AC-3 与 PGS/TextST 图形字幕语言及编码。
- **ISO 播放起播提速与内核路由**：收敛 MPV 探测参数（`probesize=12MB / analyzeduration=4s`），降低蓝光原盘首帧等待时间；`HttpRangeIsoReader` 在 4 MiB 内存封顶内支持双块前向预读（`+1/+2`）；`.iso` 片源除强制系统播放器外统一优先走 MPV 内核，彻底解决 ExoPlayer 无法解复用 PGS 字幕的问题。

### 音轨与字幕读取智能升级
- **动态增量重选**：修复 `MpvPlayer` 仅在首个 `track-list` 事件执行一次选轨导致晚到达的 PGS 字幕与高清音轨未被自动选中的问题；在 `initNativeMpv` 中同步下发原生 `alang` / `slang` / `subs-fallback` 偏好。
- **视障/口述影像音轨精准过滤**：读取 MPV `visual-impaired` 与 `hearing-impaired` 标记，并在 `MoviePlayer` 中结合 `C.ROLE_FLAG_MAIN` 及 PID 匹配元数据，避免自动选中口述影像/评论副轨，同时在列表中清晰标注。

### 媒体徽章与电视端体验取优
- **统一 Obsidian 单色媒体徽章**：内置 MIT 协议 Obsidian 媒体徽章资源包，详情页规格栏与播放页片头 OSD 统一渲染 4K、Dolby Vision、HDR10+、Dolby Atmos、TrueHD、DTS-HD MA、5.1/7.1、BluRay/REMUX、HEVC/AV1 等高清图标。
- **内核预热与 TV 播放行为**：新增“内核预热”（默认开启，后台预加载解码器与本地原盘代理）、“进详情页自动播放”开关，并将“去除 m3u8 插播广告”默认开启。
