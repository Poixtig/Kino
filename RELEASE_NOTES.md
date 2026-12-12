# Kino v0.0.26（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 I 第三阶段（Phase I3）**，对 `SettingsScreen.java` 进行第二轮大体积模块化拆解，将外观/背景光效工作室与播放工具栏自定义排序弹窗独立抽离。

## 本次更新内容
- **外观与背景光效工作室独立化（`TvAppearanceStudioSupport.java`，590 行）**：
  - 将 `SettingsScreen.java` 中的首页分区胶囊配置卡片（`addTvHomeSectionsCapsuleCard`）、背景氛围光效预设工作室（`addTvBackgroundStudioInline`、`buildGlowPresetCard`）、自定义光效调色弹窗（`showCustomGlowTunerDialog`、`addColorAdjustRow`）及壁纸设置入口（`wallpaper`）完整抽离至独立模块。
- **播放工具栏排列自定义弹窗独立化（`TvToolbarOrderDialog.java`，608 行）**：
  - 将 TV 播放器工具栏按钮排序与显隐自定义弹窗（`showTvToolbarOrderDialog`、`showTvToolbarOrderDialogForPlayer`、`showTvToolbarOrderDialogInternal`）完整独立成零耦合静态模块。
- **主文件大幅瘦身**：`SettingsScreen.java` 行数由 `4,292` 行进一步缩减至 `3,156` 行（净减 **1,136 行**，缩减 **26.5%**；相对早期 7,481 行累计缩减 **57.8%**），原类保留 1 行轻量代理确保调用方零改动。
- **零回归保障**：保持全部 Android TV 设置页外观调色、壁纸上传、播放工具栏拖拽排序、备份恢复、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.26-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.26-armeabi-v7a-tv.apk.sha256`
