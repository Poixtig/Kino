# Kino v0.0.22（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 H 第二阶段（Phase H2）**，继续深化全仓最大页面 `GlobalSearchScreen.java` 的 Kotlin UI 模块化，将自定义圆角海报渲染视图与搜索/扫码矢量图标视图迁入 `KinoSearchUiSupport.kt`。

## 本次更新内容
- **搜索页自定义绘制视图 Kotlin 化（`KinoSearchUiSupport.kt`）**：
  - 将 `TvSearchPosterArtView` 迁出并重构为 `KinoTvSearchPosterArtView`（复用 `recomputeSrcRect` 消除重复裁切计算，完整保留零裁剪圆角图集、角标与焦点边框动画）。
  - 将搜索放大镜与扫码图标的自定义 Canvas 矢量绘制抽离为 `KinoTvSearchGlyphView` 与 `KinoTvQrGlyphView`。
  - `GlobalSearchScreen.java` 行数由 `7,656` 行进一步缩减至 `7,414` 行（净减 **242 行**）。
- **零回归保障**：保持全部 Android TV 搜索页交互、左侧拼音键盘、遥控器焦点动画、扫码输入、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.22-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.22-armeabi-v7a-tv.apk.sha256`
