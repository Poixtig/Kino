# Kino v0.0.23（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 H 第三阶段（Phase H3）**，对 `CatalogScreen.java` 进行大体积模块化拆分，将完整的 TV 观看历史页面子系统独立抽离至 `TvHistoryPage.java`。

## 本次更新内容
- **TV 观看历史页面子系统模块化（`TvHistoryPage.java`）**：
  - 将 `CatalogScreen.java` 中约 2,600 行高内聚的 TV 观看历史页面子系统（含 `TvHistoryCardTheme`、`TvHistoryCardView`、`TvHistoryHeaderView`、`TvHistoryPageHost`、`TvHistoryGridAdapter`、`HistoryOpenProfile`、圆角图集与主题异步预热、宿主页/RecycledViewPool 复用、首帧渐进式补帧及记录管理弹窗）完整抽离至独立模块 `TvHistoryPage.java`（`2,655` 行）。
  - 在 `CatalogScreen.java` 保留 1 行轻量转发代理（`historyPage`、`invalidateTvHistoryHost`、`prewarmTvHistoryThemeAsync`、`prewarmTvHistoryOnIdle`、`historyEntriesFingerprint`），确保全仓调用方与测试零改动。
  - `CatalogScreen.java` 行数由 `3,845` 行大幅缩减至 `1,232` 行（净减 **2,613 行**，缩减 **68.0%**），职责清晰聚焦于分类浏览、分页片单与跨源续播恢复。
- **零回归保障**：保持全部 Android TV 观看历史卡片绘制、首卡焦点就绪、长按/菜单键管理、云同步、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.23-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.23-armeabi-v7a-tv.apk.sha256`
