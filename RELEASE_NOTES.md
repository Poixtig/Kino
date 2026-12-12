# Kino v0.0.24（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本启动**方案 I 第一阶段（Phase I1）**，聚焦超大播控类 `PlaybackControls.java` 的模块化拆分，将字幕样式调节抽屉与单影片片头片尾跳过记录/调节弹窗独立抽离至 `PlaybackDialogs.java`。

## 本次更新内容
- **播控弹窗与跳过记录模块化（`PlaybackDialogs.java`）**：
  - 将 `PlaybackControls.java` 中的字幕样式抽屉与精细调节面板（`showSubtitleStyleDrawer`、`showSubtitleAdjuster`）完整迁出至独立模块 `PlaybackDialogs.java`。
  - 将单影片片头片尾记录读写、双代记录清空与秒级微调弹窗（`getVideoIntro`、`getVideoOutro`、`setVideoSkip`、`countVideoSkipRecords`、`clearVideoSkipRecords`、`showSkipAdjuster`、`showVideoSkipRecordsDialog` 等）一并迁入 `PlaybackDialogs.java`（共 `1,086` 行）。
  - 在 `PlaybackControls.java` 保留轻量 1 行转发代理，实现全仓调用方零改动；`PlaybackControls.java` 行数由 `7,090` 行缩减至 `6,080` 行（净减 **1,010 行**，缩减 **14.2%**）。
- **零回归保障**：保持全部 Android TV 字幕实时预览、遥控器微调步进、片头片尾双击/微调交互、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.24-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.24-armeabi-v7a-tv.apk.sha256`
