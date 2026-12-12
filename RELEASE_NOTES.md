# Kino v0.0.12（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本正式启动**方案 E（超大 UI 页面模块化拆解）第一阶段（Phase E1）**，将 `HomeScreen.java` 中独立的 Hero 舞台自定义视图与 Drawable 整体抽离为 Kotlin UI 模块。

## 本次更新内容
- **首页 Hero 视图层 Kotlin 化拆解（`KinoHomeHeroViews.kt`）**：
  - 将 `HomeScreen.java` 尾部 6 个独立自定义视图与绘制组件（`HeroBackdropStageView`、`HeroCrossfadeDrawable`、`HeroCoverImageView`、`HeroAmbientPlaceholderView`、`HeroFeatherScrimView`、`SourceChevron`）重构迁入 `com.poixtig.kino.ui.KinoHomeHeroViews.kt`。
  - 直接削减 `HomeScreen.java` 约 480+ 行代码，保持底部羽化蒙版、封面平滑淡入淡出、环境光径向渐变与片源切换箭头像素级一致。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直放、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.12-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.12-armeabi-v7a-tv.apk.sha256`
