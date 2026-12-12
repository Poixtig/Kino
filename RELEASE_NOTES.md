# Kino v0.0.28（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 J 第二阶段（Phase J2）**，对 `HomeScreen.java` 进行大体积模块化拆分，将完整的 TV 精选首页 Hero 轮播、全屏氛围背景舞台与横向货架渲染子系统独立抽离至 `HomeCuratedRenderer.java`。

## 本次更新内容
- **TV 精选首页渲染子系统独立化（`HomeCuratedRenderer.java`，1,933 行）**：
  - 将 `HomeScreen.java` 中的精选首页 Hero 轮播卡片（`buildCuratedHeroCard`、`bindHeroDisplay`）、全屏氛围背景舞台与滚动视差联动（`mountOrReuseFullBleedBackdropStage`、`syncBackdropScrollState`、`maybeFollowCardAmbient`）、焦点预览调度（`scheduleHeroPreview`、`cancelHeroPreview`）、未完待续历史货架与分类横向货架渲染（`renderCuratedSection`、`renderCuratedFirstShelfRow`、`buildCuratedHistoryShelfBlock`、`buildCuratedShelf`）完整迁出。
  - 在 `HomeScreen.java` 保留 1 行轻量转发代理，确保全仓调用方与测试零改动；`HomeScreen.java` 行数由 `5,748` 行大幅缩减至 `3,917` 行（净减 **1,831 行**，缩减 **31.9%**；较早期 6,236 行累计缩减 **37.2%**）。
- **零回归保障**：保持全部 Android TV 精选首页轮播、背景取色渐变、未完待续续看、分类片库切换、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.28-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.28-armeabi-v7a-tv.apk.sha256`
