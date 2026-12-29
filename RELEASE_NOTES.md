## v0.2.55 (Build 266)

### 蓝光原盘播放稳定、去重与字幕体验升级
- **修复原盘标准音轨 `ArrayIndexOutOfBoundsException` 崩溃**：`BluRayTsPayloadReaderFactory` 为 AC3 等标准音轨补齐 `wrapSafe(...)` 异常隔离封装，彻底消除播放中途 `code=2000` 意外中断。
- **同片多分支原盘智能折叠去重**：`KinoIsoPlanBuilder` 新增分段加权重合度（`weightedClipOverlapPct`）与同片分支识别逻辑，将时长和分段完全一致的多分支克隆列表自动折叠进「其他版本 · 同片分支」，主选集仅保留流配置最丰富的正片版本。
- **原盘 PGS 字幕切换即时生效与 PID 严格对齐**：切换蓝光内嵌 PGS 字幕时自动执行 `-1500ms` 微回退刷新时间轴，消除切换后短暂空白无响应；`KinoMovieTrackFormatter` 优先按 MPLS 声明 PID 严格匹配并将未登记轨道标注为「扩展轨」；起播 2.5 秒内展示「正在解析内嵌字幕」提示。
- **UHD 分片锁定与尾延迟对冲收紧**：`kino-stream-core`（`session.rs`、`fetcher.rs`）移除 4 MiB 反复升档抖动，UHD 稳态锁定 `2 MiB` 分片并将尾延迟对冲收紧至 `2× TTFB`（`900–1800ms`），提升高码率原盘抗抖动能力。
- **ISO 8 秒音轨精简防看门狗误杀**：`MoviePlayer` 为每次 `startExoPrepare` 分配独立 `prepareDiagSeq`，防止 8 秒自动精简重连时被旧的 10 秒 Pre-PMT Watchdog 误杀强切 MPV。

### 直连播放、伪装 HLS 与云盘线路修复
- **恢复扩展源 OkHttp ABI 兼容与快速熔断**：`android-tv/dependencies.json` 将 OkHttp 回调至 `5.3.2`，恢复第三方扩展源 `Dns` 二进制兼容；`CspEngine` 新增 `AbstractMethodError` / `NoSuchMethodError` / `IllegalStateException` / HTTP 5xx 快速熔断，避免失效源拖慢搜索与片库加载。
- **伪装图片头 HLS 分片全面兼容与协议合规**：`KinoHlsPlaylistRewriter` 支持剥离 PNG / JPEG / BMP / WebP / GIF 伪装头；`LocalProxy` 与 `HlsStreamProxy` 新增 `/s.ts` 路由，并在去头后的 `206` 响应自动规范降级为 `HTTP/1.1 200 OK`，解决直连 HLS 打不开或解析卡死问题。
- **百度网盘 `/kaiser` 直连解包接管**：`NetdiskRangeReadAhead` 与 `PlaybackController` 新增百度网盘直链探活与解包，支持接入多车道并行拉流引擎，显著缩短起播首帧耗时。
- **高码率 Remux 零缓冲死锁与 32 位 FLAC 降级**：下调 `DEMANDING_BITRATE_BPS` 至 `20 Mbps` 并在 `TvExoLoadControl` 增加前向缓冲饥饿逃生阀（`<1.5s` 时释放并放行加载），消除 `bufMs=0 + loadPaused=true` 卡死；`KinoAudioPolicy` 为 `audio/flac` 增加 32 位兼容权重，使 TrueHD 可在保持原语言前提下优先切换至轻量 FLAC。

### 首页流畅度、片库切换源与批量筛选交互重构
- **片库切换源首帧即亮、首按即动**：`KinoComposeSourcePickerModal` 移除外层 `isFocusableInTouchMode = true` 抢焦与首帧淡入遮蔽，结合窗口获焦与网格首帧布局就绪回调自动锁定当前源，并取消方向键首次吞事件，彻底消除打开后前两三下按键无反应。
- **首页滚动与重组性能专项优化**：`KinoHomeStateController` 增加观看历史签名缓存并取消无条件 `refreshSerial` 全树重组；`KinoComposeHomeScreen` 在滚动离开首屏后跳过全屏 Hero 大图绘制以消除 GPU 过度绘制；记忆化海报卡与焦点芯片回调及 GPU 档位判断。
- **片库单行顶栏与独立批量筛选浮层**：切分类不再自动展开多排筛选条，按 1 下「下」键直达海报墙；新增黑曜石玻璃 `KinoLibraryFilterOverlay`（点击「筛选」或按遥控器菜单键呼出），支持多维条件零刷新勾选后一次性应用，并在顶栏直接展示已选条件摘要与一键清空。
