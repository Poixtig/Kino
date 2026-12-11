# Kino v0.0.3（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**纯 TV 架构瘦身第二批清理**，系统性剥离 6 个核心大文件中的手机端布局与触控死分支，共计再削减约 1,416 行冗余 Java 代码。

## 本次更新内容
- **纯 TV 深度瘦身（第二批，累计约 -1,416 行）**：
  - `PlaybackControls.java`（-372 行）：剥离手机端播放控制面板与非 TV 触控布局分支。
  - `GlobalSearchScreen.java`（-365 行）：移除已废弃的 `buildLegacyLayout`、`renderLegacyResults` 以及手机端历史与结果列表渲染分支，统一收敛至 TV 搜索链路。
  - `UpdateScreen.java`（-341 行）：移除手机端更新页卡片与顶部导航栏死代码，直接进入 TV 更新中心布局。
  - `PlayerChrome.java`（-201 行）：清理手机端播放器顶底栏与内联徽章渲染分支。
  - `SettingsScreen.java`（-129 行）与 `MainActivity.java`（-8 行）：裁撤手机端设置弹窗与非 TV 系统栏分支。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、蓝光/DVD ISO 原盘直播、网盘并发预读、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.3-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.3-armeabi-v7a-tv.apk.sha256`
