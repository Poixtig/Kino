# Kino v0.0.34（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本开启**方案 L 第一阶段（Phase L1：大屏播放控制层 Kotlin 化与零分配渲染优化）**，将 TV 播放工具栏、悬浮提示气泡与全部矢量图标绘制从 `PlaybackControls.java` 完整拆解迁移至独立 Kotlin 模块。

## 本次更新内容
- **新增 `KinoPlaybackToolbarController.kt` + `KinoModernIconButton`（Kotlin 模块化拆分）**：
  - 将 TV 播放工具栏填充与自定义排序重建（`populateTvToolbarButtons` / `rebuildTvToolbarFromPrefs`）、现代/经典双风格 Dock 布局（`rebuildToolDock` / `relayout`）、能力驱动的按钮动态显隐与焦点环绕（`syncModernActionVisibility`）、子菜单返回后的智能焦点恢复（`restoreToolbarFocusAfterSubmenu`）、时间轴样式（`styleTvTimeline`）以及实时标签同步（`updateLabels`）整体迁移至 Kotlin。
  - 将浮动按钮提示气泡引擎（`initButtonTooltip` / `showButtonTooltip` / `hideButtonTooltip` / `refreshTooltipForCurrentFocus`）完整收口至 Kotlin 控制器。
- **零堆分配（Zero-Allocation）矢量图标渲染优化（`KinoModernIconButton`）**：
  - 将原 `PlaybackControls.ModernIconButton` 升级为独立顶层 Kotlin 视图类，消除非静态内部类隐式外部引用。
  - 重构全部 17 种 TV 工具栏矢量图标的 `onDraw` 绘制路径，彻底消除原有每帧重绘中的临时 `float[]` 数组堆分配，降低 32 位 Android TV 设备在焦点切换与 HUD 动画时的 GC 抖动。
- **`PlaybackControls.java` 大幅瘦身**：
  - `PlaybackControls.java` 由 `4,843` 行缩减至 `3,287` 行（净减 `1,556` 行，`-32.1%`），正式退出 4,000+ 行超大类队列。
- **零回归保障**：
  - 完整保留 Android TV D-Pad 导航、双风格工具栏自定义排序、悬浮 Tooltip 动效、蓝光/DVD ISO 原盘直放、双内核播放与卡顿自恢复、弹幕字幕记忆及多镜像自动更新。

## 下载与校验
- 安装包：`Kino-v0.0.34-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.34-armeabi-v7a-tv.apk.sha256`
