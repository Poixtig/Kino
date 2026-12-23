# Kino Android TV 全局 UI/UX 完全重构与统一设计计划书（Antigravity 执行版）

> **适用仓库**：`Poixtig/Kino`（基准版本 `v0.1.86` / Build `197`，100% Kotlin + Rust，0 `.java` 文件）  
> **目标美学**：**Apple TV+ / tvOS 26 Liquid Glass × Infuse 8 影院级极简大屏**，融合开源 TV 审美标杆（Kodi Arctic Fuse 2 / Nimbus、Wholphin / Moonfin）的 10-Foot 遥控器人体工学与低算力 60fps 性能纪律。

---

## 0. 给 Antigravity 的硬性约束（执行前必读，严禁违反）

1. **品牌去文字铁律（Strict UI Branding Rule）**：应用内**任何界面**（首页导航栏、片库顶栏、弹窗标题、播放 HUD、设置页、关于页）都**绝对禁止出现 `"Kino"` 或 `"KINO"` 字样**。品牌标识仅保留纯图形 App 图标。
2. **性能与抗光晕铁律（32-bit Android TV & Mini-LED Guardrail）**：
   - 严禁在滚动列表、聚焦卡片或高频动画视图上叠加实时动态模糊（`RenderEffect` 级联）或动态 `elevation` 阴影；所有动画与聚焦视图必须保持 `elevation = 0f`，严禁在 `onDraw()` 中分配对象。
   - 全局背景坚持 **深黑曜石影院基调（`#08090D`）** 与克制低饱和海报底光，避免 Mini-LED 电视在大面积亮色色块上产生严重光晕（Blooming）。
3. **核心能力零回退**：重构仅限 UI/UX 渲染层、布局结构、主题令牌与焦点编排；**严禁破坏**以下既有核心链路：
   - 双播放内核（`MoviePlayer` ExoPlayer + `MpvPlayer` libmpv）及实时双语字幕同步（思源黑体 VF `KinoSubtitleTypeface`）。
   - `TvSeekTimeNeedle`（Apple TV+ 竖直时间针）与既有 B·A·A 加载/缓冲动效（`BrandLogoLoaderView`）。
   - Rust 流媒体引擎、蓝光 ISO 代理、CatVod / CatPaw / Drpy 扩展源与网盘加速链路。
4. **版本号与门禁铁律**：
   - 版本号严格沿用 `v0.1.86 → v0.1.87` 顺序递增，同步修改 `android-tv/edition-versions.json` 与 `android-tv/src/main/AndroidManifest.xml`。
   - 每个阶段完成后必须通过全部本地校验脚本：
     - `python3 scripts/kino_ci_gate.py`
     - `python3 android-tv/tests/run_kino_regression_checks.py`
     - `python3 android-tv/tests/run_netdisk_transport_checks.py`

---

## 1. 影视 TV 审美天花板拆解与借鉴矩阵

| 参考标杆 | 类型 | 核心审美优势 | 在 Kino 中的精准落地方式 |
| :--- | :--- | :--- | :--- |
| **[Apple TV / tvOS 26 Liquid Glass](https://developer.apple.com/documentation/technologyoverviews/liquid-glass)** | 商业标杆 | 内容即界面（Edge-to-Edge 全屏剧照）、半透明液态玻璃胶囊、顶部 1px 镜面高光、克制的色彩使用（让剧照本身透出层次） | 统一 `TvGlassTier` 为半透明黑曜石玻璃 + 1px 顶部镜面描边；32 位设备自动回退为高质感实色半透明黑曜石（零模糊 60fps） |
| **Infuse 8 (tvOS)** | 商业标杆 | 极致纯净的影视库层级：顶部 ClearLogo + 精简一行规格徽章（4K / DV / Atmos）+ 极少文字干扰 + 16:9 宽屏剧集卡片 + 底部细进度条 | 首页与详情页优先渲染 TMDB ClearLogo（复用 `TvArtisticTitleView`）；规格徽章上限 3–4 个，杜绝信息堆砌 |
| **[Kodi Arctic Fuse 2 / Arctic Horizon 2](https://troypoint.com/best-kodi-skins/)** | 开源审美天花板 | 全屏 Fanart 背景无缝切换、底部紧凑元数据与演职员/评分整合、清晰的海报墙焦点层级 | 首页与片库采用「上方全屏沉浸 Hero（占屏 48%–54%）+ 下方大尺寸单行横轨」布局，焦点切换海报时平滑淡入背景 |
| **[Kodi Nimbus](https://troypoint.com/best-kodi-skins/)** | 开源性能标杆 | 在低算力电视盒子上依然保持丝滑帧率：去掉冗余嵌套组件、扁平化图层、轻量化焦点动画 | 限制单屏同屏可见行数为 1.5–2 行，延续 `ViewportLinearLayout` 视口裁剪与快速长按方向键时的零动画吸附策略 |
| **[Wholphin](https://github.com/damontecres/Wholphin) / Moonfin** | 开源 Android TV 标杆 | 彻底的遥控器优先（Remote-first）交互：可预测的 D-pad 单轴移动、减少二级弹窗迷宫、大号 10-Foot 字体与清晰选中反馈 | 全面统一 `AppDialog` 与侧边抽屉，消除小字号或类手机表单布局；所有列表强制声明显式 `nextFocus*Id` |
| **Netflix Native TV** | 商业交互标杆 | 主操作 CTA 绝对突出（纯白实心大按钮「继续播放」）、深黑暗角渐隐无框感、选集横向宽卡一眼辨识观看进度 | 详情页主按钮采用纯白高对比实心胶囊，次级按钮采用统一深色玻璃胶囊，主次层级在 3 米客厅距离一目了然 |

---

## 2. Kino Design System 2.0（统一设计令牌规范）

在 `android-tv/src/main/kotlin/com/pilipala/marcomovie/` 下建立单一事实来源 **`TvDesignTokens.kt`**（整合现有 `TvV17Theme.kt`、`TvGlassTier.kt` 与分散在各页面的硬编码颜色），**禁止任何业务页面再私自写死 `0xff...` 颜色或随意圆角**。

### 2.1 色彩系统（Obsidian Cinema Palette）

| 令牌名 | Hex (ARGB) | 用途与防光晕说明 |
| :--- | :--- | :--- |
| `BG_CANVAS` | `0xFF08090D` | 全局影院黑曜石底色（替代旧版偏蓝/紫底色） |
| `BG_ELEVATED` | `0xFF111319` | 卡片占位、非悬浮面板底色 |
| `SURFACE_GLASS_LOW` | `0xB80E1016` | 次级胶囊、筛选标签常态底色（72% 暗黑曜石） |
| `SURFACE_GLASS_MID` | `0xD612151D` | 居中弹窗、侧边抽屉、悬浮控制栏底色（84% 暗黑曜石） |
| `SURFACE_GLASS_HIGH` | `0xEC161922` | 32 位低算力无模糊回退底色 / 强遮罩层（92.5%） |
| `STROKE_HAIRLINE` | `0x22FFFFFF` | 常态 1dp 镜面细边框（13% 白） |
| `STROKE_SPECULAR` | `0x42FFFFFF` | 顶部高光描边 / 半激活态边框（26% 白） |
| `FOCUS_FILL_PEARL` | `0xFFF8FAFC` | 按钮 / 导航标签 / 弹窗行聚焦态纯珍珠白实心底 |
| `FOCUS_RIM_WHITE` | `0xFFFFFFFF` | 海报卡片聚焦态 `2.5dp` 纯白镜面外框 |
| `TEXT_PRIMARY` | `0xFFF5F7FA` | 一级标题与正文（主白） |
| `TEXT_SECONDARY` | `0xB8FFFFFF` | 二级元数据、简介（72% 白） |
| `TEXT_TERTIARY` | `0x75FFFFFF` | 辅助提示、时间戳（46% 白） |
| `TEXT_ON_FOCUS` | `0xFF090B0F` | 聚焦态珍珠白底上的反色深黑字 |
| `ACCENT_HDR_GOLD` | `0xFFFFD84A` | 仅用于 4K/杜比视界/高分等极少数点缀徽章与外语字幕 |
| `ACCENT_DANGER` | `0xFFE5484D` | 仅用于删除/清空等破坏性操作聚焦警示 |

### 2.2 10-Foot 排版阶梯（Typography Scale）

全局遵循 3 米客厅观距可读性底线（正文不低于 `14sp`，辅助标签不低于 `12sp`，所有时间/码率/评分强制 `fontFeatureSettings = "tnum"` 等宽数字防止跳动）：

| 层级 | 字号 (`sp`) | 字重 | 行距 / 字距 | 适用场景 |
| :--- | :--- | :--- | :--- | :--- |
| `DISPLAY_HERO` | `34sp` | Bold (700) | 行高 1.12 / `-0.015em` | 无 ClearLogo 时的首页/详情页影视大标题 |
| `TITLE_SCREEN` | `24sp` | Bold (700) | 行高 1.2 | 设置页、搜索页、片库页主标题 |
| `TITLE_SECTION` | `17sp` | SemiBold (600) | 行高 1.25 | 横向海报轨标题（如「继续观看」「4K 原盘」）、弹窗标题 |
| `BODY_PRIMARY` | `14.5sp` | Medium (500) | 行高 1.45 | 详情页简介（最多 2–3 行截断）、弹窗列表主标题、设置项主标题 |
| `LABEL_PILL` | `13.5sp` | SemiBold (600) | 行高 1.15 | 导航栏、筛选胶囊、主/次按钮文案 |
| `CAPTION_META` | `12sp` | Medium (500) | 行高 1.2 | 海报副标题、码率/帧率徽章、弹窗次级说明 |

### 2.3 空间、安全边距与圆角体系（Spacing & Radii）

- **10-Foot 屏幕安全区（Overscan Safe Area）**：左右统一 `48dp`，顶部 `28dp`，底部 `28dp`。
- **8dp 基准网格**：元素内距 `8 / 12 / 16 / 20 / 24dp`，区块间距 `24 / 32dp`，海报卡间距 `18dp`（为 `1.08x` 聚焦放大留足呼吸感，杜绝相邻卡片互相遮挡）。
- **四级圆角规范**：
  - `RADIUS_BADGE = 6dp`（4K / DV / Atmos 微徽章）
  - `RADIUS_CARD = 14dp`（海报卡片、16:9 剧集宽卡、设置行）
  - `RADIUS_PILL = 22dp` 或 `999dp`（按钮胶囊、筛选标签、顶部导航项）
  - `RADIUS_MODAL = 26dp`（居中弹窗、侧边抽屉容器）

### 2.4 统一聚焦动效规范（Motion & D-Pad Choreography）

统一收口至 `FocusMotion.kt`，全应用只允许出现 **两套聚焦反馈语言**（杜绝每个页面各写一套缩放和边框）：

1. **海报 / 媒体卡片聚焦（Parallax Scale-Lift）**：
   - 缩放：`1.00x → 1.08x`，轻微上浮 `translationY = -2dp`，`2.5dp` 纯白镜面描边（`FOCUS_RIM_WHITE`），弹簧频率 `TV_SPRING_FREQ = 21.0f`，阻尼比 `0.82f`。
   - 快速连按方向键时自动降级为无弹簧瞬时吸附（保持既有 `rapid-repeat` 性能保护）。
2. **按钮 / 标签 / 列表行聚焦（Crisp Pearl Invert）**：
   - 背景切为 `FOCUS_FILL_PEARL`（`#F8FAFC`），文字与图标切为 `TEXT_ON_FOCUS`（`#090B0F`），缩放 `1.04x`（弹窗列表行 `1.02x`），确保 3 米外一眼锁定当前遥控器焦点。
   - **边缘回弹与声学反馈**：继续保留并全局统一 `D-pad` 边界轻弹与 4 态轻声反馈（`TvFocusSound`）。

---

## 3. 核心可复用组件统一清单（Component Consolidation）

当前代码库中存在大量各页面重复手写 `LinearLayout + GradientDrawable` 的情况，重构需抽离并强制全应用复用以下 8 个标准组件：

| 目标组件 | 整合/替代的现有分散实现 | 核心职责 |
| :--- | :--- | :--- |
| `TvTopNavBar` | `HomeDock.kt`、`HomeScreen.kt` 顶部栏 | 统一无品牌文字的极简胶囊导航条（图标 + 首页 / 片库 / 直播 / 搜索 / 设置 + 右侧等宽时钟） |
| `TvHeroStage` | `HomeAmbient.kt`、`ImmersivePoster.kt`、`TvAppleGuideStageView.kt` | 统一全屏 16:9 剧照背景 + Apple TV+ 双重暗角遮罩（左到右 + 下到上）+ ClearLogo / 大标题 + 规格徽章 |
| `TvMediaCard` | `TvV17PosterCard.kt`、`TvEpisodeFocusCard.kt` | 统一支持 `2:3 竖版海报` 与 `16:9 宽屏剧集/继续观看卡`，内置底部平滑渐变、角标与观看进度细条 |
| `TvGlassPillButton` | `KinoDetailGlassButtonSupport.kt`、各页面手写按钮 | 统一 Primary（纯白实心）/ Secondary（半透明黑曜石玻璃）/ Subtle（无框）三态大屏按钮 |
| `TvFilterRail` | `CatalogScreen.kt`、`GlobalSearchScreen.kt` 筛选条 | 统一横向可滚动胶囊筛选轨，支持显式 D-pad 上下焦点记忆 |
| `TvModalSheet` | `AppDialog.kt`、`CloudSyncDialog.kt`、`TvRemoteConfigDialog.kt` | 统一 Apple TV+ 风格居中毛玻璃弹窗（`26dp` 圆角、`50dp` 列表行高、珍珠白反色聚焦） |
| `TvSideDrawer` | `TvLiveChannelDrawer.kt`、`DanmuSettingsPanel.kt`、`TvInPlayerSourceSwitcher.kt`、`PlaybackDialogs.kt` | 统一播放器内与直播页的右侧圆角悬浮抽屉（不打断后台视频播放，统一宽度 `380dp–420dp`、`16dp` 屏幕边距） |
| `TvSettingRow` | `SettingsScreen.kt`、`UpdateScreen.kt`、`AccountPanel.kt`、`SourcePicker.kt` | 统一设置/管理页双栏列表行（左侧主副标题 + 右侧当前值与 `›` 箭头，`54dp` 高度） |

---

## 4. 全应用 8 大页面逐页重构蓝图

### 4.1 首页与推荐（`HomeScreen.kt` / `HomeDock.kt` / `HomeCuratedRenderer.kt` / `TvCuratedHome.kt`）
- **痛点**：现有首页混杂多种背景色调与卡片样式，顶栏与内容区层级不够通透，焦点在首屏与海报轨切换时视觉重心略散。
- **目标架构（Apple TV+ / Infuse 首页）**：
  - **顶栏**：极简半透明浮空胶囊导航，完全去除多余文字徽标，右侧仅保留等宽时钟与网络/同步状态微指示点。
  - **上半屏（52% 高度）**：全屏 Hero 沉浸剧照，随下方焦点海报平滑交叉淡入（`280ms`）；左下角展示 TMDB ClearLogo（无图回退 `34sp` Bold 标题）、单行精简元数据（年份 · 类型 · 4K/DV/Atmos · 评分）与 2 行简介。
  - **下半屏（48% 高度）**：首行固定为「继续观看」（**16:9 宽屏卡片** + 底部细白进度条，按 OK 直进续播），后续行为「最近添加」「精选影单」（**2:3 电影海报**或统一样式宽卡），保持 generous `18dp` 卡间距。

### 4.2 片库与分类筛选（`CatalogScreen.kt`）
- **痛点**：旧版片库出现高饱和蓝/紫背景与生硬边框筛选球，空态/报错态缺乏大屏引导。
- **目标架构**：
  - 统一接入 `HomeAmbient` 深黑曜石影院背景（随当前聚焦海报微弱渲染低饱和底光）。
  - 顶部采用两行轻量结构：第一行「源切换胶囊 + 排序/筛选入口」，第二行 `TvFilterRail` 分类胶囊（`推荐 / 电影 / 剧集 / 动漫 / 4K 原盘`）。
  - 下方采用等距 5–6 列海报网格（卡片间留足 `18dp` 间距防止聚焦裁切），空态与扩展源报错态统一升级为居中黑曜石卡片 + 两个明确大屏自救按钮（「重试加载」/「切换片源」）。

### 4.3 影视详情页（`TvV17DetailScreen.kt` / `TvDetailHost.kt` / 清理旧 `DetailScreen.kt`）
- **痛点**：详情页存在 `TvV17DetailScreen.kt`（2363 行）与遗留 `DetailScreen.kt`（1101 行）两套并存，按钮与选集区视觉密度偏高。
- **目标架构（Infuse 8 × Netflix 详情页）**：
  - **第一视窗**：全屏高清背景图 + 左下角大标题 / ClearLogo + 1 行技术规格徽章（`4K HEVC` · `Dolby Vision` · `TrueHD 7.1` · `时长`）+ 最多 2–3 行简介 + 单行大号操作栏：
    - 主 CTA（实心珍珠白）：`▶ 播放 / 继续播放 01:14:22`
    - 次级按钮（统一深色玻璃胶囊）：`切换线路`、`音轨字幕`、`全源搜索`、`收藏`、`刮削纠偏`
  - **第二视窗（向下按 `↓` 平滑滚入）**：**16:9 宽屏选集/章节横轨**（显示单集剧照、集数、标题、时长与观看进度条），再下方为演职员头像圆卡与相关推荐。
  - **架构清理**：确认无入口引用后彻底下线或合并遗留 `DetailScreen.kt`，确保详情页 100% 单一实现。

### 4.4 播放 HUD 与侧边控制抽屉（`PlaybackControls.kt` / `PlayerChrome.kt` / `KinoPlaybackToolbarController.kt` / `PlaybackDialogs.kt` / `TvInPlayerSourceSwitcher.kt` / `DanmuSettingsPanel.kt`）
- **保留不动项**：`TvSeekTimeNeedle`（v0.1.86 刚落地的 Apple TV+ 竖直时间针）、`BrandLogoLoaderView`（B·A·A 加载/缓冲胶囊）、思源黑体双语字幕渲染。
- **重构目标**：
  - **底部控制栏**：改为极简无框渐隐底栏（Apple TV+ 风格）或超薄黑曜石悬浮岛，聚焦进度条时轨道从 `4dp` 平滑增厚至 `7dp` 并亮起时间针；下方功能按钮统一为 6–7 个等高胶囊（暂停、选集、音轨、字幕、线路、倍速、更多），全部采用珍珠白反色聚焦。
  - **所有播控子菜单（选集、换源、音轨/字幕、弹幕、解码设置）**：统一收口为 **`TvSideDrawer` 右侧圆角悬浮抽屉**，视频持续播放不黑屏，遥控器按 `←` 或 `Back` 一键收回。

### 4.5 全局搜索页（`GlobalSearchScreen.kt` / `KinoSearchKeyboardController.kt` / `KinoSearchResultsController.kt`）
- **重构目标**：采用标准 TV 左窄右宽双栏布局（左侧 `360dp` 紧凑大屏虚拟键盘 + 扫码输入/历史记录胶囊；右侧实时聚合搜索结果，使用统一 `TvMediaCard` 网格 + 顶部源分组筛选胶囊，统一 `BG_CANVAS` 与珍珠白聚焦态）。

### 4.6 全局弹窗与扩展源弹窗（`AppDialog.kt` / `PluginDialogStyler.kt` / `TvDetailAllSourceSearchDialog.kt` / `TvSeriesScrapeDialog.kt` / `TvRemoteConfigDialog.kt` / `CloudSyncDialog.kt`）
- **重构目标**：
  - 全面接入 `TvModalSheet`（`26dp` 圆角黑曜石底 + `1px` 镜面细边 + `50dp` 高对比行）。
  - 彻底梳理 `PluginDialogStyler.kt`（2029 行），对第三方扩展源弹出的原生或 Web 弹窗做大屏样式接管与焦点保底，避免再出现「电视遥控器无法点选的小白框弹窗」。

### 4.7 设置、片源管理、账号与软件更新（`SettingsScreen.kt` / `SourcePicker.kt` / `AccountPanel.kt` / `NetdiskQrBubble.kt` / `UpdateScreen.kt`）
- **重构目标**：
  - 统一采用 **Apple TV 设置页经典左 32% / 右 68% 双栏布局**：左侧为分类导航轨（播放与字幕、片源与网盘、外观与交互、直播、备份同步、软件更新），右侧为 `TvSettingRow` 清晰分组列表与顶部状态卡片。
  - 扫码弹窗（`NetdiskQrBubble` / `TvRemoteConfigDialog`）统一改为「左侧高对比白底二维码卡片 + 右侧 3 步大号引导文案」的居中 `TvModalSheet`。

### 4.8 直播频道与换台抽屉（`TvV17LiveScreen.kt` / `TvLiveChannelDrawer.kt`）
- **重构目标**：复用 `TvSideDrawer` 与 `TvDesignTokens`，频道分组与节目单（EPG）采用等宽时间字体（`tnum`）与当前播放进度细条，消除与点播模块之间的割裂感。

---

## 5. 给 Antigravity 的 6 阶段原子化执行路线图

每个阶段独立提交、独立跑通回归测试，杜绝一次性大爆炸改崩项目：

| 阶段 | 核心任务 | 涉及主要文件 | 验收标准（DoD） |
| :--- | :--- | :--- | :--- |
| **Phase 0：设计令牌与色彩收口** | 创建 `TvDesignTokens.kt`，将 `TvV17Theme`、`TvGlassTier`、`HomeAmbient`、`FocusMotion` 全部对齐单一令牌源 | `TvDesignTokens.kt`（新增）、`TvV17Theme.kt`、`TvGlassTier.kt`、`HomeAmbient.kt`、`FocusMotion.kt` | CI 门禁与 80 项回归全绿；全局无新增硬编码颜色 |
| **Phase 1：8 大核心 UI 组件库** | 封装 `TvTopNavBar`、`TvHeroStage`、`TvMediaCard`、`TvGlassPillButton`、`TvFilterRail`、`TvModalSheet`、`TvSideDrawer`、`TvSettingRow` | `ui/components/` 下新增模块化 Kotlin 文件（保持包名兼容） | 组件支持 32 位低算力模式（`elevation = 0f`、无 `onDraw` 分配）且具备完整 D-pad 焦点态 |
| **Phase 2：首页与片库重构** | 首页与片库全面切至 `TvTopNavBar` + `TvHeroStage` + `TvMediaCard` + `TvFilterRail` | `HomeScreen.kt`、`HomeDock.kt`、`HomeCuratedRenderer.kt`、`CatalogScreen.kt` | 首页无品牌文字；Hero 随海报焦点平滑换图；片库彻底告别蓝/紫高饱和底色 |
| **Phase 3：详情页重构与遗留清理** | 按 Infuse 8 × Netflix 重排 `TvV17DetailScreen` 主操作栏与 16:9 选集轨；审计并下线旧 `DetailScreen.kt` | `TvV17DetailScreen.kt`、`TvDetailHost.kt`、`DetailScreen.kt`、`TvEpisodeFocusCard.kt` | 主 CTA 纯白实心高亮；选集宽卡带进度条；D-pad 上下左右零丢焦 |
| **Phase 4：统一弹窗、侧边抽屉与搜索** | 全应用弹窗收口至 `TvModalSheet`；播控子菜单与直播换台统一为 `TvSideDrawer`；重排 `GlobalSearchScreen` | `AppDialog.kt`、`PluginDialogStyler.kt`、`PlaybackDialogs.kt`、`TvInPlayerSourceSwitcher.kt`、`DanmuSettingsPanel.kt`、`GlobalSearchScreen.kt` | 所有弹窗圆角/行高/焦点风格 100% 统一；扩展源异常弹窗可用遥控器顺畅操作 |
| **Phase 5：设置、片源、直播与播放 HUD 精修** | 统一设置/片源/账号/更新页为 Apple TV 双栏布局；微调 `PlaybackControls` 底栏与 `TvV17LiveScreen` | `SettingsScreen.kt`、`SourcePicker.kt`、`AccountPanel.kt`、`UpdateScreen.kt`、`PlaybackControls.kt`、`TvV17LiveScreen.kt` | 全应用视觉一致性审计通过；全套回归测试与 APK 构建全绿 |

---

## 6. 可直接复制给 Antigravity 的启动提示词（Master Prompt）

将本计划书保存为仓库根目录的 `KINO_UI_REFACTOR_PLAN.md`，然后把下面这段指令直接发给 Antigravity：

```text
请先完整阅读仓库根目录的 `KINO_UI_REFACTOR_PLAN.md`，严格遵守第 0 节的所有硬性约束：
1. 应用 UI 内绝对禁止出现 "Kino" 或 "KINO" 文字（品牌仅限图标）。
2. 必须兼顾 32 位 Android TV 低算力设备（动画与聚焦视图 elevation = 0f，禁用滚动列表动态模糊，禁止 onDraw 分配对象）以及 Mini-LED 暗黑曜石防光晕规范。
3. 严禁破坏 ExoPlayer / libmpv 双内核、思源黑体双语字幕、TvSeekTimeNeedle 时间针、B·A·A 缓冲动效以及 Rust / ISO / 扩展源链路。

请严格按第 5 节的 6 阶段路线图推进，每次只执行一个 Phase：
- 先从 **Phase 0（设计令牌与色彩收口）** 开始，列出将要创建/修改的文件清单与改动摘要。
- 完成编码后，在终端依次运行：
  python3 scripts/kino_ci_gate.py
  python3 android-tv/tests/run_kino_regression_checks.py
  python3 android-tv/tests/run_netdisk_transport_checks.py
- 确认全部通过后向我汇报本阶段改动与验证结果，等我确认后再进入下一个 Phase。
```
