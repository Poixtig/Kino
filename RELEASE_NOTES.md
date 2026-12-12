# Kino v0.0.30（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本开启**方案 K 第一阶段（Phase K1：拆解即 Kotlin 化 + 协程收口）**，将 `GlobalSearchScreen.java` 中的左侧 TV 键盘交互、拼音候选栏、片名实时联想与自适应布局度量直接以 Kotlin + 协程形态抽离重构。

## 本次更新内容
- **TV 搜索键盘与片名联想 Kotlin 控制器（`KinoSearchKeyboardController.kt`）**：
  - 将 `GlobalSearchScreen.java` 中的左侧键盘模式栏与键位网格构建（`modeButton`、`keyButtonFixedWidth`、`rebuildKeys`、`modeLabel`）、拼音输入状态栏（`syncTvPinyinBarVisibility`）、TV 拼音分页候选条（`addTvCandidateButton`、`renderCandidates`）以及左侧/顶部片名联想胶囊（`renderTvLeftSuggestionPills`、`populateTvDefaultLeftSuggestions`、`updateTitleSuggestions`、`cancelSuggestions`）完整以 Kotlin 重写抽离。
- **搜索联想与词典预热协程收口（`KinoSearchAggregator.kt`）**：
  - 移除 `GlobalSearchScreen.java` 中残留的 `java.util.concurrent.Future<?>`（`suggestionWork`）与原始线程池提交（`a.phoneticWork.submit` / `a.worker.execute`），统一收敛至 `KinoSearchAggregator` 的结构化 Kotlin Coroutines `Dispatchers.IO` 作用域，支持过时请求自动取消与无锁主线程派发。
- **纯 Kotlin 自适应键盘布局算法（`KinoSearchUiSupport.kt`）**：
  - 将 4 档自适应左侧键盘度量算法（`computeKinoTvLeftKeyboardMetrics`）与搜索海报墙列数计算（`computeTvSearchColumns`）迁入 `KinoTvLeftKeyboardMetrics.Companion`，彻底消除 Java/Kotlin 双端重复逻辑。
- **主文件大幅瘦身**：`GlobalSearchScreen.java` 行数由 `6,446` 行缩减至 `5,157` 行（净减 **1,289 行**，缩减 **20.0%**；较最初 7,414 行累计缩减 **30.4%**），原类保留轻量转发代理确保全仓调用方与测试零改动。
- **零回归保障**：保持全部 Android TV D-Pad 焦点链路、拼音/字母/123 键盘切换、片名联想、多源并发搜索、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.30-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.30-armeabi-v7a-tv.apk.sha256`
