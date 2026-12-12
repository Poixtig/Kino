# Kino v0.0.29（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 J 第三阶段（Phase J3）**，对 `PlaybackControls.java` 进行第二轮大体积模块化拆解，将弹幕会话管理与字幕/音轨记忆控制分别独立抽离至 `PlaybackDanmuController.java` 与 `PlaybackTrackController.java`。

## 本次更新内容
- **弹幕会话与匹配控制器独立化（`PlaybackDanmuController.java`，925 行）**：
  - 将 `PlaybackControls.java` 中的分段弹幕会话生命周期（`startSegmentedDanmuSession`、`onDanmuConfigUpdated`）、弹幕服务签名与防竞态校验、手动弹幕搜索与剧集绑定（`openManualDanmuSearchDialog`、`bindManualDanmuCandidate`）、外部弹幕候选链回退加载（`applyExternalDanmaku`、`loadDanmakuCandidateChain`、`retryCurrentEpisodeDanmu`）及弹幕菜单面板完整迁出。
- **音轨/字幕菜单与剧集偏好记忆控制器独立化（`PlaybackTrackController.java`，486 行）**：
  - 将音轨/字幕合并菜单（`tracksCombinedMenu`、`subtitleQuickMenu`、`tracks`）及跨集自动恢复记忆逻辑（`selectAndRememberSubtitle`、`selectAndRememberAudio`、`applyRememberedSubtitleIfNeeded`、`applyPreferredAudioIfNeeded`）完整独立成模块。
- **主文件大幅瘦身**：`PlaybackControls.java` 行数由 `6,080` 行缩减至 `4,851` 行（净减 **1,229 行**，缩减 **20.2%**；较最初 7,206 行累计缩减 **32.7%**），正式压降至 5,000 行以内，原类保留 1 行轻量转发代理确保全仓调用方与测试零改动。
- **零回归保障**：保持全部 Android TV 弹幕自动匹配/手动搜幕、音轨字幕跨集记忆、片头片尾跳过、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.29-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.29-armeabi-v7a-tv.apk.sha256`
