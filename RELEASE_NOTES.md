# Kino v0.0.37（Android TV 专版 · P2 源容灾热缓存 + Phase L2 搜索结果 Kotlin 化）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成 **P2 专项优化**，全面提升影视配置源与 GitHub 代理直播订阅源的弱网容灾与秒开体验，并完成 **Phase L2** 搜索结果层 Kotlin 模块化重构。

## 本次更新内容
- **影视配置源 & GitHub 代理直播源韧性优化（`KinoSourceResilience.kt` + `Cms.java` + `LiveCatalog.java`）**：
  - **GitHub 代理镜像自动容灾**：当托管在 GitHub 代理前缀上的直播订阅或影视配置源遇节点限流、502 或超时时，自动透明轮询备用加速镜像与直连地址（不修改用户保存的原始地址）。
  - **本地 7 天热缓存兜底**：每次成功拉取影视配置 JSON 或直播订阅表后异步写入本地热缓存；如遇上游托管站或代理临时波动，自动降级使用最近一次有效缓存秒开，避免报错白屏。
  - **静态 JSON 容错增强**：导入影视配置时自动剥离 UTF-8 BOM 等不可见前缀，提升各类第三方托管 JSON 源兼容性。
- **Phase L2：搜索结果与筛选层 Kotlin 化（`KinoSearchResultsController.kt`）**：
  - 将 `GlobalSearchScreen.java` 右侧来源筛选胶囊、搜索结果聚合投影、Apple TV 海报墙渲染、分页焦点保持、空/错误状态绑定及卡片元数据格式化完整迁入 `KinoSearchResultsController.kt`。
  - `GlobalSearchScreen.java` 由 `5,157` 行精简至 `4,287` 行（净减 **`870` 行**）。
- **直接覆盖升级**：使用永久固定发布签名证书，支持从 `v0.0.35` / `v0.0.36` 直接覆盖安装或应用内自动更新。

## 下载与校验
- 安装包：`Kino-v0.0.37-armeabi-v7a-tv.apk`
- 校验文件：`Kino-v0.0.37-armeabi-v7a-tv.apk.sha256`
