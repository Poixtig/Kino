## v0.2.57 (Build 268)

### 全新 Light Cone 品牌视觉与自适应影院开屏动画
- **全新 Light Cone 柔光图标与无字 16:9 电视横幅**：以「放映机红点 + G2 连续圆角柔光光锥」重构全套 Android TV 桌面图标（`mdpi`–`xxxhdpi`）、品牌标与无软件名 16:9 电视横幅；主体光学居中并严格落在 Google TV `72dp` 圆形安全区内，深色影院底色搭配防 OLED 光晕亮白（`#F2F4F8`）。
- **自适应节奏冷启动开屏动画**：重写 `KinoComposeLaunchSplash`，全程采用纯 Compose `Canvas` + `graphicsLayer`（零 `saveLayer`、零位图解码、弱 GPU 60fps），并与系统启动窗 `#0E0F11` 无缝衔接；开屏节奏根据首页实际加载速度动态响应——秒开直接 140ms 淡出进首页、加载中就绪则 80–160ms 顺滑加速收尾后立即退场、冷启/慢网以 960ms 影院节奏承接并设 1.8s 兜底上限。
