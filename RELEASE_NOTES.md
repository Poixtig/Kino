## v0.2.2 (Build 213)

### Jetpack Compose Phase D — Live TV, Favorites & Local Drive Completion
- **Compose Live TV (`KinoComposeLiveScreen` & `KinoComposeLiveBridge`)**: Upgraded Android TV Live TV browsing to a two-pane obsidian Compose layout with a `focusRestorer` group rail, multi-source strip, and 3-column spring-physics channel grid with tabular channel indices (`001`), stream counts, and search/refresh/group-management actions.
- **Compose Favorites & Local Drive (`KinoComposeCollectionScreens`)**: Migrated Android TV Favorites (`我的收藏`) and Local USB/Storage Drive (`本地硬盘`) to 5-column `focusRestorer` Jetpack Compose poster walls reusing `TvComposePosterCard` with spring focus, specular rims, drive filter pills, and cloud-sync/scan controls.

## v0.2.1 (Build 212)

### Jetpack Compose Phase C — Detail Screen & Player HUD Overlay
- **Compose Detail Screen (`KinoComposeDetailScreen` & `KinoComposeDetailBridge`)**: Added a full Jetpack Compose Android TV detail view with a full-bleed `Crossfade` backdrop stage, staggered `AnimatedContent` header metadata and ratings pills, spring-physics action rail, `focusRestorer` source-candidate and playback-line shelves, and a 5-column episode grid with All / Unwatched / Watched filter tabs, sort toggle, and obsidian watch-progress bars.
- **Compose Player Telemetry & Live Subtitle Drawer (`KinoComposePlayerHud`)**: Mounted a lightweight Compose overlay cleanly above the native hardware `SurfaceView` (preserving zero-drop 4K HDR / ISO playback), featuring a monochrome `Canvas` bitrate sparkline capsule and a slide-over live subtitle size/offset/style drawer synced directly to `Prefs`.

## v0.2.0 (Build 211)

### Jetpack Compose Phase B — Core Browsing Overhaul (Home, Library & Global Search)
- **Shared Compose TV Browsing Kit**: Added `KinoComposeBrowsingComponents` with `KinoPosterImage` (reusing the multi-tier disk/memory `ImageLoader` with smooth alpha fade-in), `TvComposePosterCard` (spring-physics D-pad focus scaling, flowing specular highlight rim with zero shadow elevation, tabular-numeral badges, and watch-progress bar), `TvComposeFilterChip`, and `TvComposeHeroStage` (`Crossfade` full-bleed backdrop + staggered `AnimatedContent` typography).
- **Compose Home & Source Library (`KinoComposeHomeScreen`)**: Unified the cinema Hero stage, horizontal curated shelves (Continue Watching, Hot Dramas, Movies, Anime, Variety), and multi-column Source Library grid inside a single 60fps obsidian `LazyColumn` with native `focusRestorer` memory on every shelf and category tab strip, live Hero preview when focusing shelf cards, and seamless `HomeDock` navigation.
- **Compose Global Search (`KinoComposeSearchScreen`)**: Upgraded TV Global Search to a two-pane Compose layout with spring-focus A-Z/0-9 Pinyin keyboard, Pinyin candidate and recent-query strips, live animated search progress bar, `focusRestorer` source filter pills with `tnum` hit counts, and a 4-column poster wall.

## v0.1.99 (Build 210)

- Jetpack Compose 阶段 A 基座打通：自研 Python + kotlinc 2.5.0 构建管线正式接入 `kotlin-compose-compiler-plugin-embeddable-2.5.0` 与 Jetpack Compose 1.7.8 核心运行时（全量 SHA-256 锁定），构建无继承侵入的 `KinoComposeHostBridge` 生命周期桥接层。
- 建立统一 `KinoComposeTheme` 与 `TvObsidianFocusSurface`：原生物理弹簧焦点（`spring`）、流光镜面纯白边线、珍珠白反色、等宽数字（`tnum`）与 `elevation = 0.dp` 零光晕防烧屏规范。
- 首个完整 Compose TV 模块上线：软件更新中心（`KinoComposeUpdateScreen`）全面切换至 Jetpack Compose 渲染，支持平滑弹簧进度条、遥控器物理焦点回弹与零闪烁实时状态刷新。

## v0.1.98 (Build 209)

- 字幕字体智能子集瘦身：将内置思源黑体可变字体裁剪至 10,107 个核心字幕字符（完整覆盖 GB2312 简体、Big5 一级常用繁体、日文假名及英数标点），完整保留 `300..800` 无级字重调节能力，同时使安装包体积直降约 7.3 MiB。
- 前端彻底去品牌化与去 Logo：移除更新中心、冷启动画面、手机伴侣网页顶栏的 Logo 图标，并清理设置页、扫码传源页与日志导出页前端界面中的所有 Kino 文案。
- 冷启动窗口底色同步对齐纯黑曜石影院基色（`#08090D`）。

## v0.1.97 (Build 208)
- **Live TV Screen & Channel Monograms (`TvV17LiveScreen`, `KinoLiveDrawerChannelUiSupport`)**: Fixed white-on-white focused group indicator dot; unified LIVE/favorite badges, inspector actions, group pills, channel cards, error card, and monogram avatars onto anti-blooming Obsidian Glass + Pearl-White invert tokens (`elevation = 0f`, `tnum` on status/group counters); added `2dp` white D-pad focus border on live search input.
- **Live Import & Gateway Dialogs (`KinoSourceLiveImportDialogs`)**: Added `2dp` white D-pad focus borders on udpxy/EPG/M3U inputs, replaced greenish-grey backgrounds and blue summary text with Obsidian Glass + monochrome tokens.
- **First-Play Guide & Animated Stage (`TvAppleGuideStageView`, `TvFirstPlayGuideOverlay`, `KinoFirstPlayGuideUiSupport`)**: Fixed two white-on-white text bugs in animated keyboard keys and floating dock callout pills; removed `18dp` card elevation and orange/purple/cyan accents; unified guide buttons to Obsidian Glass + Pearl-White invert; replaced legacy `"片源"` wording with `"来源"`.

## v0.1.96 (Build 207)

- 弹幕设置面板（`DanmuSettingsPanel`）升级为曜石影院玻璃体系：清除发灰卡片/胶囊底色与杂色错误提示，统一聚焦珍珠白反色 + `2dp` 纯白描边。
- 详情页全源搜索弹窗（`TvDetailAllSourceSearchDialog`）移除结果卡片 `6dp` 投影光晕与灰蓝背景，升级为深邃曜石玻璃卡片与珍珠白反色胶囊，搜索计数启用等宽数字（`tnum`）。
- 修复云同步（`CloudSyncDialog`）与 TMDB 设置（`KinoTmdbSettingsDialog`）输入框在电视端缺少焦点边框的交互盲区，补齐 `2dp` 纯白聚焦描边并清除彩色状态杂色。
- 缓存清理弹窗（`TvCacheManager`）与播放画质筛选胶囊（`KinoVideoFilterDialogUiSupport`）全面对齐曜石玻璃与珍珠白反色规范，缓存体积与明细启用等宽数字（`tnum`）。

## v0.1.95 (Build 206)

- 修复「手机全局伴侣」扫码弹窗中「切换网卡地址」与「关闭」按钮遥控器切换焦点无视觉反馈的问题，统一升级为曜石影院玻璃 + 聚焦珍珠白反色。
- 修复「自定义导航」弹窗中实时预览框与扫码卡片边框参数顺序颠倒导致边线未渲染的 Bug，清理蓝灰杂色并统一为极简黑白曜石玻璃规范。
- 统一「播放工具栏排序」「外观工坊」「崩溃日志上报」「扫码输入」及「账号与网盘」面板为 Apple TV+ × Infuse 曜石玻璃 + 2dp 纯白聚焦光边体系，同步修正崩溃日志弹窗中的旧文案称谓。

# v0.1.94 (Build 205)

## 修复与优化（阶段七：片库筛选、来源管理、移动硬盘、收藏与刮削/字幕弹窗）
- **修复片库筛选选中项白字白底不可见 Bug（`KinoInlineFiltersPolicySupport` & `InlineFilters`）**：原先已选筛选胶囊在失焦后会呈现白色文字叠在浅白底色上，现已修复为静息曜石高透玻璃 + 清晰高光边线 + 珍珠白粗体字，聚焦态统一为珍珠白反色 + 2dp 纯白描边（全程 `elevation = 0f`），并同步清除旧版灰蓝底色与「片源筛选」旧称谓。
- **修复移动硬盘页静态时钟不更新并统一视觉（`TvLocalDriveScreen` & `KinoLocalDriveUiSupport`）**：将顶部写死的静态时钟替换为支持等宽数字（`tnum`）的全局时钟组件；移除旧版紫色描边与灰蓝空态卡片，全部胶囊按钮升级为曜石玻璃 + 聚焦珍珠白反色。
- **来源与订阅管理页深度精修（`SourcePicker`）**：清除遗留橄榄黄提示横幅、发灰半透明标签与「片源」旧文案，统一升级为曜石玻璃 + 2dp 纯白聚焦光边与珍珠白反色。
- **收藏页、TMDB 刮削与在线字幕弹窗统一（`TvV17MineScreen`、`TvSeriesScrapeDialog`、`TvOnlineSubtitleDialog`）**：移除旧版青蓝当前标色与发灰候选卡片聚焦底色，收藏计数启用等宽数字（`tnum`），输入框与候选列表全面对齐曜石影院极简黑白规范。

# v0.1.93 (Build 204)

- **修复睡眠定时警告条「+15 分钟」失焦白字白底隐身 Bug**：静息态切换为深邃曜石玻璃底 + 细边与白色文字，聚焦态保持珍珠白反色，同时开启倒计时等宽数字（`tnum`）并消除冗余阴影。
- **跳过片头/片尾倒计时胶囊质感统一**：移除遗留绿色底色与阴影光晕，统一为 Apple TV+ 曜石玻璃 + 珍珠白反色风格，倒计时数字启用等宽排版（`tnum`）。
- **软件更新页焦点防丢修复与视觉升级**：修复点击「重新检查」隐藏次按钮时焦点意外丢失的问题；移除底部设置条发绿底色与发灰按钮，全面升级为曜石影院玻璃卡片与聚焦珍珠白反色，下载进度百分比开启等宽数字。
- **来源管理卡片、搜索收起气泡与第三方扩展弹窗统一**：来源卡片告别发灰半透明底色，升级为深邃曜石玻璃 + `2dp` 纯白聚焦光边；移除搜索提示气泡阴影光晕；移除第三方扩展弹窗聚焦蓝底，升级为曜石玻璃与珍珠白反色按钮。
