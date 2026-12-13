## v0.0.87

- **彻底清理前端残留的无效 UI 开关与图标**：
  - 从电视端设置页（`SettingsScreen` / `TvSettingsRegistry`）及手机扫码网页配置端（`TvRemoteConfigServer` / `TvRemoteConfigDialog`）移除已失效的「开屏动画」开关。
  - 清理 `HomeDock`、`PlaybackControls` 与 `KinoPlaybackToolbarController` 中残留的投屏图标常量及绘制分支。
