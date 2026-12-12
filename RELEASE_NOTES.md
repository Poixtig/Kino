# Kino v0.0.38（Android TV 专版 · 全局手机伴侣输入同步 + Phase L3 搜索分栏 Kotlin 化）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本打通 **全应用全局扫码/手机伴侣同步**，并完成 **Phase L3** 搜索页分栏焦点与动效层 Kotlin 化重构。

## 本次更新内容
- **全应用全局手机伴侣同步（`KinoCompanionServer.kt` + `TvQrInputHelper.java` + `TvSearchDiscoverySupport.java`）**：
  - **一次扫码，全端通用**：将搜索框扫码、设置页与各配置弹窗的输入二维码全部统一接入 `:9978` 持久手机伴侣枢纽。手机扫码或收藏书签后，切换页面或重新打开输入框均无需重新扫码。
  - **活跃输入框自动同步**：当电视端打开搜索框、影视源配置、直播订阅或任意文本输入弹窗时，手机伴侣网页顶部自动弹出「同步输入」卡片，实时同步标题与提示并一键上屏或清空。
- **Phase L3：搜索分栏焦点与动效层 Kotlin 化（`KinoSearchPaneController.kt`）**：
  - 将 `GlobalSearchScreen.java` 左右分栏焦点追踪、左侧面板折叠/展开动画、海报墙动态列数与比例计算、以及折叠提示气泡完整迁入 `KinoSearchPaneController.kt`。
  - `GlobalSearchScreen.java` 由 `4,287` 行进一步精简至 `3,826` 行（净减 **`461` 行**）。
- **直接覆盖升级**：使用永久固定发布签名证书，支持从 `v0.0.35` – `v0.0.37` 直接覆盖安装或应用内自动更新。

## 下载与校验
- 安装包：`Kino-v0.0.38-armeabi-v7a-tv.apk`
- 校验文件：`Kino-v0.0.38-armeabi-v7a-tv.apk.sha256`
