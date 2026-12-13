## v0.0.86

- **彻底清理旧版 MarcoMovie 废弃代码与前端 UI 入口（共精简 ~7,000 行代码 + 320 KB 演示资源）**：
  - **首页导航栏与播放菜单**：彻底移除「投屏」导航项及播放器「投屏 · 选择设备」菜单项，同步删除 `CastScreen`、`CastService`、`DlnaCastClient`。
  - **设置页精简**：移除「局域网蜘蛛网关」与「重新查看新手引导」设置入口，同步删除 `SpiderGatewayServer`、`SpiderGatewayDialog`、`OnboardingScreen`、`TvV17WelcomeHomeScreen` 与 `assets/demo/`（15 张离线假海报）。
  - **底层死代码移除**：彻底删除 `TvFocusFrame` 与 `StartupIntro` 空壳及残留引用；`TvFirstPlayGuideOverlay` 独立存储解耦，无源时直接进入片源选择器。
- **搜索光带边界修复**：`GlobalSearchScreen.cancelWork()` 取消搜索任务时同步关闭 S3 焦点光带，避免中途取消后光带残留。
