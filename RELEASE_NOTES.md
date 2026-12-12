# Kino v0.0.14（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 E 第三阶段（Phase E3）**，将 `SettingsScreen.java` 中超过 3,100 行的流式备份导出、完整性校验、原子落盘恢复与偏好快照引擎整体抽离至独立模块 `SettingsBackupEngine.java`，完成超大 UI 页面模块化拆解收官。

## 本次更新内容
- **备份导出与恢复引擎模块化（`SettingsBackupEngine.java`）**：
  - 将 `BoundedJsonStreamWriter`（流式 JSON 写入器）、`BackupStreamReader`（流式 JSON 校验读取器）、`BackupRestorePlan`、`SpooledSubscription`、目标文件安全探测/原子写入与 WAL 事务回滚恢复流程完整拆离至独立模块 `SettingsBackupEngine.java`。
  - `SettingsScreen.java` 仅保留轻量设置页 UI 与对外兼容转发入口，代码行数由 `7,481` 行大幅缩减至 `4,292` 行（净减 **3,189 行**，精简约 **42.6%**）。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、本地保护副本恢复、外部文件导出/还原、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.14-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.14-armeabi-v7a-tv.apk.sha256`
