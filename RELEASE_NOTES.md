# Kino v0.0.20（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 G 第三阶段（Phase G3）**，将 `SourcePicker.java` 中超过 1,200 行的站点覆写、分组管理、批量编辑/删除/恢复及程序化管理接口整体拆离至独立模块 `SourceSiteManager.java`，完成方案 G 全阶段收官。

## 本次更新内容
- **站点覆写与管理引擎模块化（`SourceSiteManager.java`）**：
  - 将 `applySiteOverride`、`applyEdits`、站点操作菜单、分组/批量编辑/删除与恢复弹窗以及全部供远程管理后台调用的 `*Programmatic` 接口整体抽离至 `SourceSiteManager.java`（1,235 行）。
  - `SourcePicker.java` 聚焦换源浮层、订阅网格与快照预热逻辑，代码行数由 `4,952` 行缩减至 `3,816` 行（净减 **1,136 行**，精简 **22.9%**），并保留全部对外兼容转发入口。
- **零回归保障**：保持全部 Android TV 大屏换源浮层、遥控器焦点导航、订阅管理、局域网远程管理后台、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.20-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.20-armeabi-v7a-tv.apk.sha256`
