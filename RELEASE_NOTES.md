# Kino v0.0.13（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 E 第二阶段（Phase E2）**，抽离 `PlaybackControls.java` 与 `GlobalSearchScreen.java` 中的播放控制提示气泡、剧集倍速会话、TV 键盘度量与海报视觉主题模块至独立 Kotlin UI 组件。

## 本次更新内容
- **播放控制 HUD 辅助组件 Kotlin 化（`KinoPlaybackHudSupport.kt`）**：
  - 将 `PlaybackControls.java` 中的 `TooltipBubbleDrawable` 与 `TvDramaSpeedSession` 核心状态机迁移至 `com.poixtig.kino.ui.KinoPlaybackHudSupport.kt`，削减 `PlaybackControls.java` 约 130 行代码。
- **全局搜索 UI 度量与主题 Kotlin 化（`KinoSearchUiSupport.kt`）**：
  - 将 `GlobalSearchScreen.java` 中的 `TvLeftKeyboardMetrics`（TV 左侧键盘布局度量）与 `TvSearchArtTheme`（搜索卡片圆角图集与徽章主题）整体迁入 `com.poixtig.kino.ui.KinoSearchUiSupport.kt`，削减 `GlobalSearchScreen.java` 约 165 行代码。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.13-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.13-armeabi-v7a-tv.apk.sha256`
