## v0.2.28 (Build 239)
- **Playback HUD Cinema Restoration & Deterministic TV Remote Control**:
  - Restored the artistic ClearLogo title (`KinoClearLogoTitle`) synced from `TvClearLogoResolver` and official cinema media-spec badges (`KinoObsidianBadges` / `KinoComposeOfficialSpecBadge`: 4K, Dolby Vision, HDR10+, Atmos, DTS-HD MA, Blu-ray, HEVC, etc.) on the top playback HUD with cleaner Apple TV+ / Infuse layout proportions.
  - Added a deterministic native `KeyEvent` state machine (`KinoComposePlayerHudBridge.dispatchTvKey`) covering Timeline scrubbing, Toolbar pill navigation (with auto-scroll), and Error recovery actions, routed directly from `KinoPlaybackKeyDispatcher` so every playback HUD button highlights on Frame 0 and responds immediately on the first DPAD / OK press.
- **Unmistakable Exit Playback & Exit App Focus Feedback**:
  - Upgraded double-back exit playback to a 2.8s window with a high-contrast obsidian-pearl HUD confirmation capsule (`再按一次「返回」退出播放`) and tactile back sound feedback.
  - Sharpened focused vs. unfocused contrast on `ModalPillButton` and `DeterministicModalPill` (pure white active pill + dark ink + crisp border + 1.06x scale vs. muted dark rest pill) and unified `ACTION_DOWN` confirm handling in `KinoComposeAppRoot.showConfirm` so exit/confirmation buttons are unmistakable and never miss an OK press.
- **Global TV Remote Button Responsiveness Across Modals & Screens**:
  - Extended `Modifier.tvConfirmKey` to cover `DPAD_CENTER`, `ENTER`, `NUMPAD_ENTER`, and `BUTTON_A`, and added deterministic `tvConfirmKey` + Dialog window focus handoff across manual scrape (`KinoComposeScrapeModal`), all-source search, history/favorites, live channel drawer, and top navigation bar.

## v0.2.27 (Build 238)
- **Full Single-Track Jetpack Compose UI & Pure Compose PlayerChrome HUD**: Retired legacy Android View trees across all screens (~9,500+ LOC removed) and upgraded the full playback HUD (`PlayerChrome`) to pure Jetpack Compose layered cleanly above native hardware video surfaces and danmaku canvas.
- **Modular SQLite WAL Data Layer v2 (`kino_app.db`, 9 Indexed Tables)**: Replaced monolithic `SharedPreferences` JSON blobs with indexed SQLite WAL tables (`KinoDatabase`) covering watch history, favorites, intro/outro skip markers, search history, series scrape overrides, subtitle/audio track memory, and TTL KV cache—with automatic lossless one-time migration and full WebDAV/backup sync.
- **Zero-RecyclerView Cleanup & Real Kotlin Domain Subpackages**: Removed all legacy `RecyclerView` adapters and dead view branches; extracted `MainActivity` (lifecycle/startup/stage coordinators) and `PlaybackController` (video-output/surface listeners) into clean domain subpackages (`app/`, `playback/`, `live/`, `danmu/`, `backup/`, `scrape/`, `search/`, `source/`).
- **Immutable `StateFlow` UI Bridges & Zero-Warning Rust Stream Core**: Converged Home, Detail, Search, and Player HUD Compose bridges onto `MutableStateFlow` / `StateFlow` + `collectAsState()`; upgraded core dependencies (Compose 1.12.1, Lifecycle 2.9.4, OkHttp 5.5.1, `kotlinx.serialization` 1.13.0, Rust `moka` 0.12 + `reqwest` 0.13, opt-in QuickJS-NG 1.1.4) and cleared all compiler warnings in `kino-stream-core` across both ABIs.

## v0.2.26 (Build 237)
- **Deterministic TV DPAD Key State Machine for All Popups & Playback Menus**: Routed `DPAD_UP / DOWN / LEFT / RIGHT / CENTER / BACK` directly through `TvRemoteDialog.dispatchKeyEvent` across `KinoComposePlayerBubble` (playback lines, subtitles, audio tracks, danmu, speed, aspect ratio, skip intro, more, Blu-ray episodes) and `KinoComposeSystemToolModals` (same-source movie series, season picker, update channel, confirmation dialogs, runtime logs) so every popup highlights the active item on Frame 0 and responds on the first remote press regardless of Android 14 Touch Mode.
- **TV Settings Split-Pane Focus Architecture Overhaul**: Upgraded `KinoComposeSettingsScreen` to a deterministic 2-pane native DPAD state machine with per-category row key memory, smooth auto-scroll, crisp white pill focus cards (zero clipping/scale overflow), and automatic focus restoration after toggles or modal dialogs.
- **Global Window-Focus Restoration & Lightweight Focus Diagnostics**: Wired `MainActivity.onWindowFocusChanged(true)` to notify active Settings and Detail screens on dialog dismiss, and added lightweight `TvFocusDiag` logging.

## v0.2.25 (Build 236)
- **Instant Frame-0 White Focus & Zero Clipping Across ALL TV Popups & Player Menus**:
  - Removed `requestFocusFromTouch()` (which forced Android 14 Dialog windows into Touch Mode) and added `TvRemoteDialog.onWindowFocusGained` to request real Compose focus the exact moment the Dialog window gains OS input focus.
  - Upgraded `KinoComposePlayerBubble` (covering playback `线路`, `字幕`, `音轨`, `弹幕`, `倍速`, `画面比例`, `跳过片头`, `更多`, and Blu-ray playlist menus): removed focus-trapping outer/inner `.clickable(...)` containers, removed `1.02f` row scale overflow, added `LazyColumn` padding, and wired instant white-pill focus highlight on the active item.
  - Wired `onWindowFocusGained` + instant active-item white-pill highlight + zero bottom clipping across all `AppDialog` modals (`同源系列影片`, `选择季数`, `退出应用`, `软件更新方式`, `运行日志`, and `更多` submenus).

## v0.2.24 (Build 235)
- **Root-Cause TV Dialog Focus Fix (`InputMode.Keyboard` + `FOCUS_AFTER_DESCENDANTS`)**: Switched newly opened Compose TV dialogs (`同源系列影片`, `选择季数`, `退出应用`, `软件更新方式`, `选集`, `运行日志`) out of Android's initial Touch Mode via `LocalInputModeManager.requestInputMode(InputMode.Keyboard)` + `getChildAt(0).requestFocusFromTouch()` (removing wrapper `ComposeView` focus stealing), and aligned `ModalListRow` / `ModalPillButton` with `hasFocus` + `tvConfirmKey` so initial focus highlights immediately on open.
- **Compose Runtime Log Modal**: Migrated Settings `运行日志` on TV to the unified opaque dark obsidian Compose modal with scrollable monospace log viewer and symmetrical 3-button footer (`扫码导出` / `清空记录` / `关闭`) auto-focused on open.
- **Neutral Dark Obsidian Glass**: Removed the blue tint from `LiquidGlassPanelBrush` (`#16181D -> #0D0F13`, 98% opaque) for crisp contrast and zero background bleed-through.

## v0.2.23 (Build 234)
- **Global TV Modal Focus, Zero Clipping & Opaque Liquid Glass**: Fixed initial focus loss across `选择季数`, `退出`, `软件更新`, and all standard TV dialogs via window-show focus handoff + guarded focus retry loop; removed horizontal focus scale overflow on `ModalListRow` and added `LazyColumn` / button row padding to eliminate focus pill cropping; darkened `LiquidGlassPanelBrush` and `LiquidGlassScrim` to stop background text bleed-through.
- **Same-Source Movie Series Picker ("系列合集")**: Extended same-source discovery on the detail screen to movies—when sibling installments exist on the same source, displays a **`系列合集`** action pill and **`同源系列影片`** switcher popup ordered by installment number and year.
- **Playback Episode Picker Freeze & Focus Fix**: Removed focus-trapping clickable containers in `KinoComposeEpisodePickerModal`, added window-show focus handoff + retry loop, and throttled uncached per-episode TMDB lookups & still decode resolution during live playback so opening the episode picker while playing responds instantly without freezing.
- **Smart TMDB Scraping & Disambiguation**: Inspects episode filenames (`S01E01` / `第01集` / embedded 4-digit year) to anchor TV vs Movie type and year before searching (`幕府将军` 2024 TV vs 1980 Movie); fixes cross-script TMDB matching (`星期三` -> `Wednesday`) and multi-season year spans; adds sequel numeral normalization (`2`/`II`/`Ⅱ`/`二`) and regional alias matching (`活死人归来2`).

## v0.2.22 (Build 233)

### 蓝光原盘播放提速与防卡顿
- **Rust 原盘流引擎并发提速**：修复蓝光 ISO 注册 Rust 会话时未写入文件总长度导致 25–50 Mbps 原盘被锁在 8 通道的问题；将高码率阈值下调至 25 Mbps / 12 GiB，并发通道提升至 16 路（连接池扩容至 24 路持久复用），遇到限流自动回退至 10 路。
- **原盘缓冲垫加厚**：蓝光 ISO 重缓冲起始垫高至 4.5s，2 次卡顿后自动增厚至 6.5s、5 次后增厚至 9.5s，减少网络波动导致的反复“播一秒卡一秒”。

### 蓝光 PGS 字幕切换与首页焦点修复
- **PGS 字幕即时清屏切换**：切换蓝光 PGS 图形字幕或关闭字幕时，立即清空屏幕残留的旧轨道位图字幕，避免切换中文轨后旧英文对白停留在画面上；同时完善十六进制/十进制 PID 匹配与日志诊断。
- **播放退出返回首页全局失焦修复**：修复从播放器返回首页（尤其继续观看卡片更新后）因旧焦点键失效且无兜底分支导致整个首页失去遥控器焦点、只能按返回键退出的问题；增加 Compose 兜底焦点恢复与 140ms View 焦点自检。

### 运行日志弹窗重排
- **深色不透明等宽日志视图**：重构设置页「运行日志」弹窗为深色不透明卡片（消除背景设置文字透底重影）、内嵌深色等宽字体滚动区（支持遥控器上下键平滑滚动），以及底部居中对称三按钮（扫码导出 / 清空记录 / 关闭），打开即自动获焦。

## v0.2.21 (Build 232)

- **修复详情页选集未自动匹配单集剧照与标题的问题**：
  - 修复普通单季剧集（未标注季数时 `scraped.season == 0`）被误判为 TMDB 第 0 季（特别篇 `/season/0`）导致全集剧照、单集标题与单集简介返回为空的问题，现统一正确映射到第 1 季（`/season/1`）或已锁定季数。
  - 修复 Compose 详情页在片源线路异步加载完成后因提前返回而跳过 `prefetchVisibleTmdbEpisodeTitles()` 的问题，无需手动刮削即可自动补齐单集标题与剧照。
- **播放页选集弹窗对齐详情页视觉与信息**：选集弹窗全面升级为 16:9 高清单集剧照卡片，自动展示每集剧照、集数角标、`正在播放` 标记、官方单集标题与单集简介，同时保留打开即聚焦当前集、返回键关闭与四向边界锁焦。
- **修复切换下一部影片/剧集时加载浮层残留上一部片名的问题**：
  - 退出播放器时彻底清理 `playingBookmark` 残留状态；打开新影片解析时直接传入当前目标影片与剧集信息并重置阶段提示（解析期间显示“正在解析片源…”而非卡在旧片名 + `0 KB/s`）。

## v0.2.20 (Build 231)

- **自动识别全链路单一数据源强绑定**：首页与详情页自动识别命中 TMDB 后，艺术片名（ClearLogo）、高清横版海报（Backdrop）、中文简介（Overview）以及选集剧照与单集简介全部强锁定至同一个 `tmdbId` + `mediaType` + `seasonNumber`，杜绝艺术字、海报、简介、选集各匹配不同作品导致的错乱与割裂。
- **首页推荐旧图缓存彻底失效与自动清理**：将首页宽屏海报与元数据磁盘缓存升级至 `tv_wide_v8_` / `tv_artwork_bundle_v2.json`，并在启动时自动清理 `v0.2.18` 及更早版本遗留的 `tv_wide_v7_*` 与 `tv_artwork_bundle_v1.json` 错误匹配缓存（彻底消除《复仇者联盟5》等新片残留旧版动画背景的问题）。

## v0.2.19 (Build 230)

### 刮削准确度、单源原子绑定与电影识别修复
- **修复《一一》等短片名手动精准刮削检索不到的问题**：TMDB `/search/multi` 对短片名易被人物条目占满前 8 位；现放宽扫描上限并对短片名自动并发补充 `/search/movie` 与 `/search/tv` 直查，同时在手动绑定时同步写入 TMDB 高清横版背景图、海报、艺术字与简介并清空分集旧缓存，确保艺术字、背景海报、简介与选集信息全部严格绑定同一来源。
- **修复《复仇者联盟5》误匹配 1999 老动画**：在 TMDB 候选打分器中新增电影年份硬校验与非动画类型强惩罚，彻底杜绝新片匹配到二十多年前老动画的问题。
- **电影不再误识别为「第 X 季」与「第 65 集」**：手动精准刮削识别为电影时保留完整续集片名（如《复仇者联盟5》）并隐藏季数过滤标签；单文件电影在选集区统一显示「正片」，不再将文件名中的 `x265` 等参数误判为集数。

### 首页卡片角标统一与片单净化
- **统一左上/右上角标规范**：海报卡片右上角固定只显示评分（`★ 评分`），绝不再出现「热门剧集 / 热门动漫 / 全12话」等占位文本；左上角仅对仍在连载中的剧集与动漫显示「更新至X集/话」，电影与已完结作品保持干净清爽。
- **净化近期热门片单**：从「热门剧集」过滤微短剧/短剧，从「热门动漫」过滤超 60 话的长青老番（如千话连载），并升级缓存版本立即生效。

### 观看历史向下键锁定列位
- **修复观看历史网格按「下」键随机跳到行首**：为 5 列网格补充列位锁定上下导航逻辑，按「下」键稳定落到正下方同列卡片，不再强制跳回第一列。

## v0.2.18 (Build 229)

### 首页片单近期热门、评分统一与顶部轮播修复
- **四大片单全面锁定近期热门**：修复「热门动漫」与「热门综艺」因 TMDB `air_date` 混入常青老番与 2016 旧综艺的问题，改用 `first_air_date` 近两年首播窗口并在「热门剧集 / 热门电影 / 热门动漫 / 热门综艺」统一施加年份时效过滤（同时升级片单缓存版本立即生效）。
- **顶部精选轮播 50/50 豆瓣 + TMDB 混排**：顶部轮播改为精确 4 条豆瓣近期热门 + 4 条 TMDB 近期热门 1:1 交替呈现，并按来源正确区分豆瓣 / TMDB 评分徽标，移除重复评分文案。
- **修复轮播海报遮挡/吞掉「立即观看」按钮**：将「立即观看」按钮与轮播指示点固定锚定在海报区底部并限制艺术字高度与简介行数，确保每一张轮播海报在任意艺术字比例下按钮 100% 完整可见。
- **统一海报卡片评分角标**：将卡片右上角混杂的「豆瓣 / TMDB / IMDb」角标统一为简洁一致的「★ 评分」样式，视觉更整洁。

### 观看历史交互与视觉精修
- **小巧精致的液态玻璃操作卡**：将按菜单键弹出的单条历史操作框重绘为紧凑居中液态玻璃卡片（仅保留「继续观看」与「移除此记录」），移除多余的「返回」按钮（遥控器返回键直接关闭并回到原卡片）。
- **逐条删除不回跳顶部**：改为原地更新列表，删除单条观看记录后焦点精准留在当前相邻卡片，连续逐个清理高效顺手。
- **修复按菜单键失焦**：将操作面板改为同窗内联浮层并强制首帧聚焦「继续观看」，按菜单键不再失焦。
- **移除顶部多余「返回」按钮**：统一使用遥控器返回键逐级返回，顶栏更清爽。

## v0.2.17 (Build 228)

### 视觉与交互全面升级（Apple TV 液态玻璃 + 丝滑弹簧动效）
- **全局液态玻璃视觉统一**：重构所有弹窗（退出应用、选择季数、选集、软件更新、播放器菜单）与顶部导航栏为通透轻盈的 Apple TV 液态玻璃质感（高光折射边框 + 柔和浅色静态遮罩），移除突兀蓝色控件（设置页开关与弹窗按钮统一为珍珠银单色系）。
- **彻底移除弹窗边界抖动**：取消弹窗触底/触顶时的全屏黑幕抖动效果，列表与弹窗边界切换干净利落。
- **丝滑弹簧焦点与导航动效**：升级全局焦点控件与顶部导航栏为物理弹簧过渡动画，上下与左右切换更加跟手自然。

### 首页、搜索与播放体验修复
- **首页海报与下方列表无缝衔接**：优化精选推荐与「继续观看 / 热门剧集」首行比例；在首行任意卡片按上键一次即可丝滑回到完整顶部轮播海报并聚焦「立即观看」，解决难返回与割裂感。
- **搜索默认升级为 T9 九键拼音键盘**：将左侧输入区默认改为大键位 3×4 九键拼音键盘（基于开源词库支持九键全拼/简拼/单字联想），并保留一键切换「全键 / 九键」。
- **选择季数 & 更新弹窗默认自动聚焦**：修复打开「选择季数」及软件更新弹窗时焦点未自动落位的问题，进入即选中当前季或默认操作按钮；重绘「退出应用」弹窗比例与「软件更新」紧凑卡片布局。
- **非原盘 ISO 片源开播零误报**：在起播与释放阶段立即重置播放阶段状态，修复普通视频开播首秒残留显示原盘解析提示的问题。
- **退出详情页零晃动、精准还原焦点**：移除返回首页时的提前抢焦逻辑，退出详情页后直接一次精准落回原卡片，彻底消除页面跳动与二次回弹。
- **跨片切换数据隔离 & 艺术字/海报/简介原子绑定**：进入新影片详情时清理前片残留状态，并将 TMDB 艺术字（ClearLogo）、高清海报/背景图与简介原子绑定；修复详情页「全部」与多集分段（1-20 / 21-40）切换状态。
- **设置页合并更新入口**：将重复的「检查软件更新」与「打开完整软件更新中心」合二为一为「软件更新」。
- **退出播放瞬时返回详情页**：保留详情页视图与焦点状态，从播放器退出后直接无缝回到详情页，不再重新加载和闪烁按钮。

## v0.2.16 (Build 227)

- **首页体验优化**：启动直达精选推荐海报页并自动轮播；顶部导航栏默认隐藏、仅按菜单键切换显隐；下移海报标题与简介位置，向下滚动时保持完整不裁切；热门剧集、电影、动漫、综艺切换为近期热门与周榜数据源。
- **搜索与拼音输入**：内置开源拼音输入引擎升级接入 `rime/rime-pinyin-simp`（Apache-2.0）词库与 Unicode Unihan 17.0.0（Unicode License V3），支持全拼词组、简拼与单字候选；修复双击搜索框无法调起系统输入法的焦点竞争问题。
- **快进快退修正**：移除无实际画面的装饰性预览框，保留清爽精准的时间刻度条与差值提示；快进与快退切换方向时立即重置累计起点，准确显示 `-X 秒` / `+X 秒` 并跳转至目标位置。
- **选集与选季弹窗**：打开选集自动聚焦当前集（无记录则默认第 1 集）；移除取消/关闭按钮改为返回键关闭；按实际集数展示并锁定焦点在集数范围内；上下边界停住，消除遮罩闪烁与内容溢出。
- **刮削提速**：影片信息刮削改用并发查询、内存 TTL 缓存与先出主列表再补全机制，显著缩短检索等待时间。
- **历史记录与设置页**：在「我的收藏」按返回键先切回「观看历史」再退出；设置页 85 个图标统一为单色 Obsidian Pearl 主题色。
