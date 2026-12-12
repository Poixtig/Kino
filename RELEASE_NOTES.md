# Kino v0.0.31（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 K 第二阶段（Phase K2）**，将 `MainActivity.java` 中的页面导航栈、详情转播放过渡、引导遮罩、TV 焦点恢复、遥控器按键路由、启动崩溃保护、观看历史缓存与内存压力回调直接以 Kotlin 形态抽离重构。

## 本次更新内容
- **导航栈与遥控器按键路由 Kotlin 控制器（`KinoMainNavigationController.kt`）**：
  - 将 `MainActivity.java` 中的页面切换与返回栈（`openScreenNow`、`open`、`renderReturn`、`handleBackPressed`）、详情页转播放器过渡选卡（`resolveDetailPortalSelection`、`extractDetailPosterBitmap`）、引导页遮罩与焦点隔离（`showOnboarding`、`dismissOnboarding`）以及 TV 焦点精确恢复（`capture`、`restore`、`findVisibleFocusableByTag`、`jumpHomeTop`）完整以 Kotlin 重写抽离。
  - 将遥控器全局按键分发（`dispatchKeyEventBeforeSuper`、`isMenuShortPress`）、启动防崩保护与异常缓存清理（`recordStartupBootGuard`、`clearStartupBootGuard`、`purgeVolatileCrashCaches`、`clearRecoveredCrashSite`）、观看历史缓存读写协调（`watchHistory`、`prewarmWatchHistoryCacheAsync`、`clearWatchHistory`、`removeWatchHistory`、`overwriteWatchHistory`）及系统内存回调（`onTrimMemory`、`onLowMemory`）一并迁入 Kotlin。
- **主文件大幅瘦身**：`MainActivity.java` 行数由 `4,688` 行缩减至 `3,929` 行（净减 **759 行**，缩减 **16.2%**），正式压降至 4,000 行以内，原类保留轻量转发代理确保全仓调用方与测试零改动。
- **零回归保障**：保持全部 Android TV 遥控器方向键/菜单键/返回键交互、页面焦点恢复、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.31-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.31-armeabi-v7a-tv.apk.sha256`
