# Kino v0.1.87 (Build 198)

## 设计系统 2.0 与组件全面解耦（Phase 0–1）
- 新增单一事实来源 `TvDesignTokens.kt`，统一黑曜石影院配色（`#08090D`）、10-Foot 排版阶梯（等宽数字 `tnum`、字号下限 `12sp`）、`48dp` 安全区、四级圆角（`6/14/22/26dp`）与聚焦弹簧参数；对齐 `TvV17Theme`、`TvGlassTier`、`HomeAmbient` 与 `FocusMotion`
- 在 `ui/components/` 下新增 10 个高内聚、可独立迭代的 TV 组件（零 `onDraw` 分配、兼容 API 23、`elevation = 0f`）：`TvPlayedProgressBar`（借鉴 Wholphin #1989 深色轨道分隔白框）、`TvGlassPillButton`、`TvFilterRail`、`TvMediaCard`、`TvHeroStage`、`TvTopNavBar`、`TvModalSheet`、`TvSideDrawer`、`TvSettingRow` 与 `TvMetadataTable`（借鉴 Wholphin #1563 / Moonfin 双栏对齐）

## 全页面令牌收口、60fps 零阴影与去文字品牌化（Phase 2–5）
- **首页与片库**：继续观看卡片接入 `TvPlayedProgressBar`；修复 `HomeScreen.styleFilterToggle` 激活聚焦态白底白字对比度缺陷；`HomeDock` 顶栏遮罩与毛玻璃胶囊、`CatalogScreen` 徽章与 `12sp` 副标题、`TvV17PosterCard` 弹簧频率（`21.0f`）统一对齐令牌并清零 `translationZ`
- **详情页**：`KinoDetailGlassButtonSupport` 移除动态阴影与蓝色激活态，统一为黑曜石珍珠反色；`TvEpisodeFocusCard` 提升字号至 `12sp+` 并启用 `tnum`；`TvV17DetailScreen` 对齐仓库胶囊与滚动提示；标记遗留 `DetailScreen` 待迁出 3 处 `TvDetailHost` 辅助调用
- **弹窗、抽屉与搜索**：统一 `PlaybackDialogs` 与 `PluginDialogStyler` 圆角至 `26dp`；`DanmuSettingsPanel` 移除药丸按钮动态 `elevation` 并对齐令牌；对齐 `GlobalSearchScreen` 全套黑曜石面板色板
- **直播、设置、播放错误卡与去品牌文字**：清零 `TvV17LiveScreen`、`PlayerChrome` 错误卡与 `SourcePicker` 顶栏按钮动态 `elevation`；移除应用内界面及局域网配对/搜索/控制台/壁纸 HTML 页中的 `"Kino"` / `"KINO"` 品牌文字（仅保留纯图形图标与必要仓库链接/路径/日志 Tag）
