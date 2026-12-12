# Kino v0.0.25（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 I 第二阶段（Phase I2）**，针对全仓最大文件 `GlobalSearchScreen.java` 进行模块化拆解，将 TV 搜索结果海报墙适配器与扫码输入/历史热搜发现面板独立抽离。

## 本次更新内容
- **搜索结果海报墙适配器独立化（`TvSearchPosterAdapter.java`，566 行）**：
  - 将 `GlobalSearchScreen.java` 中的 `DiffUtil` 驱动 `RecyclerView` 适配器（含 2:3 海报墙卡片、网盘宽卡布局、焦点弹簧动效、豆瓣评分角标与遥控器边界焦点路由）完整抽离至独立模块。
- **扫码输入与历史热搜发现面板独立化（`TvSearchDiscoverySupport.java`，481 行）**：
  - 将局域网扫码输入服务/二维码弹窗（`ensureQrServer`、`createQrBitmap`、`showQrDialog`、`closeQrServer`）与 TV 最近搜索历史/热门推荐网格（`collectTvHotRecommendations`、`showTvHistory`）独立抽离。
- **主文件大幅瘦身**：`GlobalSearchScreen.java` 行数由 `7,414` 行缩减至 `6,438` 行（净减 **976 行**，缩减 **13.2%**），并在原类保留 1 行轻量代理，确保全仓调用方与测试零改动。
- **零回归保障**：保持全部 Android TV 全局搜索、左侧拼音键盘、扫码输入、多源结果聚合、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.25-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.25-armeabi-v7a-tv.apk.sha256`
